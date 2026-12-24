package dev.apksim;

import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.location.Location;
import android.os.IBinder;
import dev.apksim.plugin.ActivityResultHandler;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.AddedDisplay;
import dev.apksim.plugin.AppDisplay;
import dev.apksim.plugin.AppNatives;
import dev.apksim.plugin.BoundServiceHandler;
import dev.apksim.plugin.CommandHandler;
import dev.apksim.plugin.DisplaySpec;
import dev.apksim.plugin.PluginContext;
import dev.apksim.plugin.WindowScene;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URL;
import java.net.URLClassLoader;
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
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowPackageManager;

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
      boolean frameworkShadows,
      List<String[]> shadows,
      List<String> appPackagePrefixes,
      List<String> calls) {}

  private static volatile boolean loaded;
  private static final List<LoadedPlugin> LOADED = new ArrayList<>();
  private static final Map<String, Supplier<IBinder>> SYSTEM_SERVICES = new ConcurrentHashMap<>();
  private static final List<Function<Intent, ComponentName>> START_SERVICE_HANDLERS = new CopyOnWriteArrayList<>();
  private static final List<Predicate<Intent>> BROADCAST_INTERCEPTORS = new CopyOnWriteArrayList<>();
  private static final List<ActivityResultHandler> ACTIVITY_RESULT_HANDLERS = new CopyOnWriteArrayList<>();
  private static final Map<String, CommandHandler> COMMANDS = new ConcurrentHashMap<>();
  /** Plugins' own screens ({@link PluginContext#showScreen}), which the app's class loader does not have. */
  private static final Map<String, Class<? extends Activity>> SCREENS = new ConcurrentHashMap<>();
  private static final List<Consumer<Location>> LOCATION_OBSERVERS = new CopyOnWriteArrayList<>();
  private static final List<ResolveInfo> EXTRA_ACTIVITIES = new CopyOnWriteArrayList<>();
  private static final List<ResolveInfo> EXTRA_SERVICES = new CopyOnWriteArrayList<>();
  private static final Map<String, PackageInfo> INSTALLED_PACKAGES = new ConcurrentHashMap<>();
  private static volatile WindowScene scene;
  /** By class and method, the plugins that hear of its calls. Filled once, by {@link #ensureLoaded}. */
  private static final Map<String, CopyOnWriteArrayList<ApksimPlugin>> CALLS = new ConcurrentHashMap<>();
  private static volatile boolean hasAppPackagePrefixes;
  private static volatile Application currentApp;
  private static volatile boolean shutdownCalled;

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
    boolean fwShadows = Boolean.parseBoolean(props.getProperty("frameworkShadows", "false").trim());
    List<String[]> shadows = parseShadows(props.getProperty("shadows", ""));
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
      return new LoadedPlugin(id, jar, cl, plugin, fwShadows, shadows, appPrefixes, calls);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Failed to instantiate plugin " + id + " (" + clsName + ")", e);
    }
  }

  private static List<String[]> parseShadows(String raw) {
    if (raw == null || raw.trim().isEmpty()) return List.of();
    List<String[]> out = new ArrayList<>();
    for (String item : raw.split(",")) {
      String t = item.trim();
      int eq = t.indexOf('=');
      if (eq <= 0 || eq >= t.length() - 1) continue;
      String target = t.substring(0, eq).trim();
      String rhs = t.substring(eq + 1).trim();
      String callNative = "0";
      int colon = rhs.lastIndexOf(':');
      if (colon > 0) {
        callNative = rhs.substring(colon + 1).trim();
        rhs = rhs.substring(0, colon).trim();
      }
      out.add(new String[] {target, rhs, callNative});
    }
    return List.copyOf(out);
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

  /** Registers framework shadows declared by plugins with {@code frameworkShadows=true}. */
  static void addFrameworkShadows(org.robolectric.internal.bytecode.ShadowMap.Builder builder) {
    if (!ACTIVE) return;
    ensureLoaded();
    for (LoadedPlugin p : LOADED) {
      if (!p.frameworkShadows) continue;
      for (String[] s : p.shadows) {
        org.robolectric.internal.bytecode.LazyShadows.add(builder, s[0], s[1], "1".equals(s[2]));
      }
    }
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
    currentApp = app;
    for (LoadedPlugin p : LOADED) {
      try {
        p.instance.onInstall(contextFor(p, app));
      } catch (Exception e) {
        throw new IllegalStateException("Plugin " + p.id + " onInstall failed", e);
      }
    }
  }

  /** Called after {@code Application.onCreate()} and before the first {@code Activity}. */
  static void onAppCreated(Application app) {
    if (!ACTIVE) return;
    currentApp = app;
    for (LoadedPlugin p : LOADED) {
      try {
        p.instance.onAppCreated(contextFor(p, app));
      } catch (Exception e) {
        throw new IllegalStateException("Plugin " + p.id + " onAppCreated failed", e);
      }
    }
  }

  /** Called on each Host main-loop cycle. */
  static void onCycle(long wallNowMs, long elapsedNowMs) {
    if (!ACTIVE || LOADED.isEmpty()) return;
    for (LoadedPlugin p : LOADED) {
      try {
        p.instance.onCycle(wallNowMs, elapsedNowMs);
      } catch (RuntimeException e) {
        System.err.println("[apksim] plugin " + p.id + " onCycle failed: " + e);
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
    START_SERVICE_HANDLERS.clear();
    BROADCAST_INTERCEPTORS.clear();
    ACTIVITY_RESULT_HANDLERS.clear();
    COMMANDS.clear();
    SCREENS.clear();
    LOCATION_OBSERVERS.clear();
    EXTRA_ACTIVITIES.clear();
    EXTRA_SERVICES.clear();
    scene = null;
    PluginNatives.reset();
    currentApp = null;
  }

  /** Called on clean shutdown. */
  static void onShutdown() {
    if (!ACTIVE || shutdownCalled) return;
    shutdownCalled = true;
    for (int i = LOADED.size() - 1; i >= 0; i--) {
      LoadedPlugin p = LOADED.get(i);
      try {
        p.instance.onShutdown();
      } catch (RuntimeException e) {
        System.err.println("[apksim] plugin " + p.id + " onShutdown failed: " + e);
      }
    }
  }

  /** Lazy system Binder lookup from {@link LazyBinderServices#onMiss(String)}. */
  static IBinder systemService(String name) {
    if (!ACTIVE || name == null) return null;
    Supplier<IBinder> s = SYSTEM_SERVICES.get(name);
    return s == null ? null : s.get();
  }

  /** External {@code startService} hook from {@link BackgroundWork}. */
  static ComponentName startService(Intent intent) {
    if (!ACTIVE || intent == null || START_SERVICE_HANDLERS.isEmpty()) return null;
    for (Function<Intent, ComponentName> h : START_SERVICE_HANDLERS) {
      ComponentName cn = h.apply(intent);
      if (cn != null) return cn;
    }
    return null;
  }

  /** Broadcast interceptor hook; returns {@code true} if a plugin consumed the broadcast. */
  static boolean interceptBroadcast(Intent intent) {
    if (!ACTIVE || intent == null || BROADCAST_INTERCEPTORS.isEmpty()) return false;
    for (Predicate<Intent> interceptor : BROADCAST_INTERCEPTORS) {
      try {
        if (interceptor.test(intent)) return true;
      } catch (RuntimeException e) {
        System.err.println("[apksim] plugin broadcast interceptor failed: " + e);
      }
    }
    return false;
  }

  /** External {@code startActivityForResult} hook from {@link ActivityResults}. */
  static boolean handleActivityResult(
      Activity requester, Intent intent, ActivityResultHandler.ResultCallback callback) {
    if (!ACTIVE || intent == null || ACTIVITY_RESULT_HANDLERS.isEmpty()) return false;
    for (ActivityResultHandler h : ACTIVITY_RESULT_HANDLERS) {
      try {
        if (h.handle(requester, intent, callback)) return true;
      } catch (RuntimeException e) {
        System.err.println("[apksim] plugin activity result handler failed: " + e);
      }
    }
    return false;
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
    String r = handler.handle(args);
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
        p.fail("error: " + p.args[0] + ": " + AppData.oneLine(e));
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

  /** The class of an activity to start: a plugin's own screen, or null for the app's. */
  static Class<? extends Activity> screen(String className) {
    return ACTIVE ? SCREENS.get(className) : null;
  }

  /** Who places the app's windows ({@link PluginContext#setWindowScene}), or null: they lie on the screen. */
  static WindowScene scene() {
    return ACTIVE ? scene : null;
  }

  /** Whether a plugin answers that library's native methods, so nothing is loaded. */
  static boolean answersLibrary(String name) {
    if (!ACTIVE) return false;
    AppNatives natives = PluginNatives.natives;
    return natives != null && natives.library(name);
  }

  /** Notifies registered location observers when {@link LocationSim} emits a fix. */
  static void onLocation(Location location) {
    if (!ACTIVE || location == null || LOCATION_OBSERVERS.isEmpty()) return;
    for (Consumer<Location> observer : LOCATION_OBSERVERS) {
      try {
        observer.accept(new Location(location));
      } catch (RuntimeException e) {
        System.err.println("[apksim] plugin location observer failed: " + e);
      }
    }
  }

  /** Returns synthetic {@link ResolveInfo} services added via {@link PluginContext#addPackage}. */
  public static List<ResolveInfo> extraServices(Intent intent) {
    if (!ACTIVE || EXTRA_SERVICES.isEmpty() || intent == null) return List.of();
    List<ResolveInfo> out = null;
    String targetPkg = intent.getPackage();
    ComponentName cn = intent.getComponent();
    for (ResolveInfo ri : EXTRA_SERVICES) {
      if (ri.serviceInfo == null) continue;
      if (cn != null) {
        if (!cn.getPackageName().equals(ri.serviceInfo.packageName)
            || !cn.getClassName().equals(ri.serviceInfo.name)) continue;
      } else if (targetPkg != null && !targetPkg.equals(ri.serviceInfo.packageName)) {
        continue;
      }
      if (ri.filter != null && ri.filter.match(null, intent, false, "apksim") < 0) continue;
      if (out == null) out = new ArrayList<>(2);
      out.add(ri);
    }
    return out == null ? List.of() : out;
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

  private static Path stateDirFor(String id) {
    String state = System.getProperty("apksim.state");
    if (state == null || state.isEmpty()) state = System.getProperty("apksim.cacheRoot", ".");
    Path dir = Path.of(state, "plugin-state", id);
    try {
      Files.createDirectories(dir);
    } catch (IOException ignored) {
    }
    return dir;
  }

  private static PluginContext contextFor(LoadedPlugin p, Application app) {
    Map<String, String> opts = optionsFor(p.id);
    Path stateDir = stateDirFor(p.id);
    return new PluginContext() {
      @Override
      public void addSystemService(String name, Supplier<IBinder> supplier) {
        if (name == null || supplier == null) throw new IllegalArgumentException("name and supplier required");
        SYSTEM_SERVICES.put(name, supplier);
      }

      @Override
      public void addBoundService(Predicate<Intent> matcher, BoundServiceHandler handler) {
        ExternalBinders.register(null, matcher, handler == null ? null : handler::onBind);
      }

      @Override
      public void addBoundService(ComponentName component, Predicate<Intent> matcher, BoundServiceHandler handler) {
        ExternalBinders.register(component, matcher, handler == null ? null : handler::onBind);
      }

      @Override
      public void addStartServiceHandler(Function<Intent, ComponentName> handler) {
        if (handler != null) START_SERVICE_HANDLERS.add(handler);
      }

      @Override
      public void addBroadcastInterceptor(Predicate<Intent> interceptor) {
        if (interceptor != null) BROADCAST_INTERCEPTORS.add(interceptor);
      }

      @Override
      public void addContentProvider(String authority, ContentProvider provider) {
        if (authority == null || provider == null) throw new IllegalArgumentException("authority and provider required");
        ProviderInfo info = new ProviderInfo();
        info.authority = authority;
        info.name = provider.getClass().getName();
        info.packageName = app.getPackageName();
        info.exported = true;
        info.enabled = true;
        provider.attachInfo(app, info);
        ShadowContentResolver.registerProviderInternal(authority, provider);
      }

      @Override
      public void addActivityResultHandler(ActivityResultHandler handler) {
        if (handler != null) ACTIVITY_RESULT_HANDLERS.add(handler);
      }

      @Override
      public void addPackage(PackageInfo info, List<ResolveInfo> activities, List<ResolveInfo> services) {
        ShadowPackageManager spm = shadowOf(app.getPackageManager());
        if (info != null && info.packageName != null) {
          PackageInfo existing = INSTALLED_PACKAGES.putIfAbsent(info.packageName, info);
          if (existing == null) {
            spm.installPackage(info);
          } else {
            // Merge signatures and higher version code without clobbering services registered by earlier plugins.
            if ((existing.signatures == null || existing.signatures.length == 0)
                && info.signatures != null && info.signatures.length > 0) {
              existing.signatures = info.signatures;
            }
            if (info.getLongVersionCode() > existing.getLongVersionCode()) {
              existing.setLongVersionCode(info.getLongVersionCode());
              if (info.versionName != null) existing.versionName = info.versionName;
            }
          }
        }
        if (activities != null) {
          EXTRA_ACTIVITIES.addAll(activities);
          for (ResolveInfo ri : activities) {
            if (ri.activityInfo != null && ri.filter != null) {
              ComponentName cn = new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name);
              spm.addOrUpdateActivity(ri.activityInfo);
              spm.addIntentFilterForActivity(cn, ri.filter);
            }
          }
        }
        if (services != null) {
          EXTRA_SERVICES.addAll(services);
          for (ResolveInfo ri : services) {
            if (ri.serviceInfo != null) {
              ComponentName cn = new ComponentName(ri.serviceInfo.packageName, ri.serviceInfo.name);
              spm.addOrUpdateService(ri.serviceInfo);
              if (ri.filter != null) spm.addIntentFilterForService(cn, ri.filter);
            }
          }
        }
      }

      @Override
      public void addSystemFeature(String feature, int version) {
        if (feature == null || feature.isEmpty()) return;
        ShadowPackageManager spm = shadowOf(app.getPackageManager());
        spm.setSystemFeature(feature, true);
      }

      @Override
      public void addCommand(String name, CommandHandler handler) {
        if (name == null || handler == null) throw new IllegalArgumentException("name and handler required");
        COMMANDS.put(name, handler);
      }

      @Override
      public void showScreen(Class<? extends Activity> screen) {
        ActivityInfo info = new ActivityInfo();
        info.applicationInfo = app.getApplicationInfo();
        info.packageName = app.getPackageName();
        info.name = screen.getName();
        info.theme = android.R.style.Theme_DeviceDefault_NoActionBar;
        info.flags = ActivityInfo.FLAG_HARDWARE_ACCELERATED;
        info.privateFlags = ActivityInfo.PRIVATE_FLAG_DISABLE_ON_BACK_INVOKED_CALLBACK;  // Back is onBackPressed's, whatever the app has
        info.configChanges = -1;
        shadowOf(app.getPackageManager()).addOrUpdateActivity(info);
        SCREENS.put(info.name, screen);
        Host.startSystemScreen(new Intent().setClassName(info.packageName, info.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      }

      @Override
      public void setWindowScene(WindowScene placing) {
        scene = placing;
        Panels.replaced();
      }

      @Override
      public AddedDisplay addDisplay(DisplaySpec spec) {
        return SecondDisplay.add(app, spec);
      }

      @Override
      public AppDisplay deviceDisplay() {
        return SecondDisplay.own();
      }

      @Override
      public void setAppNatives(AppNatives natives) {
        PluginNatives.natives = natives;
      }

      @Override
      public Activity frontActivity() {
        return Host.front();
      }

      @Override
      public void addLocationObserver(Consumer<Location> observer) {
        if (observer != null) LOCATION_OBSERVERS.add(observer);
      }

      @Override
      public String deviceRole() {
        String role = System.getProperty("apksim.sceneRole");
        if (role != null && !role.isEmpty()) return role;
        try {
          return Device.current().kind();
        } catch (RuntimeException e) {
          return "phone";
        }
      }

      @Override
      public String scenePeerSocket() {
        return System.getProperty("apksim.scenePeerSocket");
      }

      @Override
      public Application application() {
        return app;
      }

      @Override
      public Path stateDir() {
        return stateDir;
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
  }
}
