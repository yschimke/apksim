package dev.apksim;

import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.location.Location;
import android.net.Uri;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.StrictMode;
import android.os.UserHandle;
import dev.apksim.plugin.ActivityResultHandler;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.BoundServiceHandler;
import dev.apksim.plugin.CommandHandler;
import dev.apksim.plugin.PluginContext;
import dev.apksim.plugin.TileRenderer;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowServiceManager;
import org.robolectric.util.ReflectionHelpers;

/**
 * Opt-in plugin loader and runtime hook dispatcher.
 *
 * <p>Every hook site in core guards on {@link #ACTIVE}, which is a {@code static final boolean}
 * that is {@code false} unless {@code --plugin} was explicitly passed (and {@code --plugin}
 * launches always opt out of the standby pool). When {@link #ACTIVE} is {@code false}, no plugin
 * jars are opened, no plugin classes are loaded, and JIT folds away every hook check.
 */
public final class Plugins {
  /** True only when one or more plugins were explicitly activated via {@code --plugin}. */
  public static final boolean ACTIVE = hasPluginsProperty();

  /** Whom the app's services see calling in {@link PluginContext#callAs}: a uid for each package, down from the last an app can have. */
  private static final Map<String, Integer> CALLER_UIDS = new ConcurrentHashMap<>();
  private static final int LAST_UID = 19_999;
  private static final String DESCRIPTOR_PATH = "META-INF/apksim-plugin.properties";

  private static boolean hasPluginsProperty() {
    String prop = System.getProperty("apksim.plugins");
    return prop != null && !prop.trim().isEmpty();
  }

  private record LoadedPlugin(
      String id,
      Path jar,
      URLClassLoader loader,
      ApksimPlugin instance,
      List<String> appPackagePrefixes,
      List<String> calls) {}

  private static volatile boolean loaded;
  private static final List<LoadedPlugin> LOADED = new ArrayList<>();
  private static final Map<String, Supplier<IBinder>> SYSTEM_SERVICES = new ConcurrentHashMap<>();
  private static final Map<String, CommandHandler> COMMANDS = new ConcurrentHashMap<>();
  /** By the name of the class an app asks the Wear SDK for. */
  private static final Map<String, Function<Context, ?>> WEAR_MANAGERS = new ConcurrentHashMap<>();
  private static final List<Consumer<Location>> LOCATION_OBSERVERS = new CopyOnWriteArrayList<>();
  /** By class and method, the plugins that hear of its calls. Filled once, by {@link #ensureLoaded}. */
  private static final Map<String, CopyOnWriteArrayList<ApksimPlugin>> CALLS = new ConcurrentHashMap<>();
  private static volatile boolean hasAppPackagePrefixes;

  private Plugins() {}

  /** Loads all explicitly activated plugin jars in isolated child {@link URLClassLoader}s. */
  public static synchronized void ensureLoaded() {
    if (!ACTIVE || loaded) return;
    loaded = true;
    String raw = System.getProperty("apksim.plugins", "");
    String[] entries = raw.split(java.util.regex.Pattern.quote(File.pathSeparator));
    List<LoadedPlugin> list = new ArrayList<>();
    for (String entry : entries) {
      String trimmed = entry.trim();
      if (trimmed.isEmpty()) continue;
      Path jar = Path.of(trimmed);
      if (!Files.isRegularFile(jar)) {
        throw new IllegalStateException("Plugin jar not found: " + jar);
      }
      list.add(loadOne(jar));
    }
    list.sort(Comparator.comparingInt((LoadedPlugin p) -> p.instance.order()).thenComparing(LoadedPlugin::id));
    LOADED.addAll(list);
    for (LoadedPlugin p : LOADED) {
      for (String call : p.calls) CALLS.computeIfAbsent(call, k -> new CopyOnWriteArrayList<>()).addIfAbsent(p.instance);
    }
    for (LoadedPlugin p : LOADED) {
      if (!p.appPackagePrefixes.isEmpty()) {
        hasAppPackagePrefixes = true;
        break;
      }
    }
    if (!Boolean.getBoolean("apksim.quiet") && !LOADED.isEmpty()) {
      StringBuilder sb = new StringBuilder("[apksim] plugins:");
      for (LoadedPlugin p : LOADED) sb.append(' ').append(p.id);
      System.err.println(sb);
    }
  }

  private static LoadedPlugin loadOne(Path jar) {
    Properties props = new Properties();
    try (JarFile jf = new JarFile(jar.toFile())) {
      JarEntry je = jf.getJarEntry(DESCRIPTOR_PATH);
      if (je == null) {
        throw new IllegalStateException("Plugin jar missing " + DESCRIPTOR_PATH + ": " + jar);
      }
      try (InputStream in = jf.getInputStream(je)) {
        props.load(in);
      }
    } catch (IOException e) {
      throw new IllegalStateException("Failed to read plugin descriptor from " + jar, e);
    }
    String id = props.getProperty("id", "").trim();
    String clsName = props.getProperty("class", "").trim();
    if (id.isEmpty() || clsName.isEmpty()) {
      throw new IllegalStateException("Plugin descriptor must define 'id' and 'class': " + jar);
    }
    List<String> appPrefixes = parseAppPackages(props.getProperty("appPackages", ""));
    List<String> calls = java.util.Arrays.stream(props.getProperty("calls", "").split(",")).map(String::trim).filter(c -> !c.isEmpty()).toList();

    List<URL> urls = new ArrayList<>();
    try {
      urls.add(jar.toUri().toURL());
      Path libDir = jar.getParent() != null ? jar.getParent().resolve("lib") : null;
      if (libDir != null && Files.isDirectory(libDir)) {
        try (var stream = Files.list(libDir)) {
          List<Path> jars = stream.filter(p -> p.getFileName().toString().endsWith(".jar"))
              .sorted().toList();
          for (Path dep : jars) urls.add(dep.toUri().toURL());
        }
      }
    } catch (IOException e) {
      throw new IllegalStateException("Failed to build classpath for plugin " + id, e);
    }

    URLClassLoader cl = new URLClassLoader("apksim-plugin-" + id, urls.toArray(URL[]::new),
        ClassLoader.getSystemClassLoader());
    try {
      Class<?> cls = Class.forName(clsName, true, cl);
      Object inst = cls.getDeclaredConstructor().newInstance();
      if (!(inst instanceof ApksimPlugin plugin)) {
        throw new IllegalStateException("Plugin class " + clsName + " does not implement ApksimPlugin");
      }
      return new LoadedPlugin(id, jar, cl, plugin, appPrefixes, calls);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Failed to instantiate plugin " + id + " (" + clsName + ")", e);
    }
  }

  private static List<String> parseAppPackages(String raw) {
    if (raw == null || raw.trim().isEmpty()) return List.of();
    List<String> out = new ArrayList<>();
    for (String item : raw.split(",")) {
      String t = item.trim().replace('.', '/');
      if (t.isEmpty()) continue;
      if (!t.endsWith("/")) t = t + "/";
      out.add(t);
    }
    return List.copyOf(out);
  }

  /**
   * Serves {@code .class} bytes for prefixes declared in a plugin's {@code appPackages} descriptor
   * property so {@link AppClasses} exposes them to translated APK code.
   */
  static byte[] appClassBytes(String internalName) {
    if (!ACTIVE || !hasAppPackagePrefixes || internalName == null) return null;
    for (LoadedPlugin p : LOADED) {
      for (String prefix : p.appPackagePrefixes) {
        if (internalName.startsWith(prefix)) {
          // Use findResource (not getResourceAsStream) so lookup never delegates back to the
          // parent classloader's AppClasses URL and recurses into appClassBytes.
          URL url = p.loader.findResource(internalName + ".class");
          if (url == null) continue;
          try (InputStream in = url.openStream()) {
            return in.readAllBytes();
          } catch (IOException e) {
            return null;
          }
        }
      }
    }
    return null;
  }

  /**
   * {@code mh}, what a call site of the framework runs (InvokeDynamicSupport), telling first the plugins that named the
   * method; mh itself for any other.
   */
  public static MethodHandle watched(Class<?> owner, String name, MethodType type, boolean isStatic, MethodHandle mh) {
    if (!loaded) ensureLoaded();
    List<ApksimPlugin> heard = CALLS.get(owner.getName() + "." + name);
    if (heard == null) return mh;
    int from = isStatic ? 0 : 1;
    MethodHandle call = MethodHandles.insertArguments(Calls.CALLED, 0, heard, owner.getName(), name)
        .asCollector(Object[].class, type.parameterCount() - from);
    if (!isStatic) call = MethodHandles.dropArguments(call, 0, type.parameterType(0));
    return MethodHandles.foldArguments(mh.asType(type), call.asType(type.changeReturnType(void.class)));
  }

  private static final class Calls {
    static final MethodHandle CALLED;

    static {
      try {
        CALLED = MethodHandles.lookup().findStatic(Plugins.class, "called",
            MethodType.methodType(void.class, List.class, String.class, String.class, Object[].class));
      } catch (ReflectiveOperationException e) {
        throw new AssertionError(e);
      }
    }
  }

  /** Set while a thread is in an onCall: what the plugin itself calls there is told to nobody, or it would not end. */
  private static final ThreadLocal<Boolean> TELLING = new ThreadLocal<>();

  @SuppressWarnings("unused")
  private static void called(List<ApksimPlugin> plugins, String className, String method, Object[] args) {
    if (TELLING.get() != null) return;
    TELLING.set(true);
    try {
      for (ApksimPlugin p : plugins) {
        try {
          p.onCall(className, method, args.clone());
        } catch (Throwable e) { // a Kotlin plugin's IOException too: none of it is the caller's
          System.err.println("[apksim] plugin " + p.id() + " onCall failed: " + className + "." + method + ": " + e);
        }
      }
    } finally {
      TELLING.remove();
    }
  }

  /** Called before manifest {@code ContentProvider}s and {@code Application.onCreate()}. */
  static void onInstall(Application app) {
    if (!ACTIVE) return;
    ensureLoaded();
    for (LoadedPlugin p : LOADED) {
      try {
        p.instance.onInstall(contextFor(p, app));
      } catch (Exception e) {
        throw new IllegalStateException("Plugin " + p.id + " onInstall failed", e);
      }
    }
  }

  /** Called between {@code --instrument} tests. */
  static void onReset() {
    if (!ACTIVE) return;
    for (LoadedPlugin p : LOADED) {
      try {
        p.instance.onReset();
      } catch (RuntimeException e) {
        System.err.println("[apksim] plugin " + p.id + " onReset failed: " + e);
      }
    }
    SYSTEM_SERVICES.clear();
    COMMANDS.clear();
    LOCATION_OBSERVERS.clear();
    WEAR_MANAGERS.clear();
    TileRenderers.clear();
  }

  /** Lazy system Binder lookup from {@link LazyBinderServices#onMiss(String)}. */
  static IBinder systemService(String name) {
    if (!ACTIVE || name == null) return null;
    Supplier<IBinder> s = SYSTEM_SERVICES.get(name);
    return s == null ? null : s.get();
  }

  /** The manager of the Wear SDK's that a plugin has for {@code className}, or null ({@link com.google.wear.Sdk#getWearManager}). */
  public static Object wearManager(Context context, String className) {
    if (!ACTIVE) return null;
    Function<Context, ?> manager = WEAR_MANAGERS.get(className);
    return manager == null ? null : manager.apply(context);
  }

  /** {@link PluginContext#command}: as from the control channel, but for the thread and the policy. */
  private static String command(String[] args) throws Exception {
    if (args.length == 0) throw new IllegalArgumentException("no command");
    if (!Looper.getMainLooper().isCurrentThread()) throw new IllegalStateException("command: only on the main thread");
    // It may run inside a call of the app's, whose StrictMode policy is not for what apksim reads and writes (as in run).
    StrictMode.ThreadPolicy policy = StrictMode.getThreadPolicy();
    StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.LAX);
    try {
      boolean test = TestActivities.testRun();  // which has no Host
      String answer = test ? runPart(args) : Host.runForPlugin(args);
      if (test && answer == null) answer = runCommand(args);
      if (answer == null) throw new IllegalStateException("error: " + args[0] + (test ? " is not available in a test run" : ": the app is still starting"));
      if (Answers.isFailed(answer)) throw new IllegalStateException(answer);
      return answer;
    } catch (IllegalStateException | Crashes.AppCrash e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException("error: " + args[0] + ": " + Answers.oneLine(e), e);
    } finally {
      StrictMode.setThreadPolicy(policy);
    }
  }

  /** Dispatches a control command if a plugin registered {@code args[0]}; returns null otherwise. */
  static String runCommand(String[] args) throws Exception {
    if (!ACTIVE || args == null || args.length == 0) return null;
    if ("plugins".equals(args[0])) {
      List<String> ids = new ArrayList<>();
      for (LoadedPlugin p : LOADED) ids.add(p.id);
      List<String> cmds = new ArrayList<>(COMMANDS.keySet());
      Collections.sort(cmds);
      return "plugins=" + String.join(",", ids) + " commands=" + String.join(",", cmds);
    }
    return run(COMMANDS.get(args[0]), args);
  }

  /** The same for a command registered by two words, before apksim's own of the first word sees it. */
  static String runPart(String[] args) throws Exception {
    return run(part(args), args);
  }

  /** A plugin answers this one in place of apksim's own, so what that one does says nothing about it. */
  static boolean takes(String[] args) {
    return part(args) != null;
  }

  private static CommandHandler part(String[] args) {
    return ACTIVE && args.length > 1 ? COMMANDS.get(args[0] + " " + args[1]) : null;
  }

  private static CommandHandler handler(String[] args) {
    CommandHandler part = part(args);
    return part != null ? part : COMMANDS.get(args[0]);
  }

  /**
   * The answer for a command that wants a thread of its own ({@link CommandHandler#background}): whoever has a
   * {@link Control.Pending} for it gives it one ({@link #answerLater}); for a caller that waits on the main thread
   * (Host.runOnMain) it is the answer.
   */
  static final String LATER = "error: this command waits, so it is not for the app's main thread";

  private static String run(CommandHandler handler, String[] args) throws Exception {
    if (handler == null) return null;
    try {
      if (handler.background(args)) return Answers.failed(LATER);
    } catch (RuntimeException e) {
      System.err.println("[apksim] plugin command " + args[0] + ": background: " + e);
    }
    // What a plugin reads or writes to answer is not the app's own doing: its StrictMode policy must not judge it
    // (penaltyDeath ended an app at the first command that opened preferences).
    StrictMode.ThreadPolicy policy = StrictMode.getThreadPolicy();
    StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.LAX);
    String r;
    try {
      r = handler.handle(args);
    } finally {
      StrictMode.setThreadPolicy(policy);
    }
    return r != null && fails(r) ? Answers.failed(r) : r;
  }

  /** A plugin does not know Answers. */
  private static boolean fails(String r) {
    return r.startsWith("error: ") || r.startsWith("usage: ");
  }

  /** Runs a command that {@link #runPart} or {@link #runCommand} answered {@link #LATER}, on a thread of its own. */
  static void answerLater(Control.Pending p) {
    CommandHandler handler = handler(p.args);
    Thread t = new Thread(() -> {
      try {
        String r = handler.handle(p.args);
        if (r == null) p.finish("ok");
        else if (fails(r)) p.fail(r);
        else p.finish(r);
      } catch (Throwable e) {
        p.fail("error: " + p.args[0] + ": " + Answers.oneLine(e));
      }
    }, "apksim-plugin-" + p.args[0]);
    t.setDaemon(true);
    t.start();
  }

  /** Whether the command is a plugin's and changes what the app shows ({@link CommandHandler#changesApp}). */
  static boolean changesApp(String[] args) {
    if (!ACTIVE || args.length == 0) return false;
    CommandHandler handler = handler(args);
    try {
      return handler != null && handler.changesApp(args);
    } catch (RuntimeException e) {
      System.err.println("[apksim] plugin command " + args[0] + ": changesApp: " + e);
      return false;
    }
  }

  /** Notifies registered location observers when {@link LocationSim} emits a fix, or null for no location. */
  static void onLocation(Location location) {
    if (!ACTIVE || LOCATION_OBSERVERS.isEmpty()) return;
    for (Consumer<Location> observer : LOCATION_OBSERVERS) {
      try {
        observer.accept(location == null ? null : new Location(location));
      } catch (RuntimeException e) {
        System.err.println("[apksim] plugin location observer failed: " + e);
      }
    }
  }

  private static synchronized int callerUid(String packageName) {
    return CALLER_UIDS.computeIfAbsent(packageName, p -> LAST_UID - CALLER_UIDS.size());
  }

  private static Map<String, String> optionsFor(String id) {
    String prefix = "apksim.pluginOpt." + id + ".";
    Map<String, String> out = new LinkedHashMap<>();
    for (String key : System.getProperties().stringPropertyNames()) {
      if (key.startsWith(prefix)) {
        out.put(key.substring(prefix.length()), System.getProperty(key));
      }
    }
    return Collections.unmodifiableMap(out);
  }

  private static PluginContext contextFor(LoadedPlugin p, Application app) {
    Map<String, String> opts = optionsFor(p.id);
    // Held as an Object: the verifier would otherwise load PluginContext with this class, in launches without plugins too.
    Object context = new PluginContext() {
      @Override
      public void addSystemService(String name, Supplier<IBinder> supplier) {
        if (name == null || supplier == null) throw new IllegalArgumentException("name and supplier required");
        SYSTEM_SERVICES.put(name, supplier);
        // Robolectric has empty ones of its own, which would be found first.
        ReflectionHelpers.<Map<String, ?>>getStaticField(ShadowServiceManager.class, "binderServices").remove(name);
      }

      @Override
      public void addSystemService(String name, IBinder service) {
        if (service == null) throw new IllegalArgumentException("service required");
        addSystemService(name, () -> service);
      }

      @Override
      public void addBoundService(Predicate<Intent> matcher, BoundServiceHandler handler) {
        ExternalBinders.register(null, matcher, handler == null ? null : handler::onBind);
      }

      @Override
      public void addBoundService(ComponentName component, Predicate<Intent> matcher, BoundServiceHandler handler) {
        Function<Intent, IBinder> binder = handler == null ? null : handler::onBind;
        if (component == null) ExternalBinders.register(null, matcher, binder);
        else ExternalBinders.registerLasting(component, matcher, binder);
      }

      @Override
      public void addActivityResultHandler(ActivityResultHandler handler) {
        if (handler == null) return;
        ExternalBinders.registerActivities((from, intent, answer) -> {
          try {
            return handler.handle(from, intent, answer::result);
          } catch (RuntimeException e) {
            System.err.println("[apksim] plugin activity result handler failed: " + e);
            return false;
          }
        });
      }

      @Override
      public void addPackage(PackageInfo info, List<ResolveInfo> activities, List<ResolveInfo> services) {
        ExternalBinders.registerPackage(app, info, activities, services);
      }

      @Override
      public void addCommand(String name, CommandHandler handler) {
        if (name == null || handler == null) throw new IllegalArgumentException("name and handler required");
        COMMANDS.put(name, handler);
        WriteLease.plugins = Plugins::takes;
      }

      @Override
      public String command(String... args) throws Exception {
        return Plugins.command(args);
      }

      @Override
      public void addWearManager(String className, Function<Context, ?> manager) {
        if (className == null || manager == null) throw new IllegalArgumentException("className and manager required");
        WEAR_MANAGERS.put(className, manager);
      }

      @Override
      public void addTileRenderer(TileRenderer renderer) {
        TileRenderers.add(renderer);
      }

      @Override
      public Context loadApk(Path apk) throws IOException {
        return SystemApks.load(app, apk);
      }

      @Override
      public void addLocationObserver(Consumer<Location> observer) {
        if (observer == null) return;
        LOCATION_OBSERVERS.add(observer);
        // In a running instance Host sends the fixes.
        if (TestActivities.testRun() && System.getProperty("apksim.location") != null) LocationSim.testRun(app);
      }

      @Override
      public void callAs(String packageName, Runnable action) {
        int uid = callerUid(packageName);
        shadowOf(app.getPackageManager()).setPackagesForUid(uid, packageName);
        ShadowBinder.CallingIdentity before = ShadowBinder.setCallingIdentityForCurrentThread(
            ShadowBinder.CallingIdentity.newBuilder().setUid(uid).setPid(Process.myPid())
                .setUserHandle(UserHandle.getUserHandleForUid(uid)).build());
        try {
          action.run();
        } finally {
          ShadowBinder.setCallingIdentityForCurrentThread(before);
        }
      }

      @Override
      public Uri share(Path file) {
        return PickedFiles.add(file);
      }

      @Override
      public URLConnection openConnection(URL url) throws IOException {
        return dev.apksim.net.Net.openConnection(url);
      }

      @Override
      public boolean testRun() {
        return TestActivities.testRun();
      }

      @Override
      public Application application() {
        return app;
      }

      @Override
      public Map<String, String> options() {
        return opts;
      }

      @Override
      public long currentTimeMillis() {
        return SimClock.currentTimeMillis();
      }
    };
    return (PluginContext) context;
  }
}
