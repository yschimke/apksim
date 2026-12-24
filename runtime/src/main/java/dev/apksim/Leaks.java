package dev.apksim;

import android.app.Activity;
import com.sun.management.HotSpotDiagnosticMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The activities the app destroyed and still holds, as LeakCanary finds them, without LeakCanary in the APK. Each
 * destroyed activity costs one weak reference; everything else is the `leaks` command's: it collects garbage, and an
 * activity still reachable {@value #RETAINED_AFTER_MS} ms after it was destroyed is retained. `leaks dump FILE` writes a
 * heap dump in which each is the referent of a {@link Watched} whose `retained` is true, for an analyzer such as
 * LeakCanary's Shark to find what holds it.
 */
public final class Leaks {
  private static final String USAGE = "error: usage: leaks | leaks dump FILE [replace] (%20 for a space) | leaks clear [retained]";

  /** LeakCanary's watchDurationMillis: how long a destroyed activity may take to go. */
  static final long RETAINED_AFTER_MS = 5_000;

  /** The most watched at once; the oldest go first. */
  private static final int MAX_WATCHED = 2_000;

  private static final List<Watched> WATCHED = new ArrayList<>();
  private static long keys;

  private Leaks() {}

  /** The names of this class and of its fields are what an analyzer of the dump reads (docs/internals/control-commands.md). */
  static final class Watched extends WeakReference<Object> {
    final long key;
    final String className;
    final String description;
    /** Wall time, whatever the app's clock says. */
    final long watchedNanos = System.nanoTime();
    volatile boolean retained;

    Watched(Object o, long key, String description) {
      super(o);
      this.key = key;
      this.className = o.getClass().getName();
      this.description = description;
    }

    long ageMs() {
      return (System.nanoTime() - watchedNanos) / 1_000_000;
    }
  }

  /** The app is done with `a` (ActivityController, on destroy and in a relaunch). */
  public static void destroyed(Activity a) {
    if (TestActivities.testRun()) return;  // no control channel to ask
    synchronized (WATCHED) {
      WATCHED.removeIf(w -> w.get() == null);
      if (WATCHED.size() >= MAX_WATCHED) WATCHED.remove(0);
      WATCHED.add(new Watched(a, ++keys, "Activity received Activity#onDestroy() callback"));
    }
  }

  /** On a thread of its own: a collection and a dump take longer than a frame, and `dump` waits until all are due. */
  static void answer(Control.Pending p) {
    Thread t = new Thread(() -> {
      try {
        String[] a = p.args;
        String op = a.length < 2 ? "" : a[1];
        boolean replace = a.length == 4 && a[3].equals("replace");
        if (op.isEmpty()) {
          p.finish(status().toString());
        } else if (op.equals("clear") && (a.length == 2 || a.length == 3 && a[2].equals("retained"))) {
          synchronized (WATCHED) {
            WATCHED.removeIf(w -> a.length == 2 || w.retained);
          }
          p.finish(status().toString());
        } else if (op.equals("dump") && (a.length == 3 || replace)) {
          p.finish(dump(Storage.absolute(AppData.plain(a[2])).normalize(), replace).toString());
        } else {
          p.fail(USAGE);
        }
      } catch (Throwable e) {
        p.fail("error: leaks: " + AppData.oneLine(e));
      }
    }, "apksim-leaks");
    t.setDaemon(true);
    t.start();
  }

  private static JSONObject status() throws JSONException, InterruptedException {
    mark();
    JSONArray retained = new JSONArray();
    int pending = 0;
    for (Watched w : reachable()) {
      if (w.retained) retained.put(new JSONObject().put("key", w.key).put("className", w.className).put("description", w.description).put("ageMs", w.ageMs()));
      else pending++;
    }
    return new JSONObject().put("retained", retained).put("pending", pending);
  }

  private static JSONObject dump(Path file, boolean replace) throws JSONException, InterruptedException, IOException {
    if (!file.getFileName().toString().endsWith(".hprof")) throw new IllegalArgumentException("the dump's name ends in .hprof");
    if (Files.exists(file) && !(replace && Files.isRegularFile(file))) throw new IllegalArgumentException(file + " is there already (`replace` writes over it)");
    long wait = 0;
    collect();
    for (Watched w : reachable()) if (!w.retained) wait = Math.max(wait, RETAINED_AFTER_MS - w.ageMs());
    if (wait > 0) Thread.sleep(wait);
    mark();
    List<Watched> held = new ArrayList<>(reachable());
    held.removeIf(w -> !w.retained);
    JSONObject o = new JSONObject().put("retained", held.size());
    if (held.isEmpty()) return o;  // nothing to look for
    Files.createDirectories(file.getParent());
    Files.deleteIfExists(file);
    long from = System.nanoTime();
    // Live objects only: garbage has no path from a root, and would make the file larger.
    ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class).dumpHeap(file.toString(), true);
    return o.put("path", file.toString()).put("bytes", Files.size(file)).put("ms", (System.nanoTime() - from) / 1_000_000)
        .put("watchClass", Watched.class.getName());
  }

  /** Collects garbage, and marks what was watched long enough and is still there. Free when nothing is watched. */
  private static void mark() throws InterruptedException {
    collect();
    for (Watched w : reachable()) if (w.ageMs() >= RETAINED_AFTER_MS) w.retained = true;
  }

  private static void collect() throws InterruptedException {
    if (reachable().isEmpty()) return;
    // As LeakCanary's GcTrigger: finalizers may let go of more.
    System.gc();
    Thread.sleep(100);
    System.gc();
  }

  private static List<Watched> reachable() {
    synchronized (WATCHED) {
      WATCHED.removeIf(w -> w.get() == null);
      return List.copyOf(WATCHED);
    }
  }
}
