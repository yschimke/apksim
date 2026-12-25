package dev.apksim.plugin;

/**
 * Opt-in plugin SPI for external SDKs and services.
 *
 * <p>Implementations live in external plugin jars (outside {@code work/lib/}) with a
 * {@code META-INF/apksim-plugin.properties} descriptor and are loaded only when explicitly
 * activated via {@code --plugin <id|/path/to/plugin.jar>}.
 *
 * <p>A jar whose descriptor says {@code api=1} is a service plugin ({@code dev.apksim.ServicePlugins}, docs/internals/plugins.md):
 * one instance per Application, a fresh one for each test, of which only {@link #onInstall} and {@link #close} are
 * called. Any other has one instance for the whole run and hears of the rest.
 */
public interface ApksimPlugin extends AutoCloseable {
  /** Unique plugin identifier (matches {@code id} in {@code META-INF/apksim-plugin.properties}). */
  default String id() {
    return getClass().getName();
  }

  /** Ordering relative to other plugins; lower values install and run first. */
  default int order() {
    return 0;
  }

  /** Called before manifest {@code ContentProvider}s and {@code Application.onCreate()}, after {@code attachBaseContext}. */
  default void onInstall(PluginContext ctx) throws Exception {}

  /** Called after {@code Application.onCreate()} and before the first {@code Activity}. */
  default void onAppCreated(PluginContext ctx) throws Exception {}

  /**
   * Called before each call of a framework method that the descriptor's {@code calls} names, whoever makes it, on the
   * caller's thread: {@code args} are its arguments without the receiver. The call goes on as it was made, whatever this
   * does, so it returns quickly. What it calls itself is not told. From before the application's {@code attachBaseContext}, so also before {@link #onInstall}.
   */
  default void onCall(String className, String method, Object[] args) {}

  /** Called periodically from the main loop for timers (e.g. token or subscription expiry). */
  default void onCycle(long wallNowMs, long elapsedNowMs) {}

  /** Called between {@code --instrument} tests to reset per-test state. */
  default void onReset() {}

  /** Called on clean process teardown. */
  default void onShutdown() {}

  /** Of a service plugin: release resources on test teardown, failed install or normal exit. May run off the main thread. */
  @Override
  default void close() {}
}
