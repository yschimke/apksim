package dev.apksim.plugin;

/**
 * Answers a plugin's control command: {@code plugin ID ARGS} ({@link PluginContext#addCommand(CommandHandler)}), or in this fork one with a
 * name of its own ({@link PluginContext#addCommand(String, CommandHandler)}).
 */
@FunctionalInterface
public interface CommandHandler {
  /**
   * ARGS is what follows the plugin's id. On the main thread, which the app's frames wait for: post work that takes long, and answer at once.
   * The answer is one line, or null for "ok". One that starts with "error: " or "usage: " says that the command failed, and so does an
   * exception, whose text goes to whoever asked and not to the log. (adb shell exits with 1 for those, and for "no ..." and "unknown ..." as with apksim's own.)
   * For a command with a name of its own ARGS begins with that name, and null says that it is not the plugin's after all.
   */
  String run(String[] args) throws Exception;

  /** What apksim calls for a command with a name of its own. Plugins built before {@link #run} have only this one. */
  default String handle(String[] args) throws Exception {
    return run(args);
  }

  /**
   * Whether a command with a name of its own changes what the app or its screen shows, as one that starts an activity does. It then runs after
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
