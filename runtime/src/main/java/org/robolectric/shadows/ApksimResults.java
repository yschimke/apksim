package org.robolectric.shadows;

import android.app.ActivityThread;
import android.content.Intent;
import java.util.List;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers;

/** The starts the app asked for, as ShadowInstrumentation keeps them. */
public final class ApksimResults {
  private ApksimResults() {}

  private static ShadowInstrumentation instrumentation() {
    ActivityThread thread = (ActivityThread) RuntimeEnvironment.getActivityThread();
    return Shadow.extract(thread.getInstrumentation());
  }

  /** Read the fragment target when taking the start, before a nested start can replace it. */
  public static String target(Intent intent) {
    return instrumentation().getTargetAndRequestCodeForIntent(intent).target;
  }

  /** Takes the start that waits longest, or null: Robolectric's getNextStartedActivityForResult takes the newest. */
  public static ShadowActivity.IntentForResult first() {
    ShadowInstrumentation instrumentation = instrumentation();
    if (instrumentation.peekNextStartedActivityForResult() == null) return null;
    List<ShadowActivity.IntentForResult> starts = ReflectionHelpers.getField(instrumentation, "startedActivitiesForResults");
    return starts.remove(0);
  }
}
