package dev.apksim;

import dev.apksim.plugin.AppNatives;
import java.util.ArrayList;
import java.util.List;

/** What the translator has the native methods of a plugin's {@code nativePackages} call ({@link dev.apksim.dex.PluginPackages}). */
public final class PluginNatives {
  static volatile AppNatives natives;

  /** How long after the first of them what a WeakReference is made for is held. */
  private static final long HOLD_MS = 5000;
  private static List<Object> held = new ArrayList<>();

  private PluginNatives() {}

  static void reset() {
    natives = null;
    synchronized (PluginNatives.class) {
      held = new ArrayList<>();
    }
  }

  private static Object answer(Class<?> owner, String name, Class<?> type, Object[] args) {
    AppNatives n = natives;
    if (n == null) throw new UnsatisfiedLinkError(owner.getName() + "." + name + ": no plugin answers it");
    return n.call(owner, name, type, args);
  }

  public static Object call(Class<?> owner, String name, Object[] args) {
    return answer(owner, name, Object.class, args);
  }

  public static long callLong(Class<?> owner, String name, Object[] args) {
    return answer(owner, name, long.class, args) instanceof Long v ? v : 0;
  }

  public static int callInt(Class<?> owner, String name, Object[] args) {
    return answer(owner, name, int.class, args) instanceof Integer v ? v : 0;
  }

  public static boolean callBoolean(Class<?> owner, String name, Object[] args) {
    return answer(owner, name, boolean.class, args) instanceof Boolean v && v;
  }

  public static float callFloat(Class<?> owner, String name, Object[] args) {
    return answer(owner, name, float.class, args) instanceof Float v ? v : 0;
  }

  public static double callDouble(Class<?> owner, String name, Object[] args) {
    return answer(owner, name, double.class, args) instanceof Double v ? v : 0;
  }

  public static byte callByte(Class<?> owner, String name, Object[] args) {
    return answer(owner, name, byte.class, args) instanceof Byte v ? v : 0;
  }

  public static short callShort(Class<?> owner, String name, Object[] args) {
    return answer(owner, name, short.class, args) instanceof Short v ? v : 0;
  }

  public static char callChar(Class<?> owner, String name, Object[] args) {
    return answer(owner, name, char.class, args) instanceof Character v ? v : 0;
  }

  /**
   * What the app makes a WeakReference for, kept for its first seconds. Jetpack XR's StubProcessLifecycleOwner is an object
   * that nothing holds after R8 but the WeakReference in its LifecycleRegistry, and a message posted at once moves that
   * registry on. A device collects no garbage between the two; the JVM does, and every such app ended with "already garbage
   * collected" as it opened.
   */
  public static synchronized Object weakly(Object o) {
    if (held == null) return o;
    if (held.isEmpty()) {
      List<Object> these = held;
      new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> release(these), HOLD_MS);
    }
    held.add(o);
    return o;
  }

  private static synchronized void release(List<Object> these) {
    if (held == these) held = null;
  }
}
