package dev.apksim;

import android.Manifest;
import android.app.Application;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;

/**
 * Opt-in GMS Fused Location pilot for issue #1011, built into {@code work/experimental/gms-location.jar}
 * (outside the default {@code work/apksim.jar}) and loaded only when {@code --experimental-gms-location}
 * is passed.
 *
 * <p>Backed by {@link ExternalBinders} and {@link LocationSim}. Serves unmodified
 * {@code com.google.android.gms:play-services-location} clients ({@link LocationService}): the last and the current
 * location, updates, geofences, the detected activity and the settings check, with fine vs. coarse-only permission enforcement matching Android's
 * {@code LocationFudger} (~2 km coarsening when only {@code ACCESS_COARSE_LOCATION} is granted).
 */
public final class FusedLocationPilot {
  private static final String ACTION_START =
      "com.google.android.location.internal.GoogleLocationManagerService.START";
  private static final ComponentName COMPONENT = new ComponentName(
      GmsPackages.GMS, "com.google.android.location.internal.GoogleLocationManagerService");

  // Android LocationFudger default coarse accuracy / grid step (~2000 m).
  private static final double COARSE_GRID_METERS = 2000.0;
  private static final float COARSE_ACCURACY_METERS = 2000.0f;

  private static volatile Location lastLocation;
  /** What the app asked to be told of; one for the process, as a client in a static outlives a test. */
  static final LocationUpdates UPDATES = new LocationUpdates();
  static final Geofences GEOFENCES = new Geofences();
  static final DetectedActivities ACTIVITIES = new DetectedActivities();

  private FusedLocationPilot() {}

  public static void install(Application app) {
    lastLocation = initialLocationFromProperty();
    GmsPackages.install(app, COMPONENT, ACTION_START);
    ExternalBinders.registerLasting(
        COMPONENT,
        i -> i != null && (ACTION_START.equals(i.getAction()) || COMPONENT.equals(i.getComponent())),
        i -> new LocationService(app));
    ExternalBinders.registerCommand("gms-location", a -> LocationCommand.run(app, a));

    LocationSim.setObserver(loc -> {
      Location fix = null;
      if (loc != null) {
        fix = new Location(loc);
        fix.setProvider("fused");
      }
      lastLocation = fix;
      UPDATES.moved(app, fix);
      GEOFENCES.moved(app, fix);
      ACTIVITIES.moved(app, fix);
    });
    // In a running instance Host sends the fixes; the requests of a test need them too.
    if (TestActivities.testRun() && lastLocation != null) LocationSim.testRun(app);
  }

  public static void reset() {
    lastLocation = null;
    UPDATES.clear();
    GEOFENCES.clear();
    ACTIVITIES.clear();
    LocationSim.setObserver(null);
  }

  private static Location initialLocationFromProperty() {
    String prop = System.getProperty("apksim.location");
    if (prop == null || prop.isBlank()) return null;
    String[] parts = prop.trim().split("[,\\s]+");
    if (parts.length < 2) return null;
    try {
      Location l = new Location("fused");
      l.setLatitude(Double.parseDouble(parts[0]));
      l.setLongitude(Double.parseDouble(parts[1]));
      l.setAccuracy(5f);
      l.setTime(System.currentTimeMillis());
      l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
      return l;
    } catch (NumberFormatException ignored) {
      return null;
    }
  }

  static void onMain(Runnable r) {
    new Handler(Looper.getMainLooper()).post(r);
  }

  /** Sends one of the app's PendingIntents with {@code fill} added. False when it is no use to send it again. */
  static boolean send(Application app, PendingIntent intent, Intent fill) {
    try {
      intent.send(app, 0, fill);
      return true;
    } catch (PendingIntent.CanceledException cancelled) {
      return false;
    } catch (RuntimeException e) {
      System.err.println("[apksim] Play services stand-in: an app's PendingIntent could not be sent: " + e);
      return false;
    }
  }

  static boolean hasFinePermission(Application app) {
    if (app == null) return false;
    return app.checkPermission(Manifest.permission.ACCESS_FINE_LOCATION, Process.myPid(), Process.myUid())
        == PackageManager.PERMISSION_GRANTED;
  }

  static boolean hasCoarsePermission(Application app) {
    if (app == null) return false;
    return app.checkPermission(Manifest.permission.ACCESS_COARSE_LOCATION, Process.myPid(), Process.myUid())
        == PackageManager.PERMISSION_GRANTED;
  }

  private static double wrapLongitude(double lon) {
    if (!Double.isFinite(lon)) return 0.0;
    double wrapped = Math.IEEEremainder(lon, 360.0);
    return wrapped == -0.0 ? 0.0 : wrapped;
  }

  /**
   * Returns a coarsened copy of {@code fine}, matching Android's {@code LocationFudger} behavior
   * when the caller holds only {@code ACCESS_COARSE_LOCATION} (never returns precise coordinates,
   * accuracy &gt;= 2000 m, fine-only fields stripped, latitude in [-90, 90], longitude wrapped to
   * [-180, 180]).
   */
  private static Location coarsenLocation(Location fine) {
    Location coarse = new Location(fine);
    double latDeg = COARSE_GRID_METERS / 111_000.0;
    double cosLat = Math.max(0.01, Math.cos(Math.toRadians(fine.getLatitude())));
    double lonDeg = COARSE_GRID_METERS / (111_000.0 * cosLat);
    double cLat = Math.round(fine.getLatitude() / latDeg) * latDeg;
    double cLon = wrapLongitude(Math.round(fine.getLongitude() / lonDeg) * lonDeg);
    // Guarantee the coarsened point never accidentally equals the exact fine coordinates.
    if (Math.abs(cLat - fine.getLatitude()) < 1e-5
        && Math.abs(wrapLongitude(cLon - fine.getLongitude())) < 1e-5) {
      cLat = (cLat + latDeg * 0.5 <= 90.0) ? (cLat + latDeg * 0.5) : (cLat - latDeg * 0.5);
    }
    cLat = Math.max(-90.0, Math.min(90.0, cLat));
    cLon = wrapLongitude(cLon);
    coarse.setLatitude(cLat);
    coarse.setLongitude(cLon);
    coarse.setAccuracy(Math.max(fine.getAccuracy(), COARSE_ACCURACY_METERS));
    coarse.removeAltitude();
    coarse.removeSpeed();
    coarse.removeBearing();
    coarse.removeVerticalAccuracy();
    coarse.removeSpeedAccuracy();
    coarse.removeBearingAccuracy();
    return coarse;
  }

  /** The last fix, null while the device's location is switched off. */
  static Location lastLocation(Application app) {
    return locationEnabled(app) ? lastLocation : null;
  }

  /** Whether the device's location is switched on. */
  static boolean locationEnabled(Application app) {
    LocationManager manager = app.getSystemService(LocationManager.class);
    return manager == null || manager.isLocationEnabled();
  }

  /** {@code l} as the app may see it: null without a permission, coarse with only the coarse one or if asked for. */
  static Location forApp(Application app, Location l, boolean coarse) {
    if (l == null) return null;
    if (!coarse && hasFinePermission(app)) return new Location(l);
    return hasFinePermission(app) || hasCoarsePermission(app) ? coarsenLocation(l) : null;
  }

  /** Milliseconds since the fix. */
  static long age(Location l) {
    return Math.max(0, SystemClock.elapsedRealtime() - l.getElapsedRealtimeNanos() / 1_000_000);
  }
}
