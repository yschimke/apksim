package dev.apksim.wear;

import dev.apksim.Answers;
import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import java.util.function.Function;

/**
 * Watch-gated entry point for Wear OS platform services and headless hosts.
 *
 * <p>Loaded strictly on demand when running on a watch device or when a Wear control command /
 * launch flag ({@code --tile}, {@code --watchface}) is used, ensuring zero classloading or memory overhead on ordinary phone launches and standby JVMs.
 */
public final class WearServices {
  /** The device commands (DeviceControls.run), which show a tile as {@code tile show} does, and a watch face; set by Host. */
  private static Function<String[], String> device;

  private WearServices() {}

  public static void device(Function<String[], String> run) {
    device = run;
  }

  /** {@code tile show COMPONENT} or {@code watchface show COMPONENT}: its answer. */
  private static String show(String what, String component) {
    return device == null ? Answers.failed("error: no window") : device.apply(new String[] {what, "show", component});
  }

  /** Ambient mode for the older shared library's activities and for the Wear SDK's AmbientManager: whether anything heard it. */
  public static boolean setAmbient(boolean on, boolean burnIn, boolean lowBit) {
    boolean legacyTold = com.google.android.wearable.compat.WearableActivityController.setAmbient(on, burnIn, lowBit);
    boolean modernTold = com.google.wear.services.ambient.AmbientManager.dispatchAmbient(on, burnIn, lowBit);
    return legacyTold || modernTold;
  }

  /** Starts opt-in headless Wear hosts requested at launch ({@code --tile}, {@code --watchface}). */
  public static void startLaunchHosts(Application app) {
    String tile = System.getProperty("apksim.tile");
    if (tile != null && !tile.isEmpty()) {
      // Once the first activity is up, so that the tile opens above it.
      new Handler(Looper.getMainLooper()).post(() -> System.err.println("[apksim] --tile: " + show("tile", tile)));
    }
    String wf = System.getProperty("apksim.watchface");
    if (wf != null && !wf.isEmpty()) {
      new Handler(Looper.getMainLooper()).post(() -> System.err.println("[apksim] --watchface: " + show("watchface", wf)));
    }
  }

  /** Resets all Wear OS runtime state between {@code --instrument} tests. */
  public static void reset() {
    com.google.wear.services.ambient.AmbientManager.reset();
    device = null;
    com.google.wear.services.remoteinteractions.RemoteInteractionsManager.reset();
    com.google.wear.services.watchfaces.watchfacepush.WatchFacePushManager.reset();
  }
}
