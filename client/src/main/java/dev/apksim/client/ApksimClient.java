package dev.apksim.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Pure-JVM client for launching and driving an {@code apksim} instance programmatically.
 *
 * <p>Zero third-party dependencies. Manages process lifecycle, optional token auth, typed control
 * commands, screenshot capture, and binary {@link FrameStreamClient} subscriptions.
 */
public final class ApksimClient implements AutoCloseable {
  public static final int PROTOCOL_VERSION = 1;

  private final Process process;
  private final String host;
  private final int controlPort;
  private final String authToken;
  private final Path tempTokenFile;
  private Socket socket;
  private BufferedReader in;
  private PrintWriter out;

  private ApksimClient(Process process, String host, int controlPort, String authToken, Path tempTokenFile) {
    this.process = process;
    this.host = host;
    this.controlPort = controlPort;
    this.authToken = authToken;
    this.tempTokenFile = tempTokenFile;
  }

  /** Launches a new {@code apksim} instance from {@code spec} and waits until its control port responds to {@code ping}. */
  public static ApksimClient launch(ApksimLaunchSpec spec) throws IOException, InterruptedException {
    Objects.requireNonNull(spec, "spec");
    int port = spec.controlPort() > 0 ? spec.controlPort() : pickFreePort();
    Path tokenFile = null;
    if (spec.controlToken() != null && !spec.controlToken().isEmpty()) {
      tokenFile = Files.createTempFile("apksim-token-", ".txt");
      Files.writeString(tokenFile, spec.controlToken(), StandardCharsets.UTF_8);
    }

    List<String> cmd = spec.buildCommand(port, tokenFile);
    ProcessBuilder pb = new ProcessBuilder(cmd);
    pb.directory(spec.workingDir().toFile());
    if (spec.javaHome() != null) {
      pb.environment().put("JAVA_HOME", spec.javaHome().toAbsolutePath().toString());
    } else {
      Path javaBin = spec.home().resolveJavaBinary(null);
      if (javaBin.getParent() != null && javaBin.getParent().getParent() != null) {
        pb.environment().put("JAVA_HOME", javaBin.getParent().getParent().toString());
      }
    }
    if (spec.logFile() != null) {
      pb.redirectErrorStream(true);
      pb.redirectOutput(spec.logFile().toFile());
    } else {
      pb.redirectErrorStream(true);
      pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
    }

    Process proc = pb.start();
    ApksimClient client = new ApksimClient(proc, "127.0.0.1", port, spec.controlToken(), tokenFile);
    try {
      client.awaitReady(spec.readyTimeout());
      return client;
    } catch (IOException | InterruptedException | RuntimeException e) {
      client.close();
      throw e;
    }
  }

  /** Connects to an already-running {@code apksim} instance listening on {@code host:controlPort}. */
  public static ApksimClient connect(String host, int controlPort, String authToken) throws IOException {
    ApksimClient client = new ApksimClient(null, host, controlPort, authToken, null);
    client.connectControl();
    return client;
  }

  public int controlPort() {
    return controlPort;
  }

  public Process process() {
    return process;
  }

  public synchronized String command(String line) throws IOException {
    if (socket == null || socket.isClosed()) connectControl();
    out.println(line);
    String reply = in.readLine();
    if (reply == null) throw new IOException("Control connection closed for command: " + line);
    return reply;
  }

  public boolean ping() throws IOException {
    return "pong".equals(command("ping"));
  }

  public String tap(int x, int y) throws IOException {
    return command("tap " + x + " " + y);
  }

  public String tapText(String text) throws IOException {
    return command("tap-text " + text);
  }

  public String swipe(int x1, int y1, int x2, int y2, int durationMs) throws IOException {
    return command("swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + durationMs);
  }

  public String type(String text) throws IOException {
    return command("type " + text);
  }

  public String key(String keyCode) throws IOException {
    return command("key " + keyCode);
  }

  public String back() throws IOException {
    return command("back");
  }

  public String home() throws IOException {
    return command("home");
  }

  public String settle() throws IOException {
    return command("settle");
  }

  public String nodes() throws IOException {
    return command("nodes");
  }

  public String viewTree() throws IOException {
    return command("viewtree");
  }

  public String activity() throws IOException {
    return command("activity");
  }

  public String stats() throws IOException {
    return command("stats");
  }

  public String plugins() throws IOException {
    return command("plugins");
  }

  public String location(double lat, double lon) throws IOException {
    return command("location " + lat + " " + lon);
  }

  public String screenshot(Path outputPng) throws IOException {
    return command("shot " + outputPng.toAbsolutePath());
  }

  public byte[] screenshotBytes() throws IOException {
    Path tmp = Files.createTempFile("apksim-shot-", ".png");
    try {
      String reply = screenshot(tmp);
      if (reply.startsWith("error")) throw new IOException("Screenshot failed: " + reply);
      return Files.readAllBytes(tmp);
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  /** Opens a dedicated JPEG {@link FrameStreamClient} connection to this instance. */
  public FrameStreamClient openJpegStream(int quality, boolean bars) throws IOException {
    return new FrameStreamClient(host, controlPort, authToken, quality, null, 0, bars, false);
  }

  /** Opens a dedicated video {@link FrameStreamClient} connection (e.g. {@code "h264"}, {@code "vp9"}). */
  public FrameStreamClient openVideoStream(int quality, String codec, int kbps, boolean bars, boolean still)
      throws IOException {
    return new FrameStreamClient(host, controlPort, authToken, quality, codec, kbps, bars, still);
  }

  @Override
  public void close() {
    try {
      if (socket != null && !socket.isClosed()) {
        try {
          command("quit");
        } catch (IOException ignored) {
        }
        socket.close();
      }
    } catch (IOException ignored) {
    }
    if (process != null) {
      try {
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
          process.destroyForcibly();
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        process.destroyForcibly();
      }
    }
    if (tempTokenFile != null) {
      try {
        Files.deleteIfExists(tempTokenFile);
      } catch (IOException ignored) {
      }
    }
  }

  private void awaitReady(Duration timeout) throws IOException, InterruptedException {
    long deadline = System.nanoTime() + timeout.toNanos();
    IOException lastError = null;
    while (System.nanoTime() < deadline) {
      if (process != null && !process.isAlive()) {
        throw new IOException("apksim process exited early with code " + process.exitValue());
      }
      try {
        connectControl();
        if (ping()) return;
      } catch (IOException e) {
        lastError = e;
        closeSocketQuietly();
      }
      Thread.sleep(150);
    }
    throw new IOException(
        "Timed out waiting for apksim control port " + controlPort, lastError);
  }

  private void connectControl() throws IOException {
    closeSocketQuietly();
    Socket s = new Socket();
    s.connect(new InetSocketAddress(host, controlPort), 2000);
    s.setTcpNoDelay(true);
    this.socket = s;
    this.in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
    this.out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
    if (authToken != null && !authToken.isEmpty()) {
      out.println("auth " + authToken);
      String r = in.readLine();
      if (!"ok".equals(r)) {
        closeSocketQuietly();
        throw new IOException("Control auth failed: " + r);
      }
    }
  }

  private void closeSocketQuietly() {
    if (socket != null) {
      try {
        socket.close();
      } catch (IOException ignored) {
      }
      socket = null;
    }
  }

  private static int pickFreePort() throws IOException {
    try (ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      return ss.getLocalPort();
    }
  }
}
