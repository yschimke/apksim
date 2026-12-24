package dev.apksim.plugin;

/** Handles a text control command registered by a plugin (e.g. {@code cred}, {@code fcm}, {@code billing}). */
@FunctionalInterface
public interface CommandHandler {
  /** Executes the command on the Android main thread and returns a single-line response. */
  String handle(String[] args) throws Exception;

  /**
   * Whether the command changes what the app or its screen shows, as one that starts an activity does. It then runs after
   * the input sent before it, and a recording repeats it. A query answers at once.
   */
  default boolean changesApp(String[] args) {
    return false;
  }
}
