package android.media;

import android.content.Context;
import android.os.Handler;
import android.util.Log;
import java.util.List;
import java.util.Objects;

/** This device has no microphone input: a recorder stays uninitialized, as one does on a phone whose microphone cannot be opened. */
public class AudioRecord implements AudioRouting {
  public static final int ERROR = -1, ERROR_BAD_VALUE = -2, ERROR_DEAD_OBJECT = -6, ERROR_INVALID_OPERATION = -3,
      READ_BLOCKING = 0, READ_NON_BLOCKING = 1, RECORDSTATE_RECORDING = 3, RECORDSTATE_STOPPED = 1,
      STATE_INITIALIZED = 1, STATE_UNINITIALIZED = 0, SUCCESS = 0;
  private final int source, rate, mask, encoding;

  public AudioRecord(int audioSource, int sampleRateInHz, int channelConfig, int audioFormat, int bufferSizeInBytes) throws IllegalArgumentException {
    if (audioSource < 0) throw new IllegalArgumentException("Invalid audio source " + audioSource);
    if (sampleRateInHz != 0 && (sampleRateInHz < 4000 || sampleRateInHz > 768000)) throw new IllegalArgumentException(sampleRateInHz + "Hz is not a supported sample rate.");
    if (AudioFormat.bytes(audioFormat) == 0) throw new IllegalArgumentException("Unsupported sample encoding " + audioFormat + ". Should be ENCODING_PCM_8BIT, ENCODING_PCM_16BIT, ENCODING_PCM_24BIT_PACKED, ENCODING_PCM_32BIT, or ENCODING_PCM_FLOAT.");
    source = audioSource;
    rate = sampleRateInHz == 0 ? 48000 : sampleRateInHz;
    mask = in(channelConfig);
    encoding = audioFormat;
    int frame = AudioFormat.bytes(audioFormat) * Integer.bitCount(mask);
    if (bufferSizeInBytes < 1 || bufferSizeInBytes % frame != 0) throw new IllegalArgumentException("Invalid audio buffer size " + bufferSizeInBytes + " (frame size " + frame + ")");
    Log.e("AudioRecord", "Error code -20 when initializing native AudioRecord object: this device has no microphone input");
  }
  private static int in(int config) {
    if (config == AudioFormat.CHANNEL_IN_DEFAULT || config == AudioFormat.CHANNEL_CONFIGURATION_MONO) return AudioFormat.CHANNEL_IN_MONO;
    if (config == AudioFormat.CHANNEL_CONFIGURATION_STEREO) return AudioFormat.CHANNEL_IN_STEREO;
    return config;
  }
  public static int getMinBufferSize(int sampleRateInHz, int channelConfig, int audioFormat) {
    int bytes = AudioFormat.bytes(audioFormat), channels = Integer.bitCount(in(channelConfig));
    if (bytes == 0 || channels == 0 || sampleRateInHz < 4000 || sampleRateInHz > 768000) return ERROR_BAD_VALUE;
    return (sampleRateInHz * 40 + 999) / 1000 * bytes * channels;
  }
  public int getState() { return STATE_UNINITIALIZED; }
  public int getRecordingState() { return RECORDSTATE_STOPPED; }
  public int getAudioSource() { return source; }
  public int getSampleRate() { return rate; }
  public int getAudioFormat() { return encoding; }
  public int getChannelConfiguration() { return mask; }
  public int getChannelCount() { return Integer.bitCount(mask); }
  public AudioFormat getFormat() { return new AudioFormat(encoding, rate, mask); }
  public int getAudioSessionId() { return 0; }
  public int getBufferSizeInFrames() { throw new IllegalStateException("AudioRecord is not initialized"); }
  public void startRecording() throws IllegalStateException { throw new IllegalStateException("startRecording() called on an uninitialized AudioRecord."); }
  public void stop() throws IllegalStateException { throw new IllegalStateException("stop() called on an uninitialized AudioRecord."); }
  public void release() {}
  public int read(byte[] audioData, int offsetInBytes, int sizeInBytes) { return ERROR_INVALID_OPERATION; }
  public int read(byte[] audioData, int offsetInBytes, int sizeInBytes, int readMode) { return ERROR_INVALID_OPERATION; }
  public int read(short[] audioData, int offsetInShorts, int sizeInShorts) { return ERROR_INVALID_OPERATION; }
  public int read(short[] audioData, int offsetInShorts, int sizeInShorts, int readMode) { return ERROR_INVALID_OPERATION; }
  public int read(float[] audioData, int offsetInFloats, int sizeInFloats, int readMode) { return ERROR_INVALID_OPERATION; }
  public int read(java.nio.ByteBuffer audioBuffer, int sizeInBytes) { return ERROR_INVALID_OPERATION; }
  public int read(java.nio.ByteBuffer audioBuffer, int sizeInBytes, int readMode) { return ERROR_INVALID_OPERATION; }
  public int getTimestamp(AudioTimestamp outTimestamp, int timebase) { return ERROR_INVALID_OPERATION; }
  @Override public boolean setPreferredDevice(AudioDeviceInfo deviceInfo) { return false; }
  @Override public AudioDeviceInfo getPreferredDevice() { return null; }
  @Override public AudioDeviceInfo getRoutedDevice() { return null; }
  @Override public List<AudioDeviceInfo> getRoutedDevices() { return List.of(); }
  // Nothing is ever recorded, so there is no change to tell.
  @Override public void addOnRoutingChangedListener(AudioRouting.OnRoutingChangedListener listener, Handler handler) {}
  @Override public void removeOnRoutingChangedListener(AudioRouting.OnRoutingChangedListener listener) {}
  public AudioRecordingConfiguration getActiveRecordingConfiguration() { return null; }
  public void setRecordPositionUpdateListener(OnRecordPositionUpdateListener listener) {}
  public void setRecordPositionUpdateListener(OnRecordPositionUpdateListener listener, Handler handler) {}
  public int setNotificationMarkerPosition(int markerInFrames) { return ERROR_INVALID_OPERATION; }
  public int setPositionNotificationPeriod(int periodInFrames) { return ERROR_INVALID_OPERATION; }

  public interface OnRecordPositionUpdateListener { void onMarkerReached(AudioRecord recorder); void onPeriodicNotification(AudioRecord recorder); }

  public static class Builder {
    private AudioFormat format;
    private int source;
    public Builder setAudioSource(int source) throws IllegalArgumentException { if (source < 0) throw new IllegalArgumentException("Invalid audio source " + source); this.source = source; return this; }
    public Builder setAudioFormat(AudioFormat format) throws IllegalArgumentException { if (format == null) throw new IllegalArgumentException("Illegal null AudioFormat argument"); this.format = format; return this; }
    public Builder setBufferSizeInBytes(int bufferSizeInBytes) throws IllegalArgumentException { if (bufferSizeInBytes <= 0) throw new IllegalArgumentException("Invalid buffer size " + bufferSizeInBytes); return this; }
    public Builder setContext(Context context) { Objects.requireNonNull(context); return this; }
    public Builder setPrivacySensitive(boolean privacySensitive) { return this; }
    public AudioRecord build() throws UnsupportedOperationException { throw new UnsupportedOperationException("Cannot create AudioRecord"); }
  }
}
