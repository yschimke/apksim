package dev.apksim;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentName;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.robolectric.util.ReflectionHelpers;

/**
 * In the app's default process, what stands on the stack for an activity whose {@code android:process} is another one
 * ({@link AppProcesses}, {@code --processes declared}): it shows the picture that process draws, passes input on to it, and
 * has the activity there started, paused, stopped, given intents and results and finished as it is itself. So the stack,
 * launch modes and results are the default process's alone, as they are the system's on a device. The other side is
 * {@link AwayActivities}.
 */
public final class AwayActivity extends Activity {
  private static final AtomicInteger TOKENS = new AtomicInteger();
  private static final Map<Integer, AwayActivity> BY_TOKEN = new ConcurrentHashMap<>();
  /** How long a picture waits for this process's main thread before its buffer is given back all the same. */
  private static final long SHOW_MS = 5_000;
  /** How long the next activity waits for the pause of one in another process (AOSP's ActivityRecord.PAUSE_TIMEOUT). */
  private static final long PAUSE_MS = 500;

  private final int token = TOKENS.incrementAndGet();
  private final Picture picture = new Picture();
  private String process, className;
  /** The process it runs in, once that has been asked for it. */
  volatile IBinder node;
  /** The state the other process has it in, as Host.state. */
  private int told = 2;
  /** The stand-ins and their states as each process was last told. Main thread. */
  private static final Map<String, List<Integer>> TOLD = new HashMap<>();
  private Screen screen;
  /** The activity has finished, or its process has ended: it is not to be told of this one's end. */
  private boolean over;
  /** Where its windows take touches, as {@link Host#awayTakes}. The main thread's. */
  private int[] takes = EVERYTHING;

  /** The class of the activity A stands for, or A's own. */
  static String className(Activity a) {
    if (!(a instanceof AwayActivity away)) return a.getClass().getName();
    if (away.className == null) {  // as it is attached: before its onCreate (AppTasks)
      ComponentName declared = away.getIntent() == null ? null : away.getIntent().getComponent();
      if (declared == null) return a.getClass().getName();
      away.className = AppInfo.activityClass(declared.getClassName());
    }
    return away.className;
  }

  static AwayActivity of(int token) {
    return BY_TOKEN.get(token);
  }

  /** Before anything is called on it: the app's ActivityLifecycleCallbacks here hear nothing of an activity of another process. */
  void unseen() {
    Application none = new Application();
    ReflectionHelpers.setField(ContextWrapper.class, none, "mBase", getApplication().getBaseContext());
    ReflectionHelpers.setField(Activity.class, this, "mApplication", none);
  }

  @Override
  protected void onCreate(Bundle state) {
    ComponentName declared = getIntent().getComponent();
    process = AppProcesses.awayActivity(declared);
    className = className(this);
    try {
      Resources.Theme theirs = getResources().newTheme();
      theirs.applyStyle(getPackageManager().getActivityInfo(declared, 0).getThemeResource(), true);
      setTheme(Host.seeThrough(theirs) ? android.R.style.Theme_Translucent_NoTitleBar : android.R.style.Theme_NoTitleBar);
    } catch (PackageManager.NameNotFoundException e) {
      throw new IllegalStateException(e);  // it was there as Host.start looked
    }
    super.onCreate(state);
    BY_TOKEN.put(token, this);
    Window w = getWindow();
    w.setDecorFitsSystemWindows(false);
    w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
    w.setStatusBarColor(0);
    w.setNavigationBarColor(0);
    w.setNavigationBarContrastEnforced(false);
    w.setBackgroundDrawable(new ColorDrawable(0));  // what is below shows until there is a picture, and around a dialog
    w.getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
    setContentView(screen = new Screen(this));
    tell(AwayActivities.START, d -> d.writeTypedObject(getIntent(), 0));
  }

  /** Whether the other process has drawn it: until then what is below stays in view, as on a device. */
  boolean drawn() {
    return picture.shown != null;
  }

  static final int[] EVERYTHING = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE};

  private static int[] takes(View root) {
    return TestActivities.activityOf(root) instanceof AwayActivity a ? a.takes : EVERYTHING;
  }

  /** Whether ROOT is the window of a stand-in whose activity has only windows with FLAG_NOT_TOUCHABLE: a touch goes to what is below. */
  static boolean untouchable(View root) {
    return takes(root).length == 0;
  }

  /** Whether it is one whose activity's windows leave the touches beside them to what is below. */
  static boolean touchThrough(View root) {
    return takes(root).length != 0 && takes(root)[0] != Integer.MIN_VALUE;
  }

  /** Whether a touch at X, Y is for ROOT, if that is a stand-in's window. */
  static boolean takes(View root, float x, float y) {
    int[] t = takes(root);
    for (int i = 0; i < t.length; i += 4) if (x >= t[i] && y >= t[i + 1] && x < t[i + 2] && y < t[i + 3]) return true;
    return false;
  }

  private void tell(int what, AppProcesses.Writes more) {
    if (!over) AppProcesses.tellAway(process, what, token, more);
  }

  /** Down at once, before what comes in its place is started; up only as the stack is arranged ({@link #arranged}). */
  private void down(int state) {
    if (state >= told) return;
    told = state;
    TOLD.remove(process);
    int number = state == 1 ? pause : 0;
    tell(AwayActivities.STATE, d -> {
      d.writeInt(state);
      d.writeInt(number);
    });
  }

  /** Whether only stand-ins are in view: this process's own activities are then behind another process's, as after Home. */
  static volatile boolean alone;

  /** Host has arranged the stack: each process hears of its activities' order, bottom first, and their states. */
  static void arranged(List<Activity> bottomFirst) {
    Map<String, List<Integer>> now = new HashMap<>();
    Map<String, AwayActivity> last = new HashMap<>();
    boolean own = false;
    for (Activity each : bottomFirst) {
      own |= !(each instanceof AwayActivity) && Host.state(each) != 0;
      if (!(each instanceof AwayActivity a) || a.over) continue;
      a.told = Host.state(a);
      now.computeIfAbsent(a.process, p -> new ArrayList<>()).addAll(List.of(a.token, a.told));
      last.put(a.process, a);
    }
    alone = !own && now.values().stream().anyMatch(order -> order.get(order.size() - 1) != 0);
    now.forEach((process, order) -> {
      if (order.equals(TOLD.put(process, order))) return;
      last.get(process).tell(AwayActivities.ARRANGE, d -> d.writeIntArray(order.stream().mapToInt(i -> i).toArray()));
    });
  }

  /** Counted down once the other process has paused it: for the pause with the number {@link #pause}, not a late answer to an earlier one. */
  private volatile CountDownLatch pausing;
  private volatile int pause;

  /** What is started next must find it paused, as on a device: it may let go of a camera or save what the next one reads. */
  @Override
  protected void onPause() {
    super.onPause();
    IBinder to = node;
    boolean waits = told > 1 && !over && to != null && to.isBinderAlive();
    if (waits) {
      pausing = null;
      pause++;
      pausing = new CountDownLatch(1);
    }
    down(1);
    if (!waits) return;
    try {
      if (!pausing.await(PAUSE_MS, TimeUnit.MILLISECONDS)) System.err.println("[apksim] " + className + " has not paused in " + PAUSE_MS + " ms");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    pausing = null;
  }

  /** The other process has done the pause NUMBER. On a binder thread. */
  static void paused(int token, int number) {
    AwayActivity a = BY_TOKEN.get(token);
    CountDownLatch p = a == null ? null : a.pausing;
    if (p != null && number == a.pause) p.countDown();
  }

  @Override
  protected void onStop() {
    super.onStop();
    down(0);
  }

  @Override
  protected void onDestroy() {
    super.onDestroy();
    BY_TOKEN.remove(token);
    tell(AwayActivities.FINISH, d -> {});
  }

  @Override
  protected void onUserLeaveHint() {
    tell(AwayActivities.LEAVE, d -> {});
  }

  @Override
  protected void onNewIntent(Intent intent) {
    tell(AwayActivities.NEW_INTENT, d -> d.writeTypedObject(intent, 0));
  }

  /** What an activity it started for the other one answers: REQUEST is the number that one's own request has there. */
  @Override
  protected void onActivityResult(int request, int code, Intent data) {
    tell(AwayActivities.RESULT, d -> {
      d.writeInt(request);
      d.writeInt(code);
      d.writeTypedObject(data, 0);
    });
  }

  String process() {
    return process;
  }

  void answerPermissions(int number, int[] results) {
    tell(AwayActivities.ANSWER_PERMISSIONS, d -> {
      d.writeInt(number);
      d.writeIntArray(results);
    });
  }

  /** A control command for the process it runs in, whose answer comes back with NUMBER ({@link AwayCommands}). */
  void command(int number, String[] command) {
    tell(AwayActivities.COMMAND, d -> {
      d.writeInt(number);
      d.writeStringArray(command);
    });
  }

  @Override
  public void onBackPressed() {
    input(SimWindow.BACK, 0, 0, 0);
  }

  void input(int type, float x, float y, float value) {
    tell(AwayActivities.INPUT, d -> {
      d.writeInt(type);
      d.writeFloat(x);
      d.writeFloat(y);
      d.writeFloat(value);
    });
  }

  /** From the other process: the activity asks for another one, REQUEST its number there, 0 without one. Main thread. */
  void starts(Intent intent, int request) {
    if (request == 0) startActivity(intent);
    else startActivityForResult(intent, request);
  }

  /** From the other process: the activity has finished. Main thread. */
  void finished(int code, Intent data) {
    over = true;
    setResult(code, data);
    finish();
  }

  /** The process of NODE has ended, and its activities with it. Any thread. */
  static void ended(IBinder node) {
    for (AwayActivity a : BY_TOKEN.values()) if (a.node == node) a.ended();
  }

  void ended() {
    new Handler(Looper.getMainLooper()).post(() -> {
      if (!over) finished(RESULT_CANCELED, null);
    });
  }

  // ---------------------------------------------------------------- its picture

  /** The last picture the other process drew. Its bitmaps are the main thread's. */
  private static final class Picture {
    private String path;
    private ByteBuffer file;  // the binder thread's, as path
    Bitmap shown;
    private Bitmap spare;

    ByteBuffer at(String path, int index, int size) throws IOException {
      if (!path.equals(this.path)) {
        try (FileChannel c = FileChannel.open(Path.of(path), StandardOpenOption.READ)) {
          file = c.map(FileChannel.MapMode.READ_ONLY, 0, c.size());
        }
        this.path = path;
      }
      return file.slice(index * size, size);
    }

    /** Into the bitmap that is not on screen: the frame before this one may still be drawn from the other. */
    void show(ByteBuffer pixels, int w, int h) {
      Bitmap b = spare;
      if (b == null || b.getWidth() != w || b.getHeight() != h) b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
      b.copyPixelsFromBuffer(pixels);
      spare = shown;
      shown = b;
    }
  }

  /** The other process has drawn a frame. On a binder thread, which returns once the buffer in PATH is free again. */
  static void frame(int token, String path, int index, int w, int h, int[] takes) throws IOException {
    AwayActivity to = BY_TOKEN.get(token);
    if (to == null) return;
    Picture picture = to.picture;
    ByteBuffer pixels = picture.at(path, index, 4 * w * h);
    CountDownLatch done = new CountDownLatch(1);
    new Handler(Looper.getMainLooper()).post(() -> {
      boolean first = picture.shown == null;
      picture.show(pixels, w, h);
      to.takes = takes;
      done.countDown();
      to.screen.invalidate();
      if (first) Host.awayDrawn();
    });
    try {
      done.await(SHOW_MS, TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static final class Screen extends View {
    private final AwayActivity of;

    Screen(AwayActivity of) {
      super(of);
      this.of = of;
    }

    @Override
    protected void onDraw(Canvas c) {
      if (of.drawn()) c.drawBitmap(of.picture.shown, 0, 0, null);
    }

    /** As the window's own events, for the other process to make the app's from. */
    @Override
    public boolean onTouchEvent(MotionEvent e) {
      int action = e.getActionMasked();
      if (action == MotionEvent.ACTION_MOVE) {
        for (int i = 1; i < e.getPointerCount(); i++) touch(SimWindow.SECOND_MOVE, e, i);
        touch(SimWindow.MOVE, e, 0);
      } else if (action == MotionEvent.ACTION_DOWN) {
        touch(SimWindow.DOWN, e, 0);
      } else if (action == MotionEvent.ACTION_UP) {
        touch(SimWindow.UP, e, 0);
      } else if (action == MotionEvent.ACTION_CANCEL) {
        touch(SimWindow.CANCEL, e, 0);
      } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
        touch(SimWindow.SECOND_DOWN, e, e.getActionIndex());
      } else if (action == MotionEvent.ACTION_POINTER_UP) {
        touch(SimWindow.SECOND_UP, e, e.getActionIndex());
      } else {
        return false;
      }
      return true;
    }

    private void touch(int type, MotionEvent e, int index) {
      of.input(type, e.getRawX(index), e.getRawY(index), e.getPointerId(index));
    }
  }
}
