package dev.apksim;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.Application;
import android.companion.virtual.VirtualDeviceManager;
import android.companion.virtual.VirtualDeviceParams;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.HardwareRenderer;
import android.graphics.RecordingCanvas;
import android.graphics.Rect;
import android.graphics.RenderNode;
import android.hardware.display.VirtualDisplay;
import android.hardware.display.VirtualDisplayConfig;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import dev.apksim.plugin.AddedDisplay;
import dev.apksim.plugin.AppDisplay;
import dev.apksim.plugin.DisplaySpec;
import dev.apksim.plugin.PluginContext;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowInputEvent;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/**
 * A second display that a plugin adds to the device ({@link PluginContext#addDisplay}; docs/internals/plugins.md "A second
 * display"), such as that of AI glasses connected to a phone: a virtual device with a display of its own, on which the app
 * starts activities that run in its process beside the device's. They have a stack here, apart from {@link Host}'s: the top
 * one of each is resumed and focused. {@link Host#rootViews} leaves their windows out, so all else (the frame, touches,
 * `nodes`) is the device's; the second display's windows are drawn by a renderer of their own ({@link Screen}).
 *
 * <p>Callers ask {@link Plugins#ACTIVE} first, so an ordinary launch does not load this. Main thread, but for {@link #on} and
 * {@link #asked}.
 */
final class SecondDisplay {
  /** The first id for the input devices plugins add, clear of ShadowSimInputManagerGlobal's. */
  private static final int INPUT_ID = 0x6c00;

  private static volatile boolean on;
  private static volatile int display = -1;
  private static DisplaySpec spec;
  private static VirtualDeviceManager.VirtualDevice device;
  private static final ArrayDeque<ActivityController<? extends Activity>> stack = new ArrayDeque<>();
  /** The starts an activity of the display made, until Host takes them: with no display named, they go to its display. */
  private static final Map<Intent, java.lang.ref.WeakReference<Activity>> asked = new WeakHashMap<>();

  private SecondDisplay() {}

  /** Whether there is a second display. */
  static boolean on() {
    return on;
  }

  static AddedDisplay add(Application app, DisplaySpec asked) {
    if (TestActivities.testRun()) throw new UnsupportedOperationException("a second display's activities are not run in a test run");
    if (on) throw new IllegalStateException("there is a second display already: " + spec.displayName());
    spec = asked;
    VirtualDeviceManager manager = app.getSystemService(VirtualDeviceManager.class);
    device = manager.createVirtualDevice(1, new VirtualDeviceParams.Builder().setName(spec.deviceName()).build());
    VirtualDisplayConfig config = new VirtualDisplayConfig.Builder(spec.displayName(), spec.width(), spec.height(), spec.densityDpi())
        .setDisplayCategories(spec.categories()).build();
    VirtualDisplay made = device.createVirtualDisplay(config, Runnable::run, null);
    display = made.getDisplay().getDisplayId();
    on = true;
    System.err.println("[apksim] " + spec.displayName() + ": connected, display " + display);
    return new Added(display);
  }

  /** Ends the activities on the display, as `restart` does the device's; {@code results}, unless null, hears that they are over. */
  static void empty(ActivityResults results) {
    while (!stack.isEmpty()) {
      ActivityController<? extends Activity> c = stack.pop();
      Crashes.app(() -> {
        if (results != null) c.get().finish();
        Host.moveTo(c, 0);
        Host.destroyActivity(c);
        if (results != null) results.finished(c);
      });
    }
  }

  /** The display goes, and its activities with it; then the app hears that the virtual device is gone. */
  private static void remove() {
    empty(Host.results());
    if (screen != null) screen.close();
    screen = null;
    on = false;
    display = -1;
    VirtualDeviceManager.VirtualDevice gone = device;
    device = null;
    gone.close();
  }

  // ---------------------------------------------------------------- windows

  /** Whether the activity is on the second display. */
  static boolean has(Activity a) {
    return on && a.getDisplayId() == display;
  }

  /** Whether the window is on the second display. */
  static boolean owns(View root) {
    if (!on) return false;
    Activity a = TestActivities.activityOf(root);
    return (a != null ? a : root.getContext()).getDisplayId() == display;
  }

  /** {@code added} without the second display's windows. */
  static List<View> without(List<View> added) {
    added.removeIf(SecondDisplay::owns);
    return added;
  }

  /** The display's windows, bottom first: each activity's together, in the stack's order. */
  static List<View> windows() {
    List<Activity> order = new ArrayList<>();
    for (ActivityController<? extends Activity> c : stack) order.add(0, c.get());
    List<View> out = new ArrayList<>(ReflectionHelpers.<List<View>>getField(android.view.WindowManagerGlobal.getInstance(), "mViews"));
    out.removeIf(v -> !owns(v));
    out.sort(java.util.Comparator.comparingInt(v -> order.indexOf(TestActivities.activityOf(v))));
    return Host.stackSubWindows(out);
  }

  /** Where a window goes on the display, which has no bars: by its gravity and offsets. */
  static int[] position(View root, int w, int h) {
    if (!(root.getLayoutParams() instanceof WindowManager.LayoutParams lp)) return new int[2];
    Rect bounds = new Rect(0, 0, spec.width(), spec.height()), out = new Rect();
    int gravity = Gravity.getAbsoluteGravity(lp.gravity, root.getLayoutDirection());
    Gravity.apply(gravity, w, h, bounds, lp.x, lp.y, out);
    if ((lp.flags & WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) == 0) Gravity.applyDisplay(gravity, bounds, out);
    return new int[] {out.left, out.top};
  }

  /** A window was added to the display. It is not a touch screen: the window starts out of touch mode, whatever the device's is. */
  static void added(View root) {
    Object vri = root.getParent();
    if (vri != null) ReflectionHelpers.setField(vri, "mAddedTouchMode", false);
  }

  /** A traversal of one of the display's windows: drawn, as far as its views and their listeners know. */
  static void drawn(View root, HwRenderer hw) {
    ArrayList<Runnable> commits = hw.commits(root);
    root.getViewTreeObserver().dispatchOnDraw();
    hw.recordNow(root);
    recorded = true;
    if (commits != null) new Handler(Looper.getMainLooper()).post(() -> commits.forEach(Runnable::run));
  }

  // ---------------------------------------------------------------- activities

  /** {@code who} asked for a start (Instrumentation.execStartActivity). Any thread. */
  static void asked(Intent intent, Context who) {
    Activity a = who instanceof Activity act && act.getDisplayId() == display ? act : null;
    synchronized (asked) {
      if (a == null) asked.remove(intent); else asked.put(intent, new java.lang.ref.WeakReference<>(a));
    }
  }

  /** The display's activity that asked for the start, or {@code other}, the top one of the device's. */
  static ActivityController<? extends Activity> asking(Intent intent, ActivityController<? extends Activity> other) {
    java.lang.ref.WeakReference<Activity> by;
    synchronized (asked) {
      by = asked.get(intent);
    }
    Activity a = by == null ? null : by.get();
    if (a != null) for (ActivityController<? extends Activity> c : stack) if (c.get() == a) return c;
    return other;
  }

  /** Whether a start goes there: to the display its options name, else that of the activity that asked. */
  static boolean takes(Intent intent, Bundle options) {
    int to = options == null ? -1 : ActivityOptions.fromBundle(options).getLaunchDisplayId();
    if (to >= 0) return to == display;
    synchronized (asked) {
      return asked.containsKey(intent);
    }
  }

  /** Starts the app's activity {@code name} on the display. The new one, or null: a running one took the intent. */
  static ActivityController<? extends Activity> start(String name, Intent intent, boolean forResult) throws Exception {
    if (!forResult && deliver(name, intent)) return null;
    Intent started = intent.getComponent() == null
        ? new Intent(intent).setComponent(new ComponentName(RuntimeEnvironment.getApplication().getPackageName(), name)) : intent;
    ActivityController<? extends Activity> top = stack.peek();
    List<ActivityController<? extends Activity>> cleared = Host.clearsTask(intent) ? new ArrayList<>(stack) : List.of();
    @SuppressWarnings("unchecked")
    ActivityController<? extends Activity>[] made = new ActivityController[1];
    Crashes.app(() -> {
      Class<? extends Activity> cls = Class.forName(AppInfo.activityClass(name), true, SecondDisplay.class.getClassLoader()).asSubclass(Activity.class);
      if (top != null) top.pause();
      Bundle there = ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle();
      ActivityController<? extends Activity> c = AppTasks.start(intent, () -> Robolectric.buildActivity(cls, started, there));
      place(c.get());
      c.stayOn(there, SecondDisplay::place);
      stack.push(made[0] = c);
      c.setup();
      for (ActivityController<? extends Activity> old : cleared) if (!old.get().isFinishing()) old.get().finish();
      // As on the device's (Host.updateActivityStack): a no-history activity ends once an opaque one covers it.
      if (top != null && !top.get().isFinishing() && !c.get().isFinishing() && !Host.seeThrough(c.get()) && Host.noHistory(top.get())) {
        top.get().finish();
      }
      return null;
    });
    arrange();
    return made[0];
  }

  /** An activity just attached to the display, before its onCreate. */
  private static void place(Activity a) {
    a.getBaseContext().updateDeviceId(device.getDeviceId());
    configure(a);
  }

  /** Activity.recreate() of one on the display. False when it is not. */
  static boolean recreate(ActivityController<?> c) {
    if (!stack.contains(c)) return false;
    Activity a = c.get();
    c.configurationChange(new Configuration(a.getResources().getConfiguration()), a.getResources().getDisplayMetrics(), 0x80000000);
    arrange();
    return true;
  }

  /** The display's size and density in the activity's configuration, which has the device's: the rest of it stays so. */
  private static void configure(Activity a) {
    // Not Display.getRealMetrics: that reads the bounds of the configuration, the device's still.
    DisplayMetrics metrics = new DisplayMetrics();
    int dpi = spec.densityDpi(), wide = spec.width() * 160 / dpi, high = spec.height() * 160 / dpi;
    metrics.widthPixels = metrics.noncompatWidthPixels = spec.width();
    metrics.heightPixels = metrics.noncompatHeightPixels = spec.height();
    metrics.density = metrics.noncompatDensity = dpi / 160f;
    metrics.densityDpi = metrics.noncompatDensityDpi = dpi;
    metrics.xdpi = metrics.ydpi = metrics.noncompatXdpi = metrics.noncompatYdpi = dpi;
    Resources resources = a.getResources();
    Configuration c = new Configuration(resources.getConfiguration());
    c.densityDpi = dpi;
    c.screenWidthDp = wide;
    c.screenHeightDp = high;
    c.smallestScreenWidthDp = Math.min(wide, high);
    c.orientation = wide > high ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
    c.screenLayout = Configuration.reduceScreenLayout(Configuration.resetScreenLayout(c.screenLayout), Math.max(wide, high), Math.min(wide, high));
    c.touchscreen = Configuration.TOUCHSCREEN_NOTOUCH;
    c.navigation = Configuration.NAVIGATION_DPAD;
    Rect bounds = new Rect(0, 0, spec.width(), spec.height());
    c.windowConfiguration.setBounds(bounds);
    c.windowConfiguration.setMaxBounds(bounds);
    c.windowConfiguration.setAppBounds(bounds);
    metrics.scaledDensity = metrics.noncompatScaledDensity = metrics.density * c.fontScale;
    resources.updateConfiguration(c, metrics);
    ReflectionHelpers.setField(a, "mCurrentConfig", new Configuration(c));
  }

  /** A start that a running activity takes: a singleTask or singleInstance one, a singleTop one on top, or CLEAR_TOP's. */
  private static boolean deliver(String name, Intent intent) {
    if (Host.clearsTask(intent)) return false;
    ActivityController<? extends Activity> target = null;
    boolean top = true;
    for (ActivityController<? extends Activity> c : stack) {
      if (c.get().isFinishing()) continue;
      if (c.get().getClass().getName().equals(AppInfo.activityClass(name))) {
        target = c;
        break;
      }
      top = false;
    }
    if (target == null) return false;
    int mode = ((ActivityInfo) ReflectionHelpers.getField(target.get(), "mActivityInfo")).launchMode;
    boolean singleTop = mode == ActivityInfo.LAUNCH_SINGLE_TOP || (intent.getFlags() & Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0;
    boolean single = mode > ActivityInfo.LAUNCH_SINGLE_TOP;
    boolean clearTop = (intent.getFlags() & Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0;
    if (!single && !(singleTop && (top || clearTop)) && !clearTop) return false;
    boolean taken = single || singleTop;
    ActivityController<? extends Activity> running = target;
    Crashes.app(() -> {
      for (ActivityController<? extends Activity> c : stack) {  // top first
        if (c == running) break;
        if (!c.get().isFinishing()) c.get().finish();
      }
      if (!taken) {
        running.get().finish();  // a standard one under CLEAR_TOP alone is made again
        return;
      }
      if (running.get().isResumed()) running.pause();
      running.newIntent(intent);
    });
    if (taken) arrange();
    return taken;
  }

  private static void arrange() {
    Host.arrange(new ArrayList<>(stack), false);
    focusTop();
  }

  /** The top window has the focus of the display, whichever has the device's. */
  static void focusTop() {
    List<View> windows = windows();
    View top = Host.keyTarget(windows);
    if (top == null) for (View v : windows) if (v.getVisibility() == View.VISIBLE) top = v;  // not laid out yet
    if (top != null) ShadowSimWindowManagerImpl.focus(top, windows);
  }

  /** Host's turn: the finished activities go, and give their results. */
  static void update(ActivityResults results) {
    boolean removed = false;
    for (Iterator<ActivityController<? extends Activity>> it = stack.iterator(); it.hasNext(); ) {
      ActivityController<? extends Activity> c = it.next();
      if (!c.get().isFinishing()) continue;
      it.remove();
      Host.moveTo(c, 0);
      Host.destroyActivity(c);
      results.finished(c);
      removed = true;
    }
    if (removed) arrange();
  }

  // ---------------------------------------------------------------- what the plugin has

  /** The device's own display, for input that is no touch. */
  static AppDisplay own() {
    return new Shown();
  }

  /** The windows of a display. */
  private static class Shown implements AppDisplay {
    @Override
    public int id() {
      return 0;
    }

    List<View> windows() {
      return Host.rootViews();
    }

    @Override
    public InputDevice inputDevice(String name, int sources, int rangeSource, Map<Integer, Float> ranges) {
      int id = INPUT_ID;
      InputDevice known;
      while ((known = InputDevice.getDevice(id)) != null) {
        if (known.getName().equals(name)) return known;
        id++;
      }
      InputDevice.Builder b = new InputDevice.Builder().setId(id).setName(name).setDescriptor(name).setEnabled(true)
          .setSources(sources).setAssociatedDisplayId(id()).setKeyCharacterMap(KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD));
      ranges.forEach((axis, max) -> b.addMotionRange(axis, rangeSource, 0, max, 0, 0, 0));
      if ((sources & InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD) b.setKeyboardType(InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC);
      InputDevice made = b.build();
      // (There since the first getDevice above.)
      ReflectionHelpers.<android.util.SparseArray<InputDevice>>getField(android.hardware.input.InputManagerGlobal.getInstance(), "mInputDevices").put(id, made);
      return made;
    }

    @Override
    public boolean motion(MotionEvent e, InputDevice from) {
      View root = Host.keyTarget(windows());
      if (root == null) return false;
      ShadowInputEvent shadow = Shadow.extract(e);
      shadow.setDevice(from);  // Robolectric's event does not look its device up
      try {
        Crashes.app(() -> {
          root.dispatchGenericMotionEvent(e);
        });
      } finally {
        shadow.setDevice(null);  // e goes back to the pool
      }
      return true;
    }

    @Override
    public boolean key(int code, InputDevice from) {
      View root = Host.keyTarget(windows());
      if (root == null) return false;
      long now = SystemClock.uptimeMillis();
      for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
        KeyEvent e = new KeyEvent(now, now, action, code, 0, 0, from == null ? KeyCharacterMap.VIRTUAL_KEYBOARD : from.getId(), 0, 0,
            from == null ? InputDevice.SOURCE_KEYBOARD : from.getSources());
        if (from != null) ((ShadowInputEvent) Shadow.extract(e)).setDevice(from);
        Crashes.app(() -> Host.sendKeyEvent(root, e));
      }
      return true;
    }

    @Override
    public boolean back() {
      android.window.OnBackInvokedCallback top = Host.topBackCallback(Host.keyTarget(windows()));
      if (top == null) return key(KeyEvent.KEYCODE_BACK, null);
      Crashes.app(top::onBackInvoked);  // as the device's Back
      return true;
    }
  }

  /** The second display, until it is removed. */
  private static final class Added extends Shown implements AddedDisplay {
    private final int id;

    Added(int id) {
      this.id = id;
    }

    @Override
    public int id() {
      return id;
    }

    @Override
    List<View> windows() {
      return id == display ? SecondDisplay.windows() : List.of();
    }

    @Override
    public List<Activity> activities() {
      List<Activity> out = new ArrayList<>();
      if (id == display) for (ActivityController<? extends Activity> c : stack) out.add(c.get());
      return out;
    }

    @Override
    public String nodes() {
      return Nodes.tree(AccessibleWindows.reported(windows()), false);
    }

    @Override
    public boolean screenshot(Path png) throws IOException {
      HwRenderer hw = Host.renderer();
      if (id != display || hw == null) return false;
      frame(windows(), hw);
      if (screen == null || screen.drawn.isEmpty() || screen.shown == null) return false;
      screen.save(png);
      return true;
    }

    @Override
    public void remove() {
      if (id == display) SecondDisplay.remove();
    }
  }

  // ---------------------------------------------------------------- drawing

  /**
   * The display's own renderer. Each frame its windows record is rasterized, as on a device, although only a screenshot
   * looks at it: HWUI drops the display lists of layers that Compose keeps in a tree of its own meanwhile unless they
   * are in this one too, and a picture made from time to time lacked them.
   */
  private static final class Screen {
    final HardwareRenderer renderer = new HardwareRenderer();
    final RenderNode content = RenderNode.create("apksim-second-display", null);
    final ImageReader reader = dev.apksim.camera.ShadowSimImageReader.raster(spec.width(), spec.height(), 2);
    final Surface surface = reader.getSurface();
    Image shown;
    List<View> drawn = List.of();

    Screen() {
      content.setPosition(0, 0, spec.width(), spec.height());
      renderer.setSurface(surface);
      renderer.setContentRoot(content);
    }

    void draw(List<View> windows, HwRenderer hw) {
      RecordingCanvas c = content.beginRecording(spec.width(), spec.height());
      c.drawColor(0xff000000);
      for (View v : windows) {
        if (v.getLayoutParams() instanceof WindowManager.LayoutParams lp && (lp.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0) {
          c.drawColor((int) (lp.dimAmount * 255) << 24);
        }
        int[] at = position(v, v.getWidth(), v.getHeight());
        c.save();
        c.translate(at[0], at[1]);
        c.drawRenderNode(hw.displayList(v));
        c.restore();
      }
      content.endRecording();
      drawn = windows;
      hw.finish();  // the device's frame in flight reads the shaders' pictures
      dev.apksim.gpu.GpuRenderNode.beforeSync();
      renderer.createRenderRequest().syncAndDraw();
      Image next = reader.acquireNextImage();
      if (next == null) return;
      if (shown != null) shown.close();
      shown = next;
    }

    void save(Path png) throws IOException {
      Bitmap picture = Bitmap.createBitmap(spec.width(), spec.height(), Bitmap.Config.ARGB_8888);
      try (FileOutputStream out = new FileOutputStream(png.toFile())) {
        java.nio.ByteBuffer pixels = shown.getPlanes()[0].getBuffer();
        pixels.rewind();
        picture.copyPixelsFromBuffer(pixels);
        pixels.rewind();
        picture.compress(Bitmap.CompressFormat.PNG, 100, out);
      } finally {
        picture.recycle();
      }
    }

    void close() {
      renderer.setSurface(null);
      renderer.destroy();
      content.discardDisplayList();
      if (shown != null) shown.close();
      reader.close();
      surface.release();
    }
  }

  private static Screen screen;
  private static boolean recorded;

  /** Host's turn: draws the display's windows if one was recorded since the last frame, came or went. {@code windows}: theirs. */
  static void frame(List<View> windows, HwRenderer hw) {
    List<View> shown = new ArrayList<>(windows);
    shown.removeIf(v -> !HwRenderer.drawn(v));
    if (screen == null ? shown.isEmpty() : !recorded && shown.equals(screen.drawn)) return;
    if (screen == null) screen = new Screen();
    recorded = false;
    screen.draw(shown, hw);
  }
}
