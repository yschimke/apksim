package android.os;

import dev.apksim.art.ServicePlugins;

/** Per-adapter class loader, so each plugin run posts to its own guest's main loop. */
public final class Looper {
  private static final Looper MAIN = new Looper();
  static ServicePlugins host;
  private Looper() {}
  public static Looper getMainLooper() { return MAIN; }
  public static void attach(ServicePlugins run) { host = run; }
}
