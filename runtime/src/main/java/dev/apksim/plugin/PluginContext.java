package dev.apksim.plugin;

import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.location.Location;
import android.net.Uri;
import android.os.IBinder;
import java.io.IOException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Platform and IPC registration hooks exposed to an {@link ApksimPlugin}.
 *
 * <p>A service plugin ({@code api=1}) has {@link #application}, {@link #addPackage(PackageInfo, List)} and
 * {@link #addBoundService(ComponentName, Predicate, BoundServiceHandler)}, {@link #addTileRenderer}, {@link #addActivity}, {@link #addCommand(CommandHandler)} and {@link #addWearManager}, only during {@code onInstall}, and
 * {@link #testRun}, {@link #openConnection}, {@link #postOnMain} and {@link #loadApk}, and {@link #portable} for one that runs on both engines. On the ART engine (docs/art.md) a plugin with {@code art=dex} has what
 * external-binders.md lists. One that runs on the host there has {@link #addControlCommand},
 * {@link #addActivityResultHandler(java.util.function.Function)} and {@link #addWatchFaceRenderer} too, but not {@link #addActivity},
 * {@link #addCommand(CommandHandler)} or {@link #loadApk}. The others throw UnsupportedOperationException for it.
 */
public interface PluginContext {
  /**
   * Registers a lazy system Binder service (resolved on demand via {@code ServiceManager.getService(name)}), in place of
   * one Robolectric has.
   */
  default void addSystemService(String name, Supplier<IBinder> supplier) {
    throw new UnsupportedOperationException("addSystemService");
  }

  /**
   * Registers a lazy external {@code bindService} handler.
   *
   * <p>Use {@link #addPackage} or {@link #addBoundService(ComponentName, Predicate, BoundServiceHandler)}
   * if client SDKs also probe {@code PackageManager.resolveService} / {@code queryIntentServices}.
   */
  default void addBoundService(Predicate<Intent> matcher, BoundServiceHandler handler) {
    throw new UnsupportedOperationException("addBoundService");
  }

  /**
   * Registers a lazy external {@code bindService} handler and makes {@code component} visible to
   * {@code PackageManager.resolveService} and {@code queryIntentServices} for matching intents. A client that the app
   * keeps in a static, and so from one test of a run to the next, is bound again when the next test's {@code onInstall}
   * adds the service.
   */
  default void addBoundService(ComponentName component, Predicate<Intent> matcher, BoundServiceHandler handler) {
    addBoundService(matcher, handler);
  }

  /** Optional ART extension. Built-in commands take precedence. The handler receives the argument string. */
  default void addControlCommand(String verb, java.util.function.Function<String, String> handler) {
    throw new UnsupportedOperationException("custom control commands");
  }

  record ActivityReply(int code, Intent data) {}

  /** Optional ART extension. Answer an unresolved external startActivityForResult. Return null to decline. */
  default void addActivityResultHandler(java.util.function.Function<Intent, ActivityReply> handler) {
    throw new UnsupportedOperationException("external activity results");
  }

  /** Registers a handler for activities outside the app that it starts, for a result or not. */
  default void addActivityResultHandler(ActivityResultHandler handler) {
    throw new UnsupportedOperationException("addActivityResultHandler");
  }

  /**
   * Registers synthetic package, activity, and service visibility in {@code PackageManager}. A package added again keeps
   * what it has, and gets the providers and the granted permissions that {@code info} names.
   */
  default void addPackage(PackageInfo info, List<ResolveInfo> activities, List<ResolveInfo> services) {
    throw new UnsupportedOperationException("addPackage");
  }

  /**
   * Make a simulated package and its components visible to PackageManager. {@code components} are its services, and those of its activities
   * that are to be found by what they answer: each such {@link ResolveInfo} has an activityInfo and, as its filter, an IntentFilter.
   * Activities in {@link PackageInfo#activities} alone are found by their names.
   */
  default void addPackage(PackageInfo info, List<ResolveInfo> components) {
    addPackage(info, components, components);
  }

  /**
   * Registers a text control command dispatched over the {@code --control} channel. A name of two words, such as
   * {@code "ui theme"}, answers that part of one of apksim's own commands; for one word apksim's own come first.
   * What apksim answers off the main thread stays its own: {@code ui rev}, {@code ui tree}, {@code ui at}, {@code db},
   * {@code content}, {@code settle} and {@code wait}.
   */
  default void addCommand(String name, CommandHandler handler) {
    throw new UnsupportedOperationException("addCommand");
  }

  /**
   * Has the Wear SDK's {@code Sdk.getWearManager} answer an app that asks for {@code className} with what {@code manager} returns for the
   * app's context, each time it asks. The class is the plugin's own, in a package that its descriptor's {@code appPackages} names, so that the app and
   * the plugin have the same one. For the managers apksim has itself, apksim's are answered. Only a watch has the Wear SDK.
   */
  default void addWearManager(String className, Function<Context, ?> manager) {
    throw new UnsupportedOperationException("addWearManager");
  }

  /** Has {@code renderer} asked for the app's tiles and Wear widgets before apksim's own, after those registered earlier. */
  default void addTileRenderer(TileRenderer renderer) {
    throw new UnsupportedOperationException("addTileRenderer");
  }

  /**
   * The code and resources of an APK of the plugin's, as the system loads a part of its own: a context like the application's but for its
   * resources, theme and {@code getClassLoader()}, whose classes see the platform and nothing of the app or the plugin. Its
   * native libraries are those for this computer's CPU. Nothing in it is started. Asked for again it has the same
   * classes, in the next test too, and resources for the screen and language of now. A device calls the APK's file one of the system's,
   * so the app's target API does not matter if it is writable.
   */
  default Context loadApk(Path apk) throws IOException {
    throw new UnsupportedOperationException("loadApk");
  }

  /** Posts {@code action} onto Android's main looper thread. */
  default void postOnMain(Runnable action) {
    if (action != null) {
      new android.os.Handler(android.os.Looper.getMainLooper()).post(action);
    }
  }

  /**
   * Registers an observer of the device's simulated location: each fix, and null when there is none any more. In a test
   * run too, where {@code --location} starts with the first observer.
   */
  default void addLocationObserver(Consumer<Location> observer) {
    throw new UnsupportedOperationException("addLocationObserver");
  }

  /**
   * Runs {@code action} as a call from {@code packageName}, which the plugin added: that is whom {@code Binder.getCallingUid}
   * names meanwhile on this thread, as when another app's process calls the app's service.
   */
  default void callAs(String packageName, Runnable action) {
    throw new UnsupportedOperationException("callAs");
  }

  /** A {@code content://} address by which the app reads a file of the host's, as one from the file picker. */
  default Uri share(Path file) {
    throw new UnsupportedOperationException("share");
  }

  /** Opens a connection as the app's own are opened: it is recorded, replayed and slowed down with them. */
  default URLConnection openConnection(URL url) throws IOException {
    return url.openConnection();
  }

  /** Whether this is a test run ({@code --instrument}), whose activities and services Robolectric only records. */
  default boolean testRun() {
    return false;
  }

  /** The running Android {@link Application}. */
  Application application();

  /** Options passed for this plugin via {@code --plugin-opt <id>.<key>=<value>}. */
  default Map<String, String> options() {
    throw new UnsupportedOperationException("options");
  }

  /** Current simulated wall-clock time in milliseconds. */
  default long currentTimeMillis() {
    throw new UnsupportedOperationException("currentTimeMillis");
  }

  /**
   * Answers the app's starts of an activity that is not its own, with startActivityForResult or without a result. The matcher sees every
   * such start but permission requests and those that a test blocks or stubs, and the first handler that matches has it. A matcher that throws doesn't
   * match. For PackageManager to know the activity, name it in {@link PackageInfo#activities} of a package added.
   */
  default void addActivity(Predicate<Intent> matcher, ActivityHandler handler) {
    throw new UnsupportedOperationException("addActivity");
  }

  /**
   * Answers the control command {@code plugin ID [ARGS...]}, ID being this plugin's, sent as any other (--control, ctl.py,
   * {@code adb shell apksim plugin ID ...}) or from a test with UiAutomation.executeShellCommand. Once per plugin.
   */
  default void addCommand(CommandHandler handler) {
    throw new UnsupportedOperationException("addCommand");
  }

  /** Engine-backed portable registry with full Parcel, lifecycle, and host support. */
  default PortablePlugin.Registry portable() {
    return new PortableRegistry(this);
  }

  /**
   * The binder of the system service NAME, in place of apksim's own if there is one: "credential" for Credential Manager, say. NAME is what the
   * framework asks ServiceManager for, which isn't always the name for {@code Context.getSystemService}: StorageManager's is "mount". The manager
   * then calls it, unless a stand-in of apksim's or Robolectric's answers for the manager itself. Each name has one plugin, and "healthconnect" and
   * "webviewupdate" none. Whoever asked before onInstall, as in attachBaseContext, keeps what they got, and so do
   * NotificationManager and AudioManager from one test to the next: a plugin for "notification" or "audio" needs lasting=true.
   * With {@code --engine art} only code that asks ServiceManager itself gets it, as the managers there call no service.
   */
  void addSystemService(String name, IBinder service);

  /**
   * The manager TYPE of the Wear SDK's, one that apksim lacks: {@code Sdk.getWearManager(context, TYPE)} gives the app what MANAGER makes of its
   * context, each time it asks. On a watch only, and apksim's own managers come first. The app names TYPE, so its package is one that
   * the descriptor's {@code shares} names. Each type has one plugin.
   */
  default <T> void addWearManager(Class<T> type, Function<Context, T> manager) {
    throw new UnsupportedOperationException("a Wear SDK manager");
  }

  /**
   * Runs a control command, {@code command("watchface", "show", path)} say, and returns its answer. On the main thread only, and also after
   * onInstall. IllegalStateException for a command that fails, for any before the app takes commands, which is some time after onInstall,
   * and in a test run for one that the test's shell doesn't have.
   */
  default String command(String... args) {
    throw new UnsupportedOperationException("control commands");
  }

  /** Optional ART host for a plugin that renders a Watch Face Format resource package. */
  default void addWatchFaceRenderer(WatchFaceRenderer renderer) {
    throw new UnsupportedOperationException("watch face renderer");
  }
}
