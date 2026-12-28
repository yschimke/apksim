package dev.apksim.video;

import android.media.AudioFormat;
import dev.apksim.DirectBuffers;
import dev.apksim.Microphone;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * What a MediaRecorder hears of the simulated microphone (`--mic`), as AAC-LC in its movie's sound track: a thread reads it
 * as it is heard and encodes it. While the recorder is paused, what is heard is thrown away, so the input goes on as sound in
 * a room does.
 */
final class MicTrack {
  private static final int FRAME = 1024, MAX_PACKET = 8192;

  private final Mp4Writer writer;
  private final Mp4Writer.Track track;
  private final Microphone.Capture capture;
  private final ByteBuffer pcm, packet;
  private long encoder;
  private final Thread thread = new Thread(this::run, "apksim-mic-recorder");
  private volatile boolean paused;
  private volatile IOException failure;
  private boolean measured;  // guarded by this, as [peak] is
  private int peak;

  /** Null where nothing can encode what the microphone hears: no encoder in this image, or a rate it does not take. */
  static MicTrack open(Mp4Writer writer, Mp4Writer.Track track, int bitrate) {
    if (!Microphone.present()) return null;
    if (!SimAudio.encoderAvailable() || !SimEncoder.Aac.RATES.contains(track.rate)) {
      System.err.println("[apksim] MediaRecorder records silence, not the microphone: no AAC encoder "
          + (SimAudio.encoderAvailable() ? "for " + track.rate + " Hz" : "(--audio off, or an image without one)"));
      return null;
    }
    long encoder = SimAudio.nativeEncoderCreate(track.rate, track.channels, bitrate > 0 ? bitrate : 64_000 * track.channels);
    return encoder == 0 ? null : new MicTrack(writer, track, encoder);
  }

  private MicTrack(Mp4Writer writer, Mp4Writer.Track track, long encoder) {
    this.writer = writer;
    this.track = track;
    this.encoder = encoder;
    capture = new Microphone.Capture(track.rate, track.channels, AudioFormat.ENCODING_PCM_16BIT);
    pcm = ByteBuffer.allocateDirect(FRAME * 2 * track.channels).order(ByteOrder.LITTLE_ENDIAN);
    packet = ByteBuffer.allocateDirect(MAX_PACKET);
    thread.setDaemon(true);
  }

  void start() {
    capture.start();
    thread.start();
  }

  void pause(boolean on) {
    paused = on;
  }

  /** The loudest sample since the last call; the first call only begins to measure, as Android's does. */
  synchronized int maxAmplitude() {
    int loudest = measured ? peak : 0;
    measured = true;
    peak = 0;
    return loudest;
  }

  /** Ends it: what was heard until now is in the track, unless it was never started. Throws what went wrong meanwhile. */
  void stop() throws IOException {
    capture.stop();
    boolean interrupted = false;
    while (thread.isAlive()) {
      try {
        thread.join();
      } catch (InterruptedException e) {
        interrupted = true;
      }
    }
    if (interrupted) Thread.currentThread().interrupt();
    release();
    if (failure != null) throw failure;
  }

  private void run() {
    int frameBytes = 2 * track.channels, filled = 0;
    try {
      while (true) {
        // At its own place in the buffer: the rest of a frame that a pause cut waits there.
        int n = capture.read(pcm.slice(filled, pcm.capacity() - filled).order(ByteOrder.LITTLE_ENDIAN), pcm.capacity() - filled, true);
        if (n > 0 && !paused) {
          measure(filled, n);
          filled += n;
          if (filled == pcm.capacity()) {
            encode(FRAME, false);
            filled = 0;
          }
        }
        if (n == 0) break;  // stopped, and all of it read
      }
      encode(filled / frameBytes, true);
      while (encode(0, true)) { }
    } catch (IOException e) {
      failure = e;
    } finally {
      release();
    }
  }

  /** By the thread, or without one by {@link #stop}: a recorder that nobody stops still ends with its test. */
  private synchronized void release() {
    if (encoder == 0) return;
    SimAudio.nativeEncoderRelease(encoder);
    encoder = 0;
    DirectBuffers.free(pcm);
    DirectBuffers.free(packet);
  }

  private void measure(int from, int bytes) {
    int loudest = 0;
    for (int i = from; i < from + bytes; i += 2) loudest = Math.max(loudest, Math.abs(pcm.getShort(i)));
    synchronized (this) {
      if (measured) peak = Math.max(peak, Math.min(loudest, Short.MAX_VALUE));
    }
  }

  /** Whether a packet came out. The writer is the video's too, so each holds it to write. */
  private boolean encode(int frames, boolean end) throws IOException {
    int n = SimAudio.nativeEncode(encoder, pcm, 0, frames, end, packet, MAX_PACKET);
    if (n < 0) throw new IOException("AAC encode failed");
    if (n == 0) return false;
    byte[] data = new byte[n];
    packet.get(0, data);
    synchronized (writer) {
      writer.write(track, data, track.count * (long) FRAME * 1_000_000 / track.rate, true);
    }
    return true;
  }
}
