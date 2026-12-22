package com.google.wear.services.ambient;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import com.google.android.wearable.compat.WearableActivityController;
import com.google.wear.services.ambient.AmbientComponentState.ActivityStateRegistry;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

/** Activity callbacks for wear-sdk. The shared library owns ambient state, lifecycle filtering and minute ticks. */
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

  private static final List<Controller> WATCH_FACES = new CopyOnWriteArrayList<>();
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

  /** Tells watch faces and callbacks; activities are told by {@link WearableActivityController#setAmbient}. */
  public static boolean dispatchAmbient(boolean on, boolean burnIn, boolean lowBit) {
    Bundle b = new Bundle();
    b.putBoolean(EXTRA_BURN_IN_PROTECTION, burnIn);
    b.putBoolean(EXTRA_LOWBIT_AMBIENT, lowBit);
    boolean changed = on != (details != null);
    details = on ? b : null;
    if (!changed) return false;
    for (Controller c : WATCH_FACES) {
      if (on) c.callback.onEnterAmbient(b);
      else c.callback.onExitAmbient();
    }
    for (Registration r : CALLBACKS) {
      r.executor.execute(() -> {
        if (on) r.callback.onEnterAmbient(new Bundle(b));
        else r.callback.onExitAmbient();
      });
    }
    return !WATCH_FACES.isEmpty() || !CALLBACKS.isEmpty();
  }

  /** Between instrumentation tests. */
  public static void reset() {
    details = null;
    WATCH_FACES.clear();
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
    private final ActivityStateRegistry registry;
    private final WearableActivityController.AmbientCallback callback;
    private final WearableActivityController delegate;  // null for a watch face

    private Controller(AmbientOptions options) {
      registry = options.registry;
      AmbientComponentListener listener = options.listener;
      callback = new WearableActivityController.AmbientCallback() {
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
      };
      if (options.activity == null) {
        delegate = null;
        WATCH_FACES.add(this);
        Bundle now = details;
        if (now != null) callback.onEnterAmbient(now);
        return;
      }
      delegate = new WearableActivityController("wear-sdk", options.activity, callback);
      delegate.onCreate();
      delegate.setAmbientEnabled();
      if (registry != null) registry.controllers.add(delegate);
      if (registry == null || registry.resumed) delegate.onResume();
    }

    public boolean isComponentInAmbient() { return delegate == null ? details != null : delegate.isAmbient(); }
    public boolean isSystemInAmbient() { return WearableActivityController.ambient(); }

    public void destroy() {
      if (delegate == null) {
        WATCH_FACES.remove(this);
        return;
      }
      if (registry != null) registry.controllers.remove(delegate);
      delegate.onDestroy();
    }
  }
}
