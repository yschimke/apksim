package dev.apksim;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.robolectric.RuntimeEnvironment;

/**
 * A stack as the app would have it on a device: from the framework method it called down to where the platform calls the
 * app, without the shadows, the instrumented copies and what runs the app under it.
 */
final class AppStack {
  /** The frames, the call first, and which of them is the app's nearest. */
  final List<String> stack;
  final int app;

  private AppStack(List<String> stack, int app) {
    this.stack = stack;
    this.app = app;
  }

  /** Of [trace], without the classes on top that [reports] names; null when no code of the app is in it. */
  static AppStack of(StackTraceElement[] trace, Predicate<String> reports) {
    List<String> stack = new ArrayList<>();
    int app = -1;
    for (StackTraceElement f : trace) {
      String c = f.getClassName();
      // An instrumented framework method runs as a copy ($$robo$$...) under a frame of its own name.
      if (f.getMethodName().contains("$$robo$$") || stack.isEmpty() && reports.test(c) || shadow(c)) continue;
      if (!platform(c)) {
        if (ours(c)) break;
        if (app < 0) app = stack.size();
      }
      stack.add(f.toString());
    }
    return app < 0 ? null : new AppStack(stack, app);
  }

  /** What tells one place in the app from another: its frames from the nearest on. */
  String place() {
    return String.join("\n", stack.subList(app, stack.size()));
  }

  List<String> first(int max) {
    return stack.size() > max ? List.copyOf(stack.subList(0, max)) : stack;
  }

  private static final Pattern SHADOW = Pattern.compile("[.$]Shadow[A-Z]");

  private static boolean shadow(String c) {
    return c.startsWith("org.robolectric.shadows.") || c.startsWith("org.robolectric.util.reflector.") || c.startsWith("dev.apksim.") && SHADOW.matcher(c).find();
  }

  private static boolean platform(String c) {
    for (String p : new String[] {"android.", "com.android.", "java.", "javax.", "jdk.", "sun.", "libcore.", "dalvik.", "kotlin.", "kotlinx.coroutines."}) {
      if (c.startsWith(p)) return true;
    }
    return false;
  }

  /** Robolectric's or apksim's: by the class, not the package alone, as an app may be called dev.apksim.something. */
  private static boolean ours(String c) {
    if (c.startsWith("org.robolectric.")) return true;
    if (!c.startsWith("dev.apksim.")) return false;
    try {
      return !AppCallbacks.fromApk(Class.forName(c, false, RuntimeEnvironment.getApplication().getClassLoader()));
    } catch (ClassNotFoundException | LinkageError e) {
      return true;  // a class made at run time
    }
  }
}
