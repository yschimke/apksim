package dev.apksim.plugin;

/** Handles a text control command registered by a plugin (e.g. {@code cred}, {@code fcm}, {@code billing}). */
@FunctionalInterface
public interface CommandHandler {
  /**
   * Executes the command and returns a single-line response, one that starts with {@code error: } or {@code usage: } if
   * it failed. On the Android main thread, unless {@link #background} says otherwise.
   */
  String handle(String[] args) throws Exception;

  /**
   * Whether the command changes what the app or its screen shows, as one that starts an activity does. It then runs after
   * the input sent before it, and a recording repeats it. A query answers at once.
   */
  default boolean changesApp(String[] args) {
    return false;
  }

  /**
   * Whether {@link #handle} runs on a thread of its own, for a command that waits or works longer than a frame: the app
   * goes on meanwhile, and commands sent after it can be answered before it. What it does with views goes through
   * {@link PluginContext#postOnMain}. Such a command is not one that {@link #changesApp}, and
   * is refused to code that waits for the answer on the main thread.
   */
  default boolean background(String[] args) {
    return false;
  }
}
