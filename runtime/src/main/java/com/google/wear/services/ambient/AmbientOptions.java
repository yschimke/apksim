package com.google.wear.services.ambient;

import android.app.Activity;
import android.content.ComponentName;
import com.google.wear.services.ambient.AmbientComponentState.ActivityStateRegistry;
import com.google.wear.services.ambient.AmbientComponentState.WatchFaceStateRegistry;
import com.google.wear.services.ambient.AmbientManager.AmbientComponentListener;
import com.google.wear.services.ambient.AmbientManager.AmbientTransitionListener;

public final class AmbientOptions {
  final Activity activity;
  final ActivityStateRegistry registry;
  final AmbientComponentListener listener;
  final boolean watchFace;

  private AmbientOptions(Activity activity, ActivityStateRegistry registry, AmbientComponentListener listener,
      boolean watchFace) {
    this.activity = activity;
    this.registry = registry;
    this.listener = listener;
    this.watchFace = watchFace;
  }

  /** A watch face has no activity: the manager keeps its controller ({@link AmbientManager#dispatchAmbient}). */
  public static AmbientOptions makeWatchFaceOptions(ComponentName watchFace, WatchFaceStateRegistry registry,
      AmbientComponentListener listener, AmbientTransitionListener transitions) {
    return new AmbientOptions(null, null, listener, true);
  }

  public static AmbientOptions makeActivityOptions(Activity activity, ActivityStateRegistry registry,
      AmbientComponentListener listener, AmbientTransitionListener transitions) {
    return new AmbientOptions(activity, registry, listener, false);
  }
}
