package dev.apksim.xr;

import android.graphics.SurfaceTexture;
import android.view.Surface;
import java.lang.reflect.Method;
import java.util.Arrays;

/**
 * Jetpack XR's native methods. Its libraries talk to the headset's OpenXR runtime and its 3D compositor, which are not
 * here, so they are not loaded: the translator gives the native methods of its packages a body that comes here
 * ({@link dev.apksim.dex.ClassTranslator}). Perception ({@link Perception}) is answered; the 3D renderer, Impress, is
 * given numbers for what it makes and told that what it loads is loaded, and draws nothing.
 */
public final class XrNatives {
  private static final String[] LIBRARIES = {
    "androidx.xr.runtime.openxr", "androidx.xr.runtime.openxr.test", "androidx.xr.arcore.openxr", "impress_api_jni",
    "imp_view_split_engine_jni"};

  private static long next = 1;

  /** How long after the first of them what a WeakReference is made for is held. */
  private static final long HOLD_MS = 5000;
  private static java.util.List<Object> held = new java.util.ArrayList<>();

  private XrNatives() {}

  /**
   * What the app makes a WeakReference for ({@link dev.apksim.TestActivities#weakly}): kept for its first seconds. The library's StubProcessLifecycleOwner is an object that nothing holds after R8, but the
   * WeakReference in its LifecycleRegistry, and a message posted at once moves that registry on. A device collects no
   * garbage between the two; the JVM does, and every such app ended with "already garbage collected" as it opened.
   */
  public static synchronized Object hold(Object o) {
    if (held == null) return o;
    if (held.isEmpty()) {
      java.util.List<Object> these = held;
      new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> release(these), HOLD_MS);
    }
    held.add(o);
    return o;
  }

  private static synchronized void release(java.util.List<Object> these) {
    if (held == these) held = null;
  }

  /** Between tests, whose clock may not have got as far. */
  static synchronized void clear() {
    held = new java.util.ArrayList<>();
  }

  /** Whether that library is one whose natives are answered here: on a headset. */
  public static boolean library(String name) {
    return dev.apksim.Host.headset() && Arrays.asList(LIBRARIES).contains(name);
  }

  /** What {@code owner}'s native method {@code name} answers, null for 0, false, null and nothing. */
  public static Object call(Class<?> owner, String name, Object[] args) {
    // As unbound as it would be without this body: a phone has no such runtime either.
    if (!dev.apksim.Host.headset()) throw new UnsatisfiedLinkError(owner.getName() + "." + name + " needs a headset (--device xr)");
    return owner.getName().contains(".openxr.") ? Perception.call(name, owner, args) : impress(owner, name, args);
  }

  public static long callLong(Class<?> owner, String name, Object[] args) {
    Object v = call(owner, name, args);
    return v == null ? number(name) : (long) v;
  }

  public static int callInt(Class<?> owner, String name, Object[] args) {
    Object v = call(owner, name, args);
    return v == null ? (int) number(name) : (int) v;
  }

  public static boolean callBoolean(Class<?> owner, String name, Object[] args) {
    return call(owner, name, args) instanceof Boolean b && b;
  }

  public static float callFloat(Class<?> owner, String name, Object[] args) {
    return call(owner, name, args) instanceof Float f ? f : 0;
  }

  /** A new number for what is made; 0 for counts and the like. */
  private static synchronized long number(String name) {
    return name.matches("n(Create|Instance|Setup|GetNext|Get.*Handle|Borrow|GetReflection|Register).*") ? next++ : 0;
  }

  private static Object impress(Class<?> owner, String name, Object[] args) {
    switch (name) {
      case "nRenderNextFrame":
        return -1L;  // no frame to try again
      case "nGetGltfModelAnimationName", "nGetImpressNodeName":
        return "";
      case "nGetSurfaceFromStereoSurfaceEntity":
        return new Surface(new SurfaceTexture(false));
      case "nAnimateGltfModel":
        return null;  // plays for ever: nobody sees it end
      default:
        break;
    }
    // Loading: the loader hears that the asset, which it knows by its number, is there.
    if (name.startsWith("nLoad") || name.startsWith("nCreate") && name.endsWith("Material")) {
      for (Object a : args) {
        if (a == null || !a.getClass().getName().startsWith("androidx.xr.")) continue;
        long id = number("nCreate");
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> loaded(a, id));
      }
    }
    return null;
  }

  private static void loaded(Object loader, long id) {
    try {
      for (Method m : loader.getClass().getMethods()) {
        if (!m.getName().equals("onSuccess") || m.getParameterCount() != 1) continue;
        m.setAccessible(true);
        m.invoke(loader, id);
        return;
      }
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }
}
