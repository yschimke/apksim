package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.util.LinkedHashMap;
import java.util.Map;

/** AlarmManager: alarms live as long as this launch and fire on the guest's own queues, never through the host OS. */
final class GuestAlarms {
  static final String MANAGER = "Landroid/app/AlarmManager;", INFO = "Landroid/app/AlarmManager$AlarmClockInfo;";
  private static final String P = PendingIntents.TYPE, LISTENER = "Landroid/app/AlarmManager$OnAlarmListener;", S = "Ljava/lang/String;";
  private static final long MINUTE = 60_000;

  private record Clock(long trigger, Obj show) {}
  private record Alarm(Obj task, Obj clock) {}

  private final Map<Object, Alarm> scheduled = new LinkedHashMap<>();
  private final Vm vm;
  private GuestAlarms(Vm vm) { this.vm = vm; }

  static GuestAlarms of(Vm vm) { return vm.state(GuestAlarms.class, GuestAlarms::new); }

  // Listeners are told apart by identity, PendingIntents by their token.
  private static Object key(Object target) {
    return target instanceof Obj o && o.data instanceof PendingIntents.Token t ? t : new IdentityKey(target);
  }
  private record IdentityKey(Object value) {
    @Override public boolean equals(Object o) { return o instanceof IdentityKey k && k.value == value; }
    @Override public int hashCode() { return System.identityHashCode(value); }
  }

  synchronized void cancel(Object target) {
    Alarm previous = scheduled.remove(key(target));
    if (previous != null) vm.framework.loopers.remove(previous.task, previous.task);
  }

  boolean exact() {
    var manifest = vm.framework.manifest;
    if (manifest == null || manifest.requests("android.permission.USE_EXACT_ALARM") || manifest.targetSdk() < 31) return true;
    // Granted at install below target 33. From there a fresh install starts without it.
    return manifest.requests("android.permission.SCHEDULE_EXACT_ALARM");
  }

  private synchronized void schedule(Object target, int type, long trigger, long every, Obj clock, Object queue, boolean executor) {
    if (type < 0 || type > 3) throw new Vm.Thrown(new IllegalArgumentException("Invalid alarm type " + type));
    cancel(target);
    long now = type < 2 ? System.currentTimeMillis() : vm.framework.now();
    Obj[] task = new Obj[1];
    task[0] = Tasks.of(() -> {
      synchronized (this) {
        Alarm alarm = scheduled.get(key(target));
        if (alarm == null || alarm.task != task[0]) return;
        if (every <= 0) scheduled.remove(key(target));
        else vm.framework.loopers.post(task[0], task[0], every);
      }
      if (target instanceof Obj o && o.data instanceof PendingIntents.Token) PendingIntents.of(vm).send(o, 0, null, null, null, false);
      else {
        Runnable tell = () -> vm.call(target, "onAlarm", "()V");
        if (executor) Tasks.execute(vm, queue, tell);
        else Tasks.post(vm, queue, tell);
      }
    });
    scheduled.put(key(target), new Alarm(task[0], clock));
    vm.framework.loopers.post(task[0], task[0], Math.max(0, trigger - now));
  }

  private synchronized Obj nextClock() {
    Obj earliest = null;
    for (Alarm alarm : scheduled.values())
      if (alarm.clock != null && (earliest == null || ((Clock) alarm.clock.data).trigger < ((Clock) earliest.data).trigger)) earliest = alarm.clock;
    return earliest;
  }

  private void requireExact() {
    if (!exact()) throw new Vm.Thrown(new SecurityException("Caller " + vm.framework.context.pkg
        + " needs to hold android.permission.SCHEDULE_EXACT_ALARM or android.permission.USE_EXACT_ALARM to set exact alarms."));
  }

  private static Obj pending(Object target) {
    if (target == null) throw new Vm.Thrown(new IllegalArgumentException("Invalid alarm operation: null"));
    return (Obj) target;
  }

  static Object call(Vm vm, String owner, String method, Obj self, Object[] a) {
    if (self == null) return Platform.MISSING;
    GuestAlarms all = of(vm);
    if (owner.equals(INFO)) {
      return switch (method) {
        case "<init>(J" + P + ")V" -> { self.data = new Clock((long) a[0], (Obj) a[1]); yield null; }
        case "getTriggerTime()J" -> ((Clock) self.data).trigger;
        case "getShowIntent()" + P -> ((Clock) self.data).show;
        default -> Platform.MISSING;
      };
    }
    switch (method) {
      case "canScheduleExactAlarms()Z" -> { return all.exact() ? 1 : 0; }
      case "getNextAlarmClock()" + INFO -> { return all.nextClock(); }
      case "cancel(" + P + ")V", "cancel(" + LISTENER + ")V" -> {
        if (a[0] == null) throw new Vm.Thrown(new NullPointerException("cancel() called with a null " + (method.contains("Pending") ? "PendingIntent" : "OnAlarmListener")));
        all.cancel(a[0]);
      }
      case "cancelAll()V" -> {
        synchronized (all) {
          for (Alarm alarm : all.scheduled.values()) vm.framework.loopers.remove(alarm.task, alarm.task);
          all.scheduled.clear();
        }
      }
      case "setAlarmClock(" + INFO + P + ")V" -> {
        all.requireExact();
        Obj info = (Obj) a[0];
        all.schedule(pending(a[1]), 0, ((Clock) info.data).trigger, 0, info, null, false);
      }
      case "setExact(IJ" + P + ")V", "setExactAndAllowWhileIdle(IJ" + P + ")V" -> {
        all.requireExact();
        all.schedule(pending(a[2]), (int) a[0], (long) a[1], 0, null, null, false);
      }
      // Inexact alarms may run any time in their window. This one runs them at its start.
      case "set(IJ" + P + ")V", "setAndAllowWhileIdle(IJ" + P + ")V" -> all.schedule(pending(a[2]), (int) a[0], (long) a[1], 0, null, null, false);
      case "setWindow(IJJ" + P + ")V" -> all.schedule(pending(a[3]), (int) a[0], (long) a[1], 0, null, null, false);
      case "setRepeating(IJJ" + P + ")V", "setInexactRepeating(IJJ" + P + ")V" ->
          all.schedule(pending(a[3]), (int) a[0], (long) a[1], Math.max(MINUTE, (long) a[2]), null, null, false);
      case "set(IJ" + S + LISTENER + "Landroid/os/Handler;)V", "setExact(IJ" + S + LISTENER + "Landroid/os/Handler;)V" ->
          all.schedule(a[3], (int) a[0], (long) a[1], 0, null, a[4], false);
      case "setWindow(IJJ" + S + LISTENER + "Landroid/os/Handler;)V" -> all.schedule(a[4], (int) a[0], (long) a[1], 0, null, a[5], false);
      case "setWindow(IJJ" + S + "Ljava/util/concurrent/Executor;" + LISTENER + ")V" -> all.schedule(a[5], (int) a[0], (long) a[1], 0, null, a[4], true);
      default -> { return Platform.MISSING; } // setTime and setTimeZone need permissions no app is granted
    }
    return null;
  }
}
