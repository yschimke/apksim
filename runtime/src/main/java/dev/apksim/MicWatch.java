package dev.apksim;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * `micwatch`: a control connection of a program that has a sound source of its own for the app's microphone, such as the
 * person's in a browser or a desktop window. It hears when the app records, `mic recording` and `mic idle` (the state now
 * first), and sends what the microphone hears: `pcm RATE BASE64`, 16-bit little-endian PCM of one channel. The app hears
 * that instead of `--mic`'s input from the first such line until `end` or the connection's own end, and what was sent before
 * it is still heard. This process opens no sound device, so what a person agreed to is the program's to ask.
 *
 * <p>What comes is heard from then on, at the pace it is sent in. When it is late the app's reads wait for it, {@link
 * Live#LATE} at most; then the app hears silence for what is missing.
 */
final class MicWatch {
  private static final int MIN_RATE = 8_000, MAX_RATE = 192_000;
  private static final Live LIVE = new Live();
  private static MicWatch feeding;  // guarded by the class

  private final PrintWriter out;
  private boolean over;  // guarded by the class

  private MicWatch(PrintWriter out) {
    this.out = out;
  }

  static void serve(BufferedReader in, PrintWriter out) {
    if (!Microphone.present()) {
      out.println(Answers.failed(Microphone.NONE));
      return;
    }
    MicWatch watch = new MicWatch(out);
    out.println("ok micwatch");
    Microphone.watched = MicWatch::changed;
    Thread t = new Thread(watch::tell, "apksim-micwatch");
    t.setDaemon(true);
    t.start();
    try {
      for (String line; (line = in.readLine()) != null; ) {
        String wrong = watch.take(line.trim());
        if (wrong != null) out.println(Answers.failed("error: " + wrong));
      }
    } catch (IOException e) {
      // the program went away
    } finally {
      synchronized (MicWatch.class) {
        watch.end();
        watch.over = true;
        MicWatch.class.notifyAll();
      }
    }
  }

  private static synchronized void changed() {
    MicWatch.class.notifyAll();
  }

  /** Tells the program whether the app records, now and when it changes: on a thread of its own, so that no app waits for it. */
  private void tell() {
    Boolean told = null;
    try {
      while (true) {
        synchronized (MicWatch.class) {
          while (!over && told != null && told == Microphone.recording()) MicWatch.class.wait();
          if (over) return;
          told = Microphone.recording();
        }
        out.println(told ? "mic recording" : "mic idle");
      }
    } catch (InterruptedException e) {
      // Nobody interrupts it; ending is right if someone does.
    }
  }

  /** Null, or what is wrong with the line. */
  private String take(String line) {
    if (line.isEmpty()) return null;
    if (line.equals("end")) {
      synchronized (MicWatch.class) {
        end();
      }
      return null;
    }
    String[] w = line.split(" ");
    if (w.length != 3 || !w[0].equals("pcm")) return "micwatch takes `pcm RATE BASE64` and `end`";
    int rate;
    byte[] pcm;
    try {
      rate = Integer.parseInt(w[1]);
      pcm = Base64.getDecoder().decode(w[2]);
    } catch (IllegalArgumentException e) {
      return "micwatch: " + e.getMessage();
    }
    if (rate < MIN_RATE || rate > MAX_RATE) return "micwatch: a rate of " + MIN_RATE + " to " + MAX_RATE + ", not " + rate;
    short[] samples = new short[pcm.length / 2];
    ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples);
    synchronized (MicWatch.class) {
      if (feeding != this) LIVE.begin();  // another program's, or none
      feeding = this;
      LIVE.add(samples, rate);
      Microphone.live = LIVE;
    }
    return null;
  }

  /** With the class's lock. */
  private void end() {
    if (feeding != this) return;
    feeding = null;
    LIVE.end();
  }

  /** What was sent, by when it is heard (System.nanoTime()). */
  static final class Live implements Microphone.Sent {
    private static final long SECOND = 1_000_000_000L;
    /** How far what comes may be behind before the app hears silence instead of waiting. */
    static final long LATE = SECOND / 2;
    /** For an app that reads late, and for a program that sends more than it takes to say it. */
    static final long KEPT = 10 * SECOND, AHEAD = 10 * SECOND;

    private record Piece(long from, long to, int rate, short[] samples) {}

    // Guarded by this:
    private final List<Piece> pieces = new ArrayList<>();
    private long begun, head;  // where the first piece began and the next one does
    private boolean ended = true;

    synchronized void begin() {
      pieces.clear();
      begun = head = System.nanoTime();
      ended = false;
    }

    synchronized void end() {
      ended = true;
    }

    @Override
    public synchronized boolean has(long at) {
      return at - begun >= 0 && (!ended || at - head < 0);
    }

    synchronized void add(short[] samples, int rate) {
      long now = System.nanoTime();
      if (head - (now - LATE) < 0) head = now;  // what is missing before it was silence
      if (samples.length == 0 || head - now > AHEAD) return;
      long to = head + samples.length * SECOND / rate;
      pieces.add(new Piece(head, to, rate, samples));
      head = to;
      int old = 0;
      while (now - pieces.get(old).to > KEPT) old++;
      pieces.subList(0, old).clear();
    }

    @Override
    public synchronized long until(long now) {
      if (ended) return now;
      long least = now - LATE;
      return head - least < 0 ? least : head - now > 0 ? now : head;
    }

    @Override
    public synchronized void hear(short[] out, int n, long frame, int rate, long at) {
      int p = 0;
      for (int i = 0; i < n; i++) {
        long t = at + i * SECOND / rate;
        while (p < pieces.size() && pieces.get(p).to - t <= 0) p++;
        out[i] = p == pieces.size() || pieces.get(p).from - t > 0 ? 0 : sample(p, t, rate);
      }
    }

    /** The sound at [t] in piece [p]: between two samples, or the mean of those that one at a lower [rate] stands for. */
    private short sample(int p, long t, int rate) {
      Piece piece = pieces.get(p);
      double from = (t - piece.from) * (double) piece.rate / SECOND, width = (double) piece.rate / rate;
      int i = (int) from;
      if (width <= 1) {
        int a = at(p, i);
        return (short) Math.round(a + (at(p, i + 1) - a) * (from - i));
      }
      double to = from + width, sum = 0;
      for (int k = i; k < to; k++) sum += at(p, k) * (Math.min(to, k + 1) - Math.max(from, k));
      return (short) Math.round(sum / width);
    }

    /** Sample [i] of piece [p], which may lie in the one that follows it. */
    private int at(int p, int i) {
      short[] s = pieces.get(p).samples;
      if (i < s.length) return s[i];
      if (p + 1 == pieces.size() || pieces.get(p + 1).from != pieces.get(p).to) return s[s.length - 1];
      short[] next = pieces.get(p + 1).samples;
      return next[Math.min(i - s.length, next.length - 1)];
    }
  }
}
