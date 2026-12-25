package dev.apksim.plugin;

import android.app.Application;
import android.content.ComponentName;
import android.content.ContentProvider;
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
 * {@link #addBoundService(ComponentName, Predicate, BoundServiceHandler)}, only during {@code onInstall}, and
 * {@link #testRun}, {@link #openConnection} and {@link #postOnMain}; the others throw UnsupportedOperationException there.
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

  /** Registers a handler for external {@code startService} / {@code startForegroundService} intents. */
  default void addStartServiceHandler(Function<Intent, ComponentName> handler) {
    throw new UnsupportedOperationException("addStartServiceHandler");
  }

  /** Registers a broadcast interceptor; returning {@code true} consumes the broadcast. */
  default void addBroadcastInterceptor(Predicate<Intent> interceptor) {
    throw new UnsupportedOperationException("addBroadcastInterceptor");
  }

  /** Registers an external {@link ContentProvider} under {@code authority}. */
  default void addContentProvider(String authority, ContentProvider provider) {
    throw new UnsupportedOperationException("addContentProvider");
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

  /** Makes a simulated package and its services visible to {@code PackageManager}. */
  default void addPackage(PackageInfo info, List<ResolveInfo> services) {
    addPackage(info, List.of(), services);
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

  /** Registers a system feature flag on {@code PackageManager} (e.g. automotive, XR, NFC HCE, Thread). */
  default void addSystemFeature(String feature, int version) {
    throw new UnsupportedOperationException("addSystemFeature");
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

  /** Device role for this instance (e.g. {@code "phone"}, {@code "watch"}, or configured scene role). */
  default String deviceRole() {
    throw new UnsupportedOperationException("deviceRole");
  }

  /** Path or endpoint of the multi-role scene peer socket if configured, or {@code null}. */
  default String scenePeerSocket() {
    throw new UnsupportedOperationException("scenePeerSocket");
  }

  /** The running Android {@link Application}. */
  Application application();

  /** Persistent state directory scoped to this plugin. */
  default Path stateDir() {
    throw new UnsupportedOperationException("stateDir");
  }

  /** Options passed for this plugin via {@code --plugin-opt <id>.<key>=<value>}. */
  default Map<String, String> options() {
    throw new UnsupportedOperationException("options");
  }

  /** Current simulated wall-clock time in milliseconds. */
  default long currentTimeMillis() {
    throw new UnsupportedOperationException("currentTimeMillis");
  }
}
