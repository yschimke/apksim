package dev.apksim.dex;

/**
 * The packages whose native methods a plugin answers ({@code nativePackages} in its descriptor, which the launcher passes on):
 * a library of another device's that the app brings. Their native methods get a body that asks the plugin
 * ({@code dev.apksim.PluginNatives}), and they read a device's Build.FINGERPRINT rather than Robolectric's. Empty on any
 * other launch, whose translations are as if this were not here.
 */
public final class PluginPackages {
  private static final String[] LIST = list(System.getProperty("apksim.nativePackages", ""));
  static final boolean ON = LIST.length > 0;

  private PluginPackages() {}

  private static String[] list(String given) {
    java.util.TreeSet<String> out = new java.util.TreeSet<>();
    for (String p : given.split(",")) {
      if (!p.isBlank()) out.add(p.trim().replace('.', '/') + "/");
    }
    return out.toArray(new String[0]);
  }

  static boolean has(String className) {
    if (!ON) return false;
    for (String p : LIST) {
      if (className.startsWith(p)) return true;
    }
    return false;
  }

  /** The class cache's key part for such translations, which no other launch may use. */
  public static String cacheKey() {
    return !ON ? "" : "-natives" + Integer.toHexString(String.join(",", LIST).hashCode());
  }
}
