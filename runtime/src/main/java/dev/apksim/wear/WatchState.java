package dev.apksim.wear;

import com.google.android.wearable.compat.WearableActivityController;
import dev.apksim.Answers;
import dev.apksim.Sensors;
import java.util.Locale;

/**
 * What a watch knows of its wearer, for what the system draws from it: a watch face, a complication. Each value is its
 * owner's ({@link Sensors}, WearableActivityController, {@link Weather}); only the step goal, which nothing else has, is
 * kept here.
 *
 * <p>Loaded by the `watch` command or by the first class that asks, on a watch only.
 */
public final class WatchState {
  private static final int STEP_GOAL = 10_000;  // a watch's until the wearer sets another

  private static volatile int stepGoal = STEP_GOAL;

  private WatchState() {}

  /** Beats per minute, NaN while there is no reading. */
  public static float heartRate() {
    return Sensors.heartRate();
  }

  public static int steps() {
    return (int) Sensors.steps();
  }

  public static int stepGoal() {
    return stepGoal;
  }

  public static boolean worn() {
    return Sensors.worn();
  }

  public static boolean ambient() {
    return WearableActivityController.ambient();
  }

  /** Between tests. */
  public static void reset() {
    stepGoal = STEP_GOAL;
  }

  /** `watch [step-goal N | weather ...]`. */
  public static String command(String[] a) {
    if (!Weather.present()) return Answers.failed("error: only a watch has this (--device watch)");
    if (a.length == 1) return describe();
    if (a[1].equals("weather")) return Weather.command(a);
    if (a.length != 3 || !a[1].equals("step-goal") || !a[2].matches("[1-9][0-9]{0,5}")) {
      return Answers.failed("error: usage: watch [step-goal N | weather ...]");
    }
    stepGoal = Integer.parseInt(a[2]);
    return describe();
  }

  private static String describe() {
    float bpm = heartRate();
    return String.format(Locale.ROOT, "watch %s, heart-rate %s, steps %d of %d, %s", worn() ? "worn" : "not worn",
        Float.isNaN(bpm) ? "none" : String.valueOf(Math.round(bpm)), steps(), stepGoal, ambient() ? "ambient" : "interactive");
  }
}
