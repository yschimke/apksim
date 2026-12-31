package dev.apksim.art;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/** One authenticated audiowatch connection per listener. The mixer never waits for socket I/O. */
final class AudioFeed implements AutoCloseable {
  private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
  private volatile boolean closed;

  static AudioFeed of(Vm vm) { return vm.state(AudioFeed.class, unused -> new AudioFeed()); }

  private static final class Listener {
    final ArrayBlockingQueue<String> lines = new ArrayBlockingQueue<>(128);
    final Socket socket;
    volatile boolean enabled = true;
    Listener(Socket socket) { this.socket = socket; }
    void send(PrintWriter out) {
      try {
        while (true) {
          out.println(lines.take());
          if (out.checkError()) return;
        }
      } catch (InterruptedException done) {
        Thread.currentThread().interrupt();
      } finally {
        try { socket.close(); } catch (IOException ignored) {}
      }
    }
  }

  void serve(Socket socket, BufferedReader in, PrintWriter out) throws IOException {
    Listener listener = new Listener(socket);
    listeners.add(listener);
    Thread sender = new Thread(() -> listener.send(out), "apksim-art-audiowatch");
    sender.setDaemon(true);
    try {
      if (closed) return;
      out.println("ok audiowatch");
      sender.start();
      for (String line; (line = Control.read(in)) != null;) {
        if (line.equals("stream off")) listener.enabled = false;
        if (line.equals("stream on")) listener.enabled = true;
      }
    } finally {
      listeners.remove(listener);
      sender.interrupt();
    }
  }

  boolean wanted() { return !listeners.isEmpty(); }

  void publish(long micros, int id, int rate, int channels, ByteBuffer pcm) {
    if (pcm.position() == 0) return;
    String line = "u " + micros + " " + id + " " + rate + " " + channels + " "
        + Base64.getEncoder().encodeToString(java.util.Arrays.copyOf(pcm.array(), pcm.position()));
    for (Listener listener : listeners) {
      if (listener.enabled && !listener.lines.offer(line)) {
        listener.lines.poll();
        listener.lines.offer(line);
      }
    }
  }

  @Override public void close() {
    closed = true;
    for (Listener listener : listeners) {
      try { listener.socket.close(); } catch (IOException ignored) {}
    }
  }
}
