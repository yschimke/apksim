package dev.apksim;

import android.app.Activity;
import android.content.Intent;
import android.os.Parcel;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.robolectric.android.controller.ActivityController;

/**
 * In a process of the app's other than the default one, the activities that run here for their stand-ins there ({@link
 * AwayActivity}): what those ask of them, in order, for Host's loop to do, and the frames that go back.
 */
final class AwayActivities {
  private AwayActivities() {}

  /** What a stand-in asks. */
  static final int START = 1, STATE = 2, NEW_INTENT = 3, RESULT = 4, INPUT = 5, LEAVE = 6, FINISH = 7, ARRANGE = 8, COMMAND = 9, ANSWER_PERMISSIONS = 10;
  /** What goes back. */
  static final int FRAME = 20, FINISHED = 21, BACK = 22, ANSWER = 23, BARS = 24, PERMISSIONS = 25, PAUSED = 26;

  /** {@code a}, {@code b}: a STATE's state and the number of the pause it is, a RESULT's request and code, a COMMAND's number, an ANSWER_PERMISSIONS' number. {@code order}: an ARRANGE's stand-ins, bottom first, each before its state, or an ANSWER_PERMISSIONS' results. */
  record Ask(int what, int token, Intent intent, int a, int b, SimWindow.Event input, int[] order, String[] command) {}

  private static final ConcurrentLinkedQueue<Ask> ASKED = new ConcurrentLinkedQueue<>();

  /** An activity here: its stand-in's number and the state that one is in, as Host.state has it. */
  private static final class Here {
    final int token;
    int state = 2;
    /** Its window has been drawn: when it hides that later, the picture without it goes out too. */
    boolean seen;

    Here(int token) {
      this.token = token;
    }
  }

  /** Changed on the main thread. */
  private static final Map<ActivityController<?>, Here> HERE = java.util.Collections.synchronizedMap(new WeakHashMap<>());
  /** The stand-in whose activity is in front, which this process's frames are for; 0 while none is in view. */
  static volatile int front;

  /** On a binder thread. */
  static void ask(int what, int token, Parcel d) {
    ASKED.add(switch (what) {
      case START, NEW_INTENT -> new Ask(what, token, AppProcesses.intent(d), 0, 0, null, null, null);
      case STATE -> new Ask(what, token, null, d.readInt(), d.readInt(), null, null, null);
      case RESULT -> {
        int request = d.readInt(), code = d.readInt();
        yield new Ask(what, token, AppProcesses.intent(d), request, code, null, null, null);
      }
      case INPUT -> new Ask(what, token, null, 0, 0, new SimWindow.Event(d.readInt(), d.readFloat(), d.readFloat(), d.readFloat()), null, null);
      case ARRANGE -> new Ask(what, token, null, 0, 0, null, d.createIntArray(), null);
      case COMMAND -> new Ask(what, token, null, d.readInt(), 0, null, null, d.createStringArray());
      case ANSWER_PERMISSIONS -> new Ask(what, token, null, d.readInt(), 0, null, d.createIntArray(), null);
      default -> new Ask(what, token, null, 0, 0, null, null, null);
    });
    Host.wake();
  }

  static Ask asked() {
    return ASKED.poll();
  }

  static void started(ActivityController<?> c, int token) {
    HERE.put(c, new Here(token));
    front = token;
  }

  /** The state C's stand-in is in, which is C's. */
  static int state(ActivityController<?> c) {
    Here h = HERE.get(c);
    return h == null ? 2 : h.state;
  }

  static void state(ActivityController<?> c, int state) {
    Here h = HERE.get(c);
    h.state = state;
    if (state != 0) front = h.token;  // the last one said to be in view is the one on top
    else if (front == h.token) front = 0;
  }

  /** ORDER as an ARRANGE has it: the last one in view is in front, and none is when only an activity that has finished was. */
  static void arranged(int[] order) {
    int top = 0;
    for (int i = 0; i < order.length; i += 2) if (order[i + 1] != 0) top = order[i];
    front = top;
  }

  /** ASK, a STATE, is done, or its activity has finished: a stand-in waits for the answer to a pause. */
  static void paused(Ask ask) {
    if (ask.a == 1) AppProcesses.tellAway(null, PAUSED, ask.token, d -> d.writeInt(ask.b));
  }

  /** The stand-in that a frame drawn now is for: 0 until the window of the activity in front is drawn, as the frame shows the one below. Main thread. */
  static int drawn() {
    int token = front;
    if (token == 0) return 0;
    for (var e : HERE.entrySet()) {
      if (e.getValue().token != token) continue;
      android.view.View decor = e.getKey().get().getWindow().peekDecorView();
      if (decor != null && HwRenderer.drawn(decor)) e.getValue().seen = true;
      return e.getValue().seen ? token : 0;
    }
    return 0;
  }

  /** Whether WINDOW is of an activity here that is not resumed: one of another process may have the focus then. Main thread. */
  static boolean behind(android.view.View window) {
    if (HERE.isEmpty()) return false;
    Activity a = TestActivities.activityOf(window);
    for (var e : HERE.entrySet()) if (a != null && e.getKey().get() == a) return e.getValue().state != 2;
    return false;
  }

  /** Whether A is the one in front. Main thread. */
  static boolean inFront(Activity a) {
    for (var e : HERE.entrySet()) if (e.getKey().get() == a) return e.getValue().token == front;
    return false;
  }

  /** The number of the stand-in of C, or 0. */
  static int token(ActivityController<?> c) {
    Here h = c == null ? null : HERE.get(c);
    return h == null ? 0 : h.token;
  }

  static void finished(int token, int code, Intent data) {
    AppProcesses.tellAway(null, FINISHED, token, d -> {
      d.writeInt(code);
      d.writeTypedObject(data, 0);
    });
  }

  /** Back on A, started as the launcher starts one: if it is the task's root, its task goes to the back. The default process knows. */
  static void back(ActivityController<?> c) {
    int token = token(c);
    if (token != 0) AppProcesses.tellAway(null, BACK, token, d -> {});
  }

  private static int[] bars;
  private static int barsOf;

  /** The bars as the app wants them in the window in front, for the default process, which draws them. Each loop turn. */
  static void bars(java.util.List<android.view.View> roots) {
    int token = front;
    if (token == 0) return;
    int[] asked = SystemBars.asked(roots);
    if (asked == null || token == barsOf && java.util.Arrays.equals(asked, bars)) return;
    bars = asked;
    barsOf = token;
    AppProcesses.tellAway(null, BARS, token, d -> d.writeIntArray(asked));
  }

  /** Done as any control command, in Host's loop. */
  static void command(Ask ask) {
    if (!ask.command[0].equals(AwayCommands.UI_DUMP)) {
      submit(ask);
      return;
    }
    Thread t = new Thread(() -> {  // it waits first, as the shell's own does (AdbShell), and takes no client's `settle` away
      try {
        ShadowSimUiAutomation.liveSettle(1000);
      } finally {
        submit(ask);
      }
    }, "apksim-ui-dump");
    t.setDaemon(true);
    t.start();
  }

  private static void submit(Ask ask) {
    Control.submit(new Control.Pending(ask.command, (reply, failed) -> AppProcesses.tellAway(null, ANSWER, ask.token, d -> {
      d.writeInt(ask.a);
      d.writeString(reply);
      d.writeInt(failed ? 1 : 0);
    })));
  }

  // ---------------------------------------------------------------- frames

  /** Guards what follows. */
  private static final Object OUT = new Object();
  /** A file of two pictures: one that the default process may be reading, and the last one drawn. */
  private static MemorySegment out;
  private static Path file;
  private static int width, height;
  private static int reading = -1;
  private static int[] next;  // token, index, width, height
  private static int[] nextTakes;
  private static Thread sender;
  /** Files of another size, to be deleted once the frame that is on its way is there. */
  private static final java.util.List<Path> OLD = new java.util.ArrayList<>();

  private static void delete(Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      // it goes with the scratch folder
    }
  }

  /** From the raster thread. The last frame always goes out; one that a newer one overtakes does not. */
  static void frame(int token, ByteBuffer pixels, int w, int h, int[] takes) {
    synchronized (OUT) {
      long size = 4L * w * h;
      if (w != width || h != height) {
        Path old = file;
        try {
          file = Files.createTempFile(Storage.scratch(), "screen", ".raw");
          try (FileChannel c = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            out = c.map(FileChannel.MapMode.READ_WRITE, 0, 2 * size, Arena.ofAuto());
          }
        } catch (IOException e) {
          System.err.println("[apksim] the screen cannot go to the app's default process: " + e);
          return;
        }
        if (reading >= 0) OLD.add(old);  // the default process may be about to open it
        else if (old != null) delete(old);
        width = w;
        height = h;
        reading = -1;
      }
      int index = reading == 0 ? 1 : 0;
      MemorySegment.copy(MemorySegment.ofBuffer(pixels.duplicate().rewind()), 0, out, index * size, size);
      next = new int[] {token, index, w, h};
      nextTakes = takes;
      if (sender == null) {
        sender = new Thread(AwayActivities::send, "apksim-screen");
        sender.setDaemon(true);
        sender.start();
      }
      OUT.notifyAll();
    }
  }

  /** Whether a picture has yet to reach the default process. */
  static boolean sending() {
    synchronized (OUT) {
      return next != null || reading >= 0;
    }
  }

  private static void send() {
    while (true) {
      int[] f, takes;
      String path;
      synchronized (OUT) {
        try {
          while (next == null) OUT.wait();
        } catch (InterruptedException e) {
          return;
        }
        f = next;
        takes = nextTakes;
        next = null;
        reading = f[1];
        path = file.toString();
      }
      AppProcesses.showAway(f[0], path, f[1], f[2], f[3], takes);
      synchronized (OUT) {
        if (path.equals(file.toString())) reading = -1;
        OLD.forEach(AwayActivities::delete);
        OLD.clear();
      }
    }
  }
}
