package dev.apksim;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringTokenizer;

/**
 * The app's own {@code System.getenv}, {@code Runtime.exec} and {@code ProcessBuilder.start}: the translator sends those
 * calls here (MethodTranslator). An app sees its app-scoped environment ({@link OsEnv}), whose PATH is a device's, and
 * so does a program it starts: with the host's, an app that looks for {@code su} in PATH's folders, or runs
 * {@code which su}, found the Mac's /usr/bin/su and took the device for a rooted one.
 *
 * <p>Only the app's calls: the process keeps the host's PATH, by which apksim finds its own helpers (cp, ip) and the
 * launcher starts the next standby. The JVM looks a program up in that one too, whatever environment the program is
 * given, so an app's {@code ls} or {@code mount} starts as before.
 */
public final class AppPrograms {
  private AppPrograms() {}

  /** What a shell finds its own commands with: with a device's PATH, {@code sh -c ls} would find no ls on the host. */
  private static final List<String> SHELLS = List.of("sh", "bash", "zsh", "dash");

  public static String getenv(String name) {
    return OsEnv.getenv(name);
  }

  public static Map<String, String> getenv() {
    Map<String, String> map = new LinkedHashMap<>();
    for (String entry : OsEnv.environ()) {
      int eq = entry.indexOf('=');
      if (eq > 0) map.put(entry.substring(0, eq), entry.substring(eq + 1));
    }
    return java.util.Collections.unmodifiableMap(map);
  }

  public static Process exec(Runtime runtime, String command) throws IOException {
    return exec(runtime, command, null, null);
  }

  public static Process exec(Runtime runtime, String command, String[] env) throws IOException {
    return exec(runtime, command, env, null);
  }

  public static Process exec(Runtime runtime, String command, String[] env, File dir) throws IOException {
    StringTokenizer words = new StringTokenizer(command);
    return runtime.exec(command, env != null || !words.hasMoreTokens() ? env : environment(words.nextToken()), dir);
  }

  public static Process exec(Runtime runtime, String[] command) throws IOException {
    return exec(runtime, command, null, null);
  }

  public static Process exec(Runtime runtime, String[] command, String[] env) throws IOException {
    return exec(runtime, command, env, null);
  }

  public static Process exec(Runtime runtime, String[] command, String[] env, File dir) throws IOException {
    return runtime.exec(command, env != null || command.length == 0 ? env : environment(command[0]), dir);
  }

  public static Process start(ProcessBuilder builder) throws IOException {
    List<String> command = builder.command();
    if (!command.isEmpty() && !shell(command.get(0))) {
      // A PATH the app put there itself stays.
      Map<String, String> env = builder.environment();
      String host = System.getenv("PATH");
      if (host != null && host.equals(env.get("PATH"))) env.put("PATH", OsEnv.PATH);
    }
    return builder.start();
  }

  /** The environment a program gets when the app names none: the host's, as before, with a device's PATH. Null: unchanged. */
  private static String[] environment(String program) {
    if (shell(program)) return null;
    Map<String, String> env = new LinkedHashMap<>(System.getenv());
    env.put("PATH", OsEnv.PATH);
    return env.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toArray(String[]::new);
  }

  private static boolean shell(String program) {
    return program != null && SHELLS.contains(program.substring(program.lastIndexOf('/') + 1));
  }
}
