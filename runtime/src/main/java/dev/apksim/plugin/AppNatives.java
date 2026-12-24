package dev.apksim.plugin;

/**
 * Answers the native methods of a library that the app brings and whose own {@code .so} files need another device than this,
 * for the packages that {@code nativePackages} names in the plugin's descriptor. Called from any thread.
 */
public interface AppNatives {
  /** Whether {@code System.loadLibrary(name)} is for a library answered here, and so loads nothing. */
  boolean library(String name);

  /**
   * What {@code owner}'s native method answers.
   *
   * @param type {@code long.class}, {@code int.class}, {@code float.class} or {@code boolean.class}, else {@code Object.class}
   * @return of that type, or null for 0, false, null and nothing
   */
  Object call(Class<?> owner, String name, Class<?> type, Object[] args);
}
