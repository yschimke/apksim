package dev.apksim.plugin;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.location.Location;
import android.os.IBinder;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Platform and IPC registration hooks exposed to an {@link ApksimPlugin}.
 */
public interface PluginContext {
  /** Registers a lazy system Binder service (resolved on demand via {@code ServiceManager.getService(name)}). */
  void addSystemService(String name, Supplier<IBinder> supplier);

  /**
   * Registers a lazy external {@code bindService} handler.
   *
   * <p>Use {@link #addPackage} or {@link #addBoundService(ComponentName, Predicate, BoundServiceHandler)}
   * if client SDKs also probe {@code PackageManager.resolveService} / {@code queryIntentServices}.
   */
  void addBoundService(Predicate<Intent> matcher, BoundServiceHandler handler);

  /**
   * Registers a lazy external {@code bindService} handler and makes {@code component} visible to
   * {@code PackageManager.resolveService} and {@code queryIntentServices} for matching intents.
   */
  default void addBoundService(ComponentName component, Predicate<Intent> matcher, BoundServiceHandler handler) {
    addBoundService(matcher, handler);
  }

  /** Registers a handler for external {@code startService} / {@code startForegroundService} intents. */
  void addStartServiceHandler(Function<Intent, ComponentName> handler);

  /** Registers a broadcast interceptor; returning {@code true} consumes the broadcast. */
  void addBroadcastInterceptor(Predicate<Intent> interceptor);

  /** Registers an external {@link ContentProvider} under {@code authority}. */
  void addContentProvider(String authority, ContentProvider provider);

  /** Registers a handler for external {@code startActivityForResult} / {@code PendingIntent} flows. */
  void addActivityResultHandler(ActivityResultHandler handler);

  /** Registers synthetic package, activity, and service visibility in {@code PackageManager}. */
  void addPackage(PackageInfo info, List<ResolveInfo> activities, List<ResolveInfo> services);

  /**
   * Registers a text control command dispatched over the {@code --control} channel. A name of two words, such as
   * {@code "ui theme"}, answers that part of one of apksim's own commands; for one word apksim's own come first.
   * What apksim answers off the main thread stays its own: {@code ui rev}, {@code ui tree}, {@code ui at}, {@code db},
   * {@code content}, {@code settle} and {@code wait}.
   */
  void addCommand(String name, CommandHandler handler);

  /**
   * Shows an activity of the plugin's own over the app's, as a system screen is shown: on the app's stack, so taps, Back and
   * screenshots go to it. {@code screen} is public, with a public constructor. It draws its own background and handles
   * changes of configuration itself. Call it on the main thread, from a command or from {@code onCycle}: before the app runs, and in a test
   * run, it throws. A checkpoint and {@code kill-restore} leave the screen out.
   */
  default void showScreen(Class<? extends Activity> screen) {
    throw new UnsupportedOperationException("showScreen");
  }

  /**
   * Hands the app's windows to {@code scene}, which says where they are from now on: in a room, not flat on the screen. One
   * scene at a time.
   */
  default void setWindowScene(WindowScene scene) {
    throw new UnsupportedOperationException("setWindowScene");
  }

  /**
   * Adds a display beside the device's, on which the app can start activities: they run in its process with a stack and a
   * focus of their own, and are drawn apart ({@link AddedDisplay#screenshot}). One at a time. In a test run it throws.
   */
  default AddedDisplay addDisplay(DisplaySpec spec) {
    throw new UnsupportedOperationException("addDisplay");
  }

  /** The device's own display, for input devices that are no touchscreen. */
  default AppDisplay deviceDisplay() {
    throw new UnsupportedOperationException("deviceDisplay");
  }

  /** Answers the native methods of the packages the descriptor's {@code nativePackages} names. One at a time. */
  default void setAppNatives(AppNatives natives) {
    throw new UnsupportedOperationException("setAppNatives");
  }

  /** The app's activity in front; null before the first and in a test run. */
  default Activity frontActivity() {
    return null;
  }

  /** Registers a system feature flag on {@code PackageManager} (e.g. automotive, XR, NFC HCE, Thread). */
  default void addSystemFeature(String feature, int version) {}

  /** Posts {@code action} onto Android's main looper thread. */
  default void postOnMain(Runnable action) {
    if (action != null) {
      new android.os.Handler(android.os.Looper.getMainLooper()).post(action);
    }
  }

  /** Registers an observer receiving simulated fixes from core {@code LocationSim}. */
  void addLocationObserver(Consumer<Location> observer);

  /** Device role for this instance (e.g. {@code "phone"}, {@code "watch"}, or configured scene role). */
  String deviceRole();

  /** Path or endpoint of the multi-role scene peer socket if configured, or {@code null}. */
  String scenePeerSocket();

  /** The running Android {@link Application}. */
  Application application();

  /** Persistent state directory scoped to this plugin. */
  Path stateDir();

  /** Options passed for this plugin via {@code --plugin-opt <id>.<key>=<value>}. */
  Map<String, String> options();

  /** Current simulated wall-clock time in milliseconds. */
  long currentTimeMillis();
}
