package com.google.wear.services.ambient;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import com.google.android.wearable.compat.WearableActivityController;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

/** The callbacks of activities and watch faces for wear-sdk. The shared library owns ambient state, lifecycle filtering and minute ticks. */
public final class AmbientManager {
  public static final AmbientManager INSTANCE = new AmbientManager();

  public static final String EXTRA_BURN_IN_PROTECTION = WearableActivityController.EXTRA_BURN_IN_PROTECTION;
  public static final String EXTRA_LOWBIT_AMBIENT = WearableActivityController.EXTRA_LOWBIT_AMBIENT;

  /** apksim's own callback for a component without an activity (the platform fixture registers one). */
  public interface AmbientCallback {
    default void onEnterAmbient(Bundle ambientDetails) {}
    default void onUpdateAmbient() {}
    default void onExitAmbient() {}
  }

  private record Registration(Executor executor, AmbientCallback callback) {}

  private static final List<Registration> CALLBACKS = new CopyOnWriteArrayList<>();
  private static volatile Bundle details;  // null when interactive

  private AmbientManager() {}

  public static AmbientManager getInstance() {
    return INSTANCE;
  }

  public void registerAmbientCallback(Executor executor, AmbientCallback callback) {
    if (callback == null) return;
    unregisterAmbientCallback(callback);
    Executor on = executor != null ? executor : new Handler(Looper.getMainLooper())::post;
    CALLBACKS.add(new Registration(on, callback));
    Bundle now = details;
    if (now != null) on.execute(() -> callback.onEnterAmbient(new Bundle(now)));
  }

  public void unregisterAmbientCallback(AmbientCallback callback) {
    CALLBACKS.removeIf(r -> r.callback == callback);
  }

  /** Tells the callbacks; activities and watch faces are told by {@link WearableActivityController#setAmbient}. */
  public static boolean dispatchAmbient(boolean on, boolean burnIn, boolean lowBit) {
    Bundle b = new Bundle();
    b.putBoolean(EXTRA_BURN_IN_PROTECTION, burnIn);
    b.putBoolean(EXTRA_LOWBIT_AMBIENT, lowBit);
    boolean changed = on != (details != null);
    details = on ? b : null;
    if (!changed) return false;
    for (Registration r : CALLBACKS) {
      r.executor.execute(() -> {
        if (on) r.callback.onEnterAmbient(new Bundle(b));
        else r.callback.onExitAmbient();
      });
    }
    return !CALLBACKS.isEmpty();
  }

  /** Between instrumentation tests. */
  public static void reset() {
    details = null;
    CALLBACKS.clear();
  }

  public Controller createController(Context context, AmbientOptions options) {
    return new Controller(options);
  }

  public interface AmbientComponentListener {
    default void onEnterAmbient(ConfigurationDetails details, boolean transitionComplete) {}
    default void onExitAmbient() {}
    default void onUpdateAmbient() {}
  }

  /** Transitions are immediate. Only the listener type is needed by makeActivityOptions. */
  public interface AmbientTransitionListener {}

  public interface ConfigurationDetails {
    boolean isBurnInProtectionEnabled();
    boolean isLowBitDepthEnabled();
  }

  private record Details(boolean isBurnInProtectionEnabled, boolean isLowBitDepthEnabled)
      implements ConfigurationDetails {}

  public static final class Controller {
    private final AmbientComponentState.Registry registry;
    private final WearableActivityController delegate;

    private Controller(AmbientOptions options) {
      registry = options.registry;
      AmbientComponentListener listener = options.listener;
      delegate = new WearableActivityController("wear-sdk", options.activity, new WearableActivityController.AmbientCallback() {
        @Override public void onEnterAmbient(Bundle extras) {
          if (listener != null) listener.onEnterAmbient(new Details(
              extras.getBoolean(WearableActivityController.EXTRA_BURN_IN_PROTECTION),
              extras.getBoolean(WearableActivityController.EXTRA_LOWBIT_AMBIENT)), true);
        }

        @Override public void onExitAmbient() {
          if (listener != null) listener.onExitAmbient();
        }

        @Override public void onUpdateAmbient() {
          if (listener != null) listener.onUpdateAmbient();
        }
      });
      delegate.onCreate();
      delegate.setAmbientEnabled();
      if (registry != null) registry.controllers.add(delegate);
      if (registry == null || registry.resumed) delegate.onResume();
    }

    public boolean isComponentInAmbient() { return delegate.isAmbient(); }
    public boolean isSystemInAmbient() { return WearableActivityController.ambient(); }

    public void destroy() {
      if (registry != null) registry.controllers.remove(delegate);
      delegate.onDestroy();
    }
  }
}
