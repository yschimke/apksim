package dev.apksim.wear;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import dev.apksim.wear.launcher.WearLauncherHost;
import dev.apksim.wear.watchface.WatchFaceHost;
import java.util.function.Function;

/**
 * Watch-gated entry point for Wear OS platform services and headless hosts.
 *
 * <p>Loaded strictly on demand when running on a watch device or when a Wear control command /
 * launch flag ({@code --tile}, {@code --watchface}, {@code --dwf-runtime}, {@code --launcher}) is
 * used, ensuring zero classloading or memory overhead on ordinary phone launches and standby JVMs.
 */
public final class WearServices {
  /** The device commands (DeviceControls.run), which show a tile as {@code tile show} does; set by Host. */
  private static Function<String[], String> device;

  private WearServices() {}

  public static void device(Function<String[], String> run) {
    device = run;
  }

  /** {@code tile show COMPONENT}: its answer. */
  public static String showTile(String component) {
    return device == null ? "error: no window" : device.apply(new String[] {"tile", "show", component});
  }

  /** Configures the DWF runtime if requested. */
  public static synchronized void install(Application app) {
    WatchFaceHost.configureDwfRuntime(app);
  }

  /** Ambient mode for the older shared library's activities and for the Wear SDK's AmbientManager: whether anything heard it. */
  public static boolean setAmbient(boolean on, boolean burnIn, boolean lowBit) {
    boolean legacyTold = com.google.android.wearable.compat.WearableActivityController.setAmbient(on, burnIn, lowBit);
    boolean modernTold = com.google.wear.services.ambient.AmbientManager.dispatchAmbient(on, burnIn, lowBit);
    return legacyTold || modernTold;
  }

  /** Starts opt-in headless Wear hosts requested at launch ({@code --tile}, {@code --watchface}, {@code --launcher}). */
  public static void startLaunchHosts(Application app) {
    String tile = System.getProperty("apksim.tile");
    if (tile != null && !tile.isEmpty()) {
      // Once the first activity is up, so that the tile opens above it.
      new Handler(Looper.getMainLooper()).post(() -> System.err.println("[apksim] --tile: " + showTile(tile)));
    }
    String wf = System.getProperty("apksim.watchface");
    if (wf != null && !wf.isEmpty()) {
      String out = WatchFaceHost.showWatchFace(app, wf);
      System.err.println("[apksim] --watchface: " + out);
    }
    WearLauncherHost.startIfRequested(app);
  }

  /** Dispatches Wear OS control commands; returns {@code null} if {@code a[0]} is not a Wear command. */
  public static String command(Application app, String[] a) {
    if (a == null || a.length == 0) return null;
    return switch (a[0]) {
      case "complication" -> WatchFaceHost.complicationCommand(app, a);
      case "watchface" -> WatchFaceHost.watchfaceCommand(app, a);
      case "launcher" -> WearLauncherHost.command(app, a);
      default -> null;
    };
  }

  /** Resets all Wear OS runtime state between {@code --instrument} tests. */
  public static void reset() {
    com.google.wear.services.ambient.AmbientManager.reset();
    device = null;
    WatchFaceHost.reset();
    WearLauncherHost.reset();
    com.google.wear.services.remoteinteractions.RemoteInteractionsManager.reset();
    com.google.wear.services.watchfaces.watchfacepush.WatchFacePushManager.reset();
  }
}
