package dev.apksim;

import android.os.Looper;
import android.os.MessageQueue;
import android.view.DisplayEventReceiver;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.robolectric.annotation.ClassName;
import org.robolectric.annotation.Filter;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowDisplayEventReceiver;
import org.robolectric.shadows.ShadowSystem;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/**
 * Robolectric's simulated vsync, kept on Android 17: Robolectric's own shadow stops at 16 (maxSdk on the class, so none
 * of its methods are found through a subclass either, and each one used is declared here), since its Choreographer
 * runs without vsync on 17. apksim undoes that (scripts/relocate-libs.java, patchShadowChoreographer). Every
 * Choreographer that asked for a vsync has it, not only the first one made.
 */
@Implements(value = DisplayEventReceiver.class, isInAndroidSdk = false)
public class ShadowSimDisplayEventReceiver extends ShadowDisplayEventReceiver {
  /** Robolectric's own side of a receiver, which gives it its vsyncs. */
  private record Side(WeakReference<DisplayEventReceiver> receiver, Object made) {}

  /** By the receiver's native pointer. */
  private static final Map<Long, Side> SIDES = new ConcurrentHashMap<>();
  /**
   * Those that wait for a vsync. Robolectric has one next vsync for the process, and the first receiver made uses it up,
   * asked or not. A Choreographer that does not get the vsync it asked for never asks again, so only one thread's, the
   * main one's as a rule, had any frames. With the time each asked at: the clock is at a vsync's time shortly before
   * the vsync is given, and one that asks in between, after a frame that ran late, waits for the next.
   */
  private static final Map<Side, Long> WAITING = new LinkedHashMap<>();
  /** The vsync is being given to those: one that asks again meanwhile waits for the next. Guarded by WAITING. */
  private static boolean giving;
  /** The first receiver made. Robolectric's reference is weak, and without it there would be no vsyncs. */
  private static volatile DisplayEventReceiver first;

  /** Android 17's, with no vsync source. */
  @Implementation(minSdk = 37)
  protected static long nativeInit(WeakReference<DisplayEventReceiver> receiver, WeakReference<Object> vsyncEventData,
      MessageQueue queue, int eventRegistration, long layerHandle) {
    long ptr = nativeInit(receiver, vsyncEventData, queue, 0, eventRegistration, layerHandle);
    Object all = ReflectionHelpers.getStaticField(ShadowDisplayEventReceiver.class, "nativeObjRegistry");
    SIDES.values().removeIf(s -> s.receiver.refersTo(null));
    SIDES.put(ptr, new Side(receiver, ReflectionHelpers.callInstanceMethod(all, "getNativeObject", ClassParameter.from(long.class, ptr))));
    if (first == null) first = receiver.get();
    return ptr;
  }

  /** Called on the receiver's own thread, as a Choreographer does. */
  @Implementation
  protected static void nativeScheduleVsync(long receiverPtr) {
    // Unpaused, as in test runs by default, the call below is the vsync already.
    if (!ShadowChoreographer.isPaused()) {
      ShadowDisplayEventReceiver.nativeScheduleVsync(receiverPtr);
      return;
    }
    Side side = SIDES.get(receiverPtr);
    // Before the vsync is asked for: one that comes in between takes it along.
    synchronized (WAITING) {
      if (side != null) WAITING.put(side, ShadowSystem.nanoTime());
    }
    boolean none = ShadowChoreographer.getNextVsyncTimeNanos() == 0;
    ShadowDisplayEventReceiver.nativeScheduleVsync(receiverPtr);
    // It may sleep with nothing to do.
    if (none && Looper.myLooper() != Looper.getMainLooper()) Host.wake();
  }

  /** The vsync, at the first receiver: the others that wait have it as well. */
  @Override
  protected void onVsync(long frameTimeNanos, int frame, Object vsyncEventData) {
    List<Side> others = List.of();
    boolean mine = true;
    Side next = null;
    synchronized (WAITING) {
      if (!giving && !WAITING.isEmpty()) {
        others = new ArrayList<>();
        for (var i = WAITING.entrySet().iterator(); i.hasNext();) {
          var asked = i.next();
          boolean self = asked.getKey().receiver.refersTo(realReceiver);
          // Not >=: one left over from an earlier test asked by a clock that has started again since.
          if (asked.getValue() == frameTimeNanos) {
            next = asked.getKey();
            if (self) mine = false;
            continue;
          }
          if (!self) others.add(asked.getKey());
          i.remove();
        }
        giving = !others.isEmpty();
      }
    }
    // What the late ones asked for may have been this vsync.
    if (next != null && ShadowChoreographer.getNextVsyncTimeNanos() == 0) {
      ReflectionHelpers.callInstanceMethod(next.made, "scheduleVsync");
      RealTimeClock.vsyncWanted();
    }
    if (mine) super.onVsync(frameTimeNanos, frame, vsyncEventData);
    if (others.isEmpty()) return;
    try {
      // Each comes back here, and posts its frame to its own looper.
      for (Side s : others) ReflectionHelpers.callInstanceMethod(s.made, "doVsync");
    } finally {
      synchronized (WAITING) {
        giving = false;
      }
    }
  }

  @Implementation
  protected static @ClassName("android.view.DisplayEventReceiver$VsyncEventData") Object nativeGetLatestVsyncEventData(
      long receiverPtr) {
    return ShadowDisplayEventReceiver.nativeGetLatestVsyncEventData(receiverPtr);
  }

  @Filter
  @Override
  protected void dispose() {
    super.dispose();
  }
}
