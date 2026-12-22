package dev.apksim.client;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Typed client for {@code apksim}'s binary {@code FrameStream} wire protocol (version {@value #PROTOCOL_VERSION}).
 *
 * <p>Wire format per frame (big-endian):
 * <ol>
 *   <li>{@code int32} payload+header length</li>
 *   <li>{@code int32} packed width (low 16 bits = frame width, high 16 bits = device width if non-zero)</li>
 *   <li>{@code int32} packed height (low 16 bits = frame height, high 16 bits = device height if non-zero)</li>
 *   <li>{@code int64} present time in epoch microseconds</li>
 *   <li>{@code int32} encode time in microseconds</li>
 *   <li>Remaining bytes: JPEG bytes (for {@code jpeg}), or {@code byte frameType} (0=delta, 1=keyframe, 2=PNG still) + payload (for video codecs)</li>
 * </ol>
 */
public final class FrameStreamClient implements AutoCloseable {
  public static final int PROTOCOL_VERSION = 1;

  public record Frame(
      int width,
      int height,
      int deviceWidth,
      int deviceHeight,
      long presentMicros,
      int encodeMicros,
      byte frameType,
      byte[] payload) {}

  private final Socket socket;
  private final DataInputStream in;
  private final PrintWriter out;
  private final String codec;

  FrameStreamClient(String host, int port, String authToken, int quality, String codec, int kbps, boolean bars, boolean still)
      throws IOException {
    Socket s = new Socket();
    s.connect(new InetSocketAddress(host, port), 5000);
    s.setTcpNoDelay(true);
    this.socket = s;
    this.in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
    this.out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);

    if (authToken != null && !authToken.isEmpty()) {
      out.println("auth " + authToken);
      String authReply = readAsciiLine(in);
      if (!"ok".equals(authReply)) {
        close();
        throw new IOException("Control auth failed: " + authReply);
      }
    }

    StringBuilder cmd = new StringBuilder("stream ").append(quality);
    if (codec != null && !codec.isBlank()) {
      cmd.append(' ').append(codec).append(' ').append(kbps);
      if (still) cmd.append(" still");
    }
    if (bars) cmd.append(" bars");
    out.println(cmd);
    String reply = readAsciiLine(in);
    if (reply == null || !reply.startsWith("ok stream")) {
      close();
      throw new IOException("Frame stream rejected: " + reply);
    }
    String[] parts = reply.split("\\s+");
    this.codec = parts.length >= 3 ? parts[2] : "jpeg";
  }

  public String codec() {
    return codec;
  }

  /** Reads the next frame from the stream, or {@code null} on clean EOF. */
  public Frame readFrame() throws IOException {
    int len;
    try {
      len = in.readInt();
    } catch (EOFException eof) {
      return null;
    }
    if (len < 20) throw new IOException("Invalid frame length: " + len);
    int packedW = in.readInt();
    int packedH = in.readInt();
    long presentMicros = in.readLong();
    int encodeMicros = in.readInt();
    int w = packedW & 0xffff;
    int devW = (packedW >>> 16) != 0 ? (packedW >>> 16) : w;
    int h = packedH & 0xffff;
    int devH = (packedH >>> 16) != 0 ? (packedH >>> 16) : h;

    int remaining = len - 20;
    byte frameType = 0;
    if (!"jpeg".equals(codec)) {
      if (remaining < 1) throw new IOException("Truncated video frame");
      frameType = in.readByte();
      remaining--;
    }
    byte[] payload = in.readNBytes(remaining);
    if (payload.length != remaining) throw new EOFException("Truncated frame payload");
    return new Frame(w, h, devW, devH, presentMicros, encodeMicros, frameType, payload);
  }

  public void setViewport(int width, int height) {
    out.println("viewport " + width + " " + height);
  }

  public void requestKeyframe() {
    out.println("key");
  }

  public void setPaceMs(int paceMs) {
    out.println("pace " + paceMs);
  }

  @Override
  public void close() throws IOException {
    socket.close();
  }

  private static String readAsciiLine(DataInputStream in) throws IOException {
    StringBuilder sb = new StringBuilder();
    int b;
    while ((b = in.read()) != -1) {
      if (b == '\n') break;
      if (b != '\r') sb.append((char) b);
    }
    return b == -1 && sb.isEmpty() ? null : sb.toString();
  }
}
