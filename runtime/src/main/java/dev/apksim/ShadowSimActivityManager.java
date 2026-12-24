package dev.apksim;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityManager.RunningAppProcessInfo;
import android.app.Application;
import android.content.Intent;
import android.content.pm.ConfigurationInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.os.Process;
import android.util.Size;
import java.util.ArrayList;
import java.util.List;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowActivityManager;
import org.robolectric.util.ReflectionHelpers;

/**
 * What a device's ActivityManager knows and Robolectric answers with zeros or nothing: the memory (an app divided
 * availMem by totalMem 0), the GLES version and input devices of getDeviceConfigurationInfo (reqGlEsVersion 0: "OpenGL
 * ES not supported"), and the app's task ({@link AppTasks}). Each is worked out in the call; what a test set through
 * ShadowActivityManager wins.
 */
@Implements(ActivityManager.class)
public class ShadowSimActivityManager extends ShadowActivityManager {
  private static final long MB = 1L << 20;
  // A phone sold with 8 GB: what the kernel leaves of it, what the system and other apps use, what the launcher and
  // low-memory killer keep. The host's own memory is not shown: an app on a 64 GB Mac must not pick tablet-sized caches.
  private static final long ADVERTISED = 8192 * MB;
  private static final long TOTAL = 7600 * MB;
  private static final long OTHERS = 3000 * MB;
  private static final long CACHED = 2600 * MB;
  private static final long THRESHOLD = 216 * MB;

  private static volatile int importance = RunningAppProcessInfo.IMPORTANCE_FOREGROUND;

  /** Where the app's process stands, set as it goes behind the home or lock screen and comes back: libraries ask it. */
  static void importance(int now) {
    importance = now;
  }

  /**
   * The app's process is always in it, as on a device. Robolectric lists it once for each ActivityManager made since the
   * last reset, every one as in front: one a library kept from an earlier test then said that the app does not run.
   */
  @Implementation
  @Override
  protected List<RunningAppProcessInfo> getRunningAppProcesses() {
    List<RunningAppProcessInfo> running = super.getRunningAppProcesses();
    if (running == null) {
      Application app = RuntimeEnvironment.getApplication();
      if (app == null) return null;
      RunningAppProcessInfo only = new RunningAppProcessInfo(
          app.getApplicationInfo().processName, Process.myPid(), new String[] {app.getPackageName()});
      only.uid = Process.myUid();
      only.importance = RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
      running = List.of(only);
    }
    List<RunningAppProcessInfo> out = new ArrayList<>();
    for (RunningAppProcessInfo p : running) {
      if (p.pid == Process.myPid() && importance != RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
        RunningAppProcessInfo own = new RunningAppProcessInfo(p.processName, p.pid, p.pkgList);
        own.uid = p.uid;
        own.importance = importance;
        p = own;
      }
      out.add(p);
    }
    return out;
  }

  @Implementation
  protected static void getMyMemoryState(RunningAppProcessInfo out) {
    ShadowActivityManager.getMyMemoryState(out);
    if (importance != RunningAppProcessInfo.IMPORTANCE_FOREGROUND) out.importance = importance;
  }

  @Implementation(minSdk = 34, methodName = "getMemoryInfo")
  @Override
  protected void getMemoryInfoU(ActivityManager.MemoryInfo out) {
    if (ReflectionHelpers.getStaticField(ShadowActivityManager.class, "memoryInfo") != null) {
      super.getMemoryInfoU(out);
      return;
    }
    long[] memory = memory();
    out.advertisedMem = ADVERTISED;
    out.totalMem = memory[0];
    out.availMem = memory[1];
    out.freeMem = memory[2];  // without what could be reclaimed
    out.threshold = THRESHOLD;
    out.lowMemory = false;
  }

  /** The device's memory in bytes: all of it, what an app could have, and what is free. /proc/meminfo's too (DevicePaths). */
  static long[] memory() {
    Runtime r = Runtime.getRuntime();
    long available = Math.max(2 * THRESHOLD, TOTAL - OTHERS - (r.totalMemory() - r.freeMemory()));
    return new long[] {TOTAL, available, Math.max(THRESHOLD, available - CACHED)};
  }

  /** As ActivityTaskManagerService fills it: from the device's configuration, and the GLES version gl/ gives (3.0). */
  @Implementation
  @Override
  protected ConfigurationInfo getDeviceConfigurationInfo() {
    if (ReflectionHelpers.getField(this, "configurationInfo") != null) return super.getDeviceConfigurationInfo();
    Configuration c = Device.configuration();
    ConfigurationInfo info = new ConfigurationInfo();
    info.reqTouchScreen = c.touchscreen;
    info.reqKeyboardType = c.keyboard;
    info.reqNavigation = c.navigation;
    if (c.navigation == Configuration.NAVIGATION_DPAD || c.navigation == Configuration.NAVIGATION_TRACKBALL) {
      info.reqInputFeatures |= ConfigurationInfo.INPUT_FEATURE_FIVE_WAY_NAV;
    }
    if (c.keyboard != Configuration.KEYBOARD_UNDEFINED && c.keyboard != Configuration.KEYBOARD_NOKEYS) {
      info.reqInputFeatures |= ConfigurationInfo.INPUT_FEATURE_HARD_KEYBOARD;
    }
    info.reqGlEsVersion = 0x00030000;
    return info;
  }

  @Implementation
  @Override
  protected List<ActivityManager.AppTask> getAppTasks() {
    List<ActivityManager.AppTask> set = super.getAppTasks();
    return set.isEmpty() ? AppTasks.get() : set;
  }

  /** The system's own dimensions for it (192 dp square on a phone). */
  @Implementation
  protected Size getAppTaskThumbnailSize() {
    Resources r = Resources.getSystem();
    return new Size(r.getDimensionPixelSize(com.android.internal.R.dimen.thumbnail_width),
        r.getDimensionPixelSize(com.android.internal.R.dimen.thumbnail_height));
  }

  /** There are no Recents to add an entry to: -1, the documented "the add failed". */
  @Implementation
  protected int addAppTask(Activity activity, Intent intent, ActivityManager.TaskDescription description, Bitmap thumbnail) {
    return -1;
  }
}
