package dev.apksim;

import static dev.apksim.SafeParcels.beginSafeParcel;
import static dev.apksim.SafeParcels.finishSafeParcel;
import static dev.apksim.SafeParcels.writeIntField;
import static dev.apksim.SafeParcels.writeListField;
import static dev.apksim.SafeParcels.writeLongField;

import android.Manifest;
import android.app.Application;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.os.Build;
import android.os.Parcel;
import android.os.Process;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * What the person who carries the device is doing, told from the speed of the simulated location: still at a fixed
 * place or with none, walking, running, on a bicycle or in a vehicle on a route. The app's requests to be told of it are
 * kept here, on the main thread.
 */
final class DetectedActivities {
  private static final String EXTRA_RESULT = "com.google.android.location.internal.EXTRA_ACTIVITY_RESULT";
  private static final String EXTRA_TRANSITIONS = "com.google.android.location.internal.EXTRA_ACTIVITY_TRANSITION_RESULT";

  // DetectedActivity
  private static final int IN_VEHICLE = 0;
  private static final int ON_BICYCLE = 1;
  private static final int ON_FOOT = 2;
  private static final int STILL = 3;
  private static final int WALKING = 7;
  private static final int RUNNING = 8;

  private static final int ENTER = 0;
  private static final int EXIT = 1;

  /** How much sooner than its interval a result may come, as for the location updates. */
  private static final long INTERVAL_SLACK_MS = 50;

  private static final class Updates {
    final PendingIntent intent;
    final long interval;
    long lastAt;

    Updates(PendingIntent intent, long interval) {
      this.intent = intent;
      this.interval = interval;
    }
  }

  /** One of the transitions an app asked for, or that is made. */
  private record Transition(int activity, int type) {}

  private record Transitions(PendingIntent intent, List<Transition> wanted) {}

  private final List<Updates> updates = new ArrayList<>();
  private final List<Transitions> transitions = new ArrayList<>();
  private List<Integer> doing = List.of(STILL);

  /** The most exact name first: an app that asks for the most probable activity gets it. */
  private static List<Integer> at(Location fix) {
    float speed = fix == null || !fix.hasSpeed() ? 0 : fix.getSpeed();  // metres a second
    if (speed < 0.3) return List.of(STILL);
    if (speed < 2.2) return List.of(WALKING, ON_FOOT);
    if (speed < 4.5) return List.of(RUNNING, ON_FOOT);
    return List.of(speed < 9 ? ON_BICYCLE : IN_VEHICLE);
  }

  void requestUpdates(Application app, PendingIntent intent, long interval, Runnable done) {
    FusedLocationPilot.onMain(() -> {
      updates.removeIf(u -> u.intent.equals(intent));
      Updates u = new Updates(intent, interval);
      updates.add(u);
      done.run();
      tell(app, u, SystemClock.elapsedRealtime());
    });
  }

  void removeUpdates(PendingIntent intent, Runnable done) {
    FusedLocationPilot.onMain(() -> {
      updates.removeIf(u -> u.intent.equals(intent));
      done.run();
    });
  }

  void requestTransitions(Application app, PendingIntent intent, SafeParcels.Fields request, Runnable done) {
    List<Transition> wanted = new ArrayList<>();
    for (SafeParcels.Fields f : request.objects(1)) wanted.add(new Transition(f.integer(1, 0), f.integer(2, 0)));
    FusedLocationPilot.onMain(() -> {
      transitions.removeIf(t -> t.intent.equals(intent));
      Transitions t = new Transitions(intent, wanted);
      transitions.add(t);
      done.run();
      // What it is doing when asked is an activity it has just begun.
      tell(app, t, doing.stream().map(a -> new Transition(a, ENTER)).toList());
    });
  }

  void removeTransitions(PendingIntent intent, Runnable done) {
    FusedLocationPilot.onMain(() -> {
      transitions.removeIf(t -> t.intent.equals(intent));
      done.run();
    });
  }

  /** Asked again at each result: the app may lose the permission while its request stands. */
  static boolean permitted(Application app) {
    return app.getApplicationInfo().targetSdkVersion < Build.VERSION_CODES.Q
        || app.checkPermission(Manifest.permission.ACTIVITY_RECOGNITION, Process.myPid(), Process.myUid())
            == PackageManager.PERMISSION_GRANTED;
  }

  void moved(Application app, Location fix) {
    List<Integer> now = at(fix);
    boolean told = !(updates.isEmpty() && transitions.isEmpty()) && permitted(app);
    if (!now.equals(doing)) {
      List<Transition> made = new ArrayList<>();
      for (int a : doing) if (!now.contains(a)) made.add(new Transition(a, EXIT));
      for (int a : now) if (!doing.contains(a)) made.add(new Transition(a, ENTER));
      doing = now;
      if (told) for (Transitions t : List.copyOf(transitions)) tell(app, t, made);
    }
    if (!told) return;
    long at = SystemClock.elapsedRealtime();
    for (Updates u : List.copyOf(updates)) if (at - u.lastAt >= u.interval - INTERVAL_SLACK_MS) tell(app, u, at);
  }

  void clear() {
    updates.clear();
    transitions.clear();
    doing = List.of(STILL);
  }

  private void tell(Application app, Updates u, long now) {
    u.lastAt = now;
    Intent fill = new Intent();
    fill.putExtra(EXTRA_RESULT, marshalled(p -> {
      int result = beginSafeParcel(p);  // ActivityRecognitionResult
      writeListField(p, 1, doing, (out, activity) -> {
        int detected = beginSafeParcel(out);
        writeIntField(out, 1, activity);
        writeIntField(out, 2, 100);  // the confidence
        finishSafeParcel(out, detected);
      });
      writeLongField(p, 2, System.currentTimeMillis());
      writeLongField(p, 3, Math.max(1, now));
      finishSafeParcel(p, result);
    }));
    if (!FusedLocationPilot.send(app, u.intent, fill)) updates.remove(u);
  }

  private void tell(Application app, Transitions t, List<Transition> made) {
    List<Transition> wanted = made.stream().filter(t.wanted::contains).toList();
    if (wanted.isEmpty()) return;
    Intent fill = new Intent();
    fill.putExtra(EXTRA_TRANSITIONS, marshalled(p -> {
      int result = beginSafeParcel(p);  // ActivityTransitionResult
      writeListField(p, 1, wanted, (out, transition) -> {
        int event = beginSafeParcel(out);
        writeIntField(out, 1, transition.activity);
        writeIntField(out, 2, transition.type);
        writeLongField(out, 3, SystemClock.elapsedRealtimeNanos());
        finishSafeParcel(out, event);
      });
      finishSafeParcel(p, result);
    }));
    if (!FusedLocationPilot.send(app, t.intent, fill)) transitions.remove(t);
  }

  private static byte[] marshalled(Consumer<Parcel> writer) {
    Parcel p = Parcel.obtain();
    try {
      writer.accept(p);
      return p.marshall();
    } finally {
      p.recycle();
    }
  }
}
