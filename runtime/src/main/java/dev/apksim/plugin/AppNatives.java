package dev.apksim.plugin;

/**
 * Answers the native methods of a library that the app brings and whose own {@code .so} files need another device than this,
 * for the packages that {@code nativePackages} names in the plugin's descriptor. Called from any thread.
 * A plugin sets it in {@code onInstall}, which comes after the Application's {@code attachBaseContext}: what the app loads or
 * calls before that is not answered.
 */
public interface AppNatives {
  /** Whether {@code System.loadLibrary(name)} is for a library answered here, and so loads nothing. */
  boolean library(String name);

  /**
   * What {@code owner}'s native method answers.
   *
   * @param type the method's primitive type, such as {@code long.class}, else {@code Object.class}
   * @return of that type, or null for 0, false, null and nothing
   */
  Object call(Class<?> owner, String name, Class<?> type, Object[] args);
}
