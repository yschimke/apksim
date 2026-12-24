package dev.apksim;

import android.Manifest;
import android.app.Application;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntConsumer;

/**
 * The app's geofences, judged at each fix the device has, on the main thread. A device takes up to minutes to notice
 * that it crossed one; here the next fix does.
 */
final class Geofences {
  private static final String EXTRA_TRANSITION = "com.google.android.location.intent.extra.transition";
  private static final String EXTRA_FENCES = "com.google.android.location.intent.extra.geofence_list";
  private static final String EXTRA_LOCATION = "com.google.android.location.intent.extra.triggering_location";

  // GeofenceStatusCodes
  private static final int NOT_AVAILABLE = 1000;
  private static final int TOO_MANY_GEOFENCES = 1001;
  private static final int TOO_MANY_PENDING_INTENTS = 1002;
  private static final int INSUFFICIENT_LOCATION_PERMISSION = 1004;

  private static final int MAX_GEOFENCES = 100;
  private static final int MAX_PENDING_INTENTS = 5;

  // Geofence's transitions, and the bits of the same value in a request's initial trigger
  private static final int ENTER = 1;
  private static final int EXIT = 2;
  private static final int DWELL = 4;

  private static final class Fence {
    final String id;
    final byte[] parcel;  // as the app sent it, and as its events give it back
    final double latitude;
    final double longitude;
    final float radius;
    final long expires;  // elapsed realtime, negative for never
    final int transitions;
    final int loiteringDelay;
    final PendingIntent intent;
    final int initialTrigger;
    Boolean inside;  // null until the first fix
    long since;
    boolean dwelt;

    Fence(SafeParcels.Fields f, PendingIntent intent, int initialTrigger) {
      id = f.string(1);
      parcel = f.marshall();
      expires = f.longer(2, -1);
      latitude = f.doubled(4, 0);
      longitude = f.doubled(5, 0);
      radius = f.floating(6, 0);
      transitions = f.integer(7, 0);
      loiteringDelay = f.integer(9, -1);
      this.intent = intent;
      this.initialTrigger = initialTrigger;
    }

    /** The transitions that being {@code nowInside} makes, as bits. */
    int moved(boolean nowInside, long now) {
      int made = 0;
      if (inside == null) {
        made = (nowInside ? ENTER : EXIT) & initialTrigger;
        since = now;
        dwelt = (initialTrigger & DWELL) == 0;  // else only after it has been left and entered again
      } else if (inside != nowInside) {
        made = nowInside ? ENTER : EXIT;
        since = now;
        dwelt = false;
      }
      inside = nowInside;
      if (inside && !dwelt && now - since >= loiteringDelay) {
        dwelt = true;
        made |= DWELL;
      }
      return made & transitions;
    }
  }

  private record Event(PendingIntent intent, int transition) {}

  private final Map<String, Fence> fences = new LinkedHashMap<>();

  /** Adds a GeofencingRequest's, and gives {@code done} the status code. */
  void add(Application app, SafeParcels.Fields request, PendingIntent intent, IntConsumer done) {
    List<Fence> added = new ArrayList<>();
    int initialTrigger = request.integer(2, 0);
    for (SafeParcels.Fields f : request.objects(1)) added.add(new Fence(f, intent, initialTrigger));
    FusedLocationPilot.onMain(() -> {
      int status = refusal(app, added);
      done.accept(status);
      if (status != GmsBinder.STATUS_SUCCESS) return;
      for (Fence f : added) fences.put(f.id, f);  // one with the id of another takes its place
      Location last = FusedLocationPilot.lastLocation(app);
      if (last != null) moved(app, last);
    });
  }

  private int refusal(Application app, List<Fence> added) {
    if (!permitted(app)) return INSUFFICIENT_LOCATION_PERMISSION;
    if (!FusedLocationPilot.locationEnabled(app)) return NOT_AVAILABLE;
    dropExpired(SystemClock.elapsedRealtime());
    Map<String, Fence> then = new LinkedHashMap<>(fences);
    for (Fence f : added) then.put(f.id, f);
    if (then.size() > MAX_GEOFENCES) return TOO_MANY_GEOFENCES;
    Set<PendingIntent> intents = new HashSet<>();
    for (Fence f : then.values()) intents.add(f.intent);
    return intents.size() > MAX_PENDING_INTENTS ? TOO_MANY_PENDING_INTENTS : GmsBinder.STATUS_SUCCESS;
  }

  private void dropExpired(long now) {
    fences.values().removeIf(f -> f.expires >= 0 && now >= f.expires);
  }

  /** The exact location, and for an app that targets Android 10 the location in the background too. */
  private static boolean permitted(Application app) {
    return FusedLocationPilot.hasFinePermission(app)
        && (app.getApplicationInfo().targetSdkVersion < Build.VERSION_CODES.Q
            || app.checkPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION, Process.myPid(), Process.myUid())
                == PackageManager.PERMISSION_GRANTED);
  }

  /** Removes those with {@code ids}, or when null those of {@code intent}. */
  void remove(List<String> ids, PendingIntent intent, Runnable done) {
    FusedLocationPilot.onMain(() -> {
      if (ids != null) fences.keySet().removeAll(ids);
      else fences.values().removeIf(f -> f.intent.equals(intent));
      done.run();
    });
  }

  void moved(Application app, Location fix) {
    if (fences.isEmpty() || fix == null || !permitted(app)) return;
    long now = SystemClock.elapsedRealtime();
    dropExpired(now);
    Map<Event, ArrayList<byte[]>> events = new LinkedHashMap<>();
    float[] distance = new float[1];
    for (Fence f : fences.values()) {
      Location.distanceBetween(f.latitude, f.longitude, fix.getLatitude(), fix.getLongitude(), distance);
      int made = f.moved(distance[0] <= f.radius, now);
      for (int transition : new int[] {ENTER, EXIT, DWELL}) {
        if ((made & transition) == 0) continue;
        events.computeIfAbsent(new Event(f.intent, transition), e -> new ArrayList<>()).add(f.parcel);
      }
    }
    events.forEach((event, crossed) -> {
      Intent fill = new Intent();
      fill.putExtra(EXTRA_TRANSITION, event.transition);
      fill.putExtra(EXTRA_FENCES, crossed);
      fill.putExtra(EXTRA_LOCATION, new Location(fix));
      if (!FusedLocationPilot.send(app, event.intent, fill)) {
        fences.values().removeIf(f -> f.intent.equals(event.intent));
      }
    });
  }

  void clear() {
    fences.clear();
  }
}
