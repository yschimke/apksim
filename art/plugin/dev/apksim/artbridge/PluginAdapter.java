package dev.apksim.artbridge;

import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import dev.apksim.art.ServicePlugins;
import dev.apksim.art.ServicePlugins.Binding;
import dev.apksim.art.ServicePlugins.Name;
import dev.apksim.art.ServicePlugins.Request;
import dev.apksim.art.ServicePlugins.Service;
import dev.apksim.plugin.ActivityHandler;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.BoundServiceHandler;
import dev.apksim.plugin.CommandHandler;
import dev.apksim.plugin.PluginContext;
import dev.apksim.plugin.TileRenderer;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Predicate;
import java.util.jar.JarFile;

/**
 * The optional Java side of ART's service plugin boundary. Java and DEX clients share one registry.
 * Registration finishes before application startup. Each plugin owns its private dependencies.
 */
public final class PluginAdapter implements ServicePlugins.Adapter {
  private static final String DESCRIPTOR = "META-INF/apksim-plugin.properties";
  private record Spec(String id, String entry, URL jar, boolean lasting) {}
  private record Entry(String owner, ComponentName name, Predicate<Intent> matches, BoundServiceHandler handler, boolean lasting) {}
  private final List<Spec> specs = new ArrayList<>();
  private final Map<String, Loader> lasting = new HashMap<>();
  private final List<AutoCloseable> active = new ArrayList<>();
  private final Map<String, PackageInfo> packages = new LinkedHashMap<>();
  private final Map<ComponentName, ServiceInfo> services = new LinkedHashMap<>();
  private final Map<ComponentName, Entry> entries = new LinkedHashMap<>();
  private final Manager manager = new Manager();

  @Override public void configure(ServicePlugins host, List<Path> paths) throws IOException {
    Set<String> ids = new HashSet<>();
    for (Path path : paths) {
      if (!Files.isRegularFile(path) || !Files.isReadable(path)) throw new IOException("--plugin cannot read " + path);
      try (JarFile jar = new JarFile(path.toFile())) {
        var descriptor = jar.getJarEntry(DESCRIPTOR);
        if (descriptor == null) throw new IOException("missing " + DESCRIPTOR);
        var manifest = jar.getManifest();
        if (manifest != null && manifest.getMainAttributes().getValue("Class-Path") != null)
          throw new IOException("bundle dependencies in the JAR, manifest Class-Path is unsupported");
        Properties p = new Properties();
        try (var in = jar.getInputStream(descriptor)) { p.load(in); }
        String id = p.getProperty("id", ""), entry = p.getProperty("class", ""), lasts = p.getProperty("lasting", "false");
        if (!"1".equals(p.getProperty("api"))) throw new IOException("expected api=1");
        if (!lasts.equals("true") && !lasts.equals("false")) throw new IOException("lasting is true or false");
        if (!id.matches("[a-z][a-z0-9.-]*")) throw new IOException("invalid plugin id: " + id);
        if (!ids.add(id)) throw new IOException("duplicate plugin id: " + id);
        if (entry.isEmpty() || jar.getJarEntry(entry.replace('.', '/') + ".class") == null)
          throw new IOException("missing plugin class: " + entry);
        specs.add(new Spec(id, entry, path.toUri().toURL(), Boolean.parseBoolean(lasts)));
      } catch (IOException | IllegalArgumentException e) {
        throw new IOException("--plugin " + path + ": " + e.getMessage(), e);
      }
    }
    Looper.attach(host);
  }

  private static final class Loader extends URLClassLoader {
    Loader(URL jar) { super(new URL[]{jar}, ClassLoader.getPlatformClassLoader()); }

    @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      if (name.startsWith("android.") || name.startsWith("dev.apksim.plugin."))
        return ApksimPlugin.class.getClassLoader().loadClass(name);
      return super.loadClass(name, resolve);
    }
  }

  @Override public void install(String packageName) {
    if (!active.isEmpty()) throw new IllegalStateException("service plugins already installed");
    App application = new App(packageName);
    for (Spec spec : specs) {
      try {
        Loader loader = spec.lasting ? lasting.computeIfAbsent(spec.id, id -> new Loader(spec.jar)) : new Loader(spec.jar);
        if (!spec.lasting) active.add(loader);
        Class<?> type = loader.loadClass(spec.entry);
        if (type.getClassLoader() != loader) throw new IllegalArgumentException("reserved plugin class");
        ApksimPlugin plugin = type.asSubclass(ApksimPlugin.class).getConstructor().newInstance();
        active.add(plugin);
        Registration registration = new Registration(application, spec);
        try {
          plugin.onInstall(registration);
        } finally {
          registration.installing = false;
          // Only an earlier service whose owner has yet to install can still be awaited.
          synchronized (clients) {
            previous.values().removeIf(entry -> entry.owner.equals(spec.id));
          }
        }
      } catch (Throwable e) {
        reset();
        throw new IllegalStateException("cannot install service plugin " + spec.id, e);
      }
    }
    synchronized (clients) {
      previous.clear();
      waiting.removeIf(call -> !entries.containsKey(call.name));
    }
  }

  private static void cleanup(AutoCloseable resource) {
    try { resource.close(); }
    catch (Throwable e) { System.err.println("[apksim] service plugin cleanup failed: " + e); }
  }

  @Override public void reset() {
    if (active.isEmpty()) return;
    synchronized (clients) {
      previous.clear();
      for (Entry entry : entries.values()) if (entry.lasting) previous.put(entry.name, entry);
      clients.clear();
      waiting.clear();
      waiting.addAll(queued);
      queued.clear();
      entries.clear();
      services.clear();
      packages.clear();
    }
    while (!active.isEmpty()) cleanup(active.remove(active.size() - 1));
  }

  @Override public void close() {
    reset();
    lasting.values().forEach(PluginAdapter::cleanup);
    lasting.clear();
    Looper.attach(null);
  }

  private final class Registration implements PluginContext {
    private final Application app;
    private final Spec spec;
    private final Thread thread = Thread.currentThread();
    private boolean installing = true;

    Registration(Application app, Spec spec) { this.app = app; this.spec = spec; }
    @Override public Application application() { return app; }

    private void check() {
      if (Thread.currentThread() != thread || !installing)
        throw new IllegalStateException("register services only during onInstall");
    }

    @Override public void addPackage(PackageInfo info, List<ResolveInfo> list) {
      check();
      Objects.requireNonNull(info.packageName);
      if (info.applicationInfo == null) info.applicationInfo = applicationInfo(info.packageName);
      PackageInfo old = packages.putIfAbsent(info.packageName, info);
      if (old != null && info.getLongVersionCode() > old.getLongVersionCode()) {
        old.setLongVersionCode(info.getLongVersionCode());
        if (info.versionName != null) old.versionName = info.versionName;
      }
      if (info.services != null) for (ServiceInfo s : info.services) add(s);
      if (list != null) for (ResolveInfo r : list) if (r != null && r.serviceInfo != null) add(r.serviceInfo);
    }

    private void add(ServiceInfo service) {
      if (service.applicationInfo == null) service.applicationInfo = applicationInfo(service.packageName);
      services.put(new ComponentName(service.packageName, service.name), service);
    }

    @Override public void addBoundService(ComponentName name, Predicate<Intent> matches, BoundServiceHandler handler) {
      check();
      var entry = new Entry(spec.id, Objects.requireNonNull(name), Objects.requireNonNull(matches), Objects.requireNonNull(handler), spec.lasting);
      List<Call> reconnect = new ArrayList<>();
      synchronized (clients) {
        if (entries.putIfAbsent(name, entry) != null) throw new IllegalArgumentException("duplicate plugin service " + name);
        if (spec.lasting) {
          waiting.removeIf(call -> {
            if (!name.equals(call.name)) return false;
            reconnect.add(call);
            return true;
          });
        }
      }
      for (Call c : reconnect) bindClient(c.intent, c.executor, c.client);
    }

    @Override public void addActivity(Predicate<Intent> matcher, ActivityHandler handler) {
      throw new UnsupportedOperationException("addActivity needs the default engine");
    }

    @Override public void addCommand(CommandHandler handler) {
      throw new UnsupportedOperationException("addCommand needs the default engine");
    }

    @Override public void addTileRenderer(TileRenderer renderer) {
      throw new UnsupportedOperationException("the standalone interpreter shows no tiles, so no plugin can draw them");
    }
  }

  private ApplicationInfo applicationInfo(String pkg) {
    PackageInfo info = packages.get(pkg);
    if (info != null) return info.applicationInfo;
    ApplicationInfo app = new ApplicationInfo();
    app.packageName = pkg;
    return app;
  }

  private ServiceInfo serviceInfo(ComponentName n) {
    ServiceInfo info = services.get(n);
    if (info == null && entries.containsKey(n)) {
      info = new ServiceInfo();
      info.name = n.getClassName();
      info.packageName = n.getPackageName();
      info.applicationInfo = applicationInfo(info.packageName);
      info.exported = true;
    }
    return info;
  }

  private final class Manager extends PackageManager {
    @Override public PackageInfo getPackageInfo(String pkg, int flags) throws NameNotFoundException {
      PackageInfo info = packages.get(pkg);
      if (info == null) throw new NameNotFoundException(pkg);
      return info;
    }
    @Override public ServiceInfo getServiceInfo(ComponentName name, int flags) throws NameNotFoundException {
      ServiceInfo info = serviceInfo(name);
      if (info == null) throw new NameNotFoundException(name.toString());
      return info;
    }
    @Override public List<ResolveInfo> queryIntentServices(Intent intent, int flags) {
      List<ResolveInfo> result = new ArrayList<>();
      for (Entry entry : entries.values()) if (entry.matches.test(intent)) {
        ResolveInfo match = new ResolveInfo();
        match.serviceInfo = serviceInfo(entry.name);
        result.add(match);
      }
      if (services.containsKey(intent.getComponent()) && !entries.containsKey(intent.getComponent())) {
        ResolveInfo match = new ResolveInfo();
        match.serviceInfo = services.get(intent.getComponent());
        result.add(match);
      }
      return result;
    }
  }

  private final class App extends Application {
    private final String pkg;
    App(String pkg) { this.pkg = pkg; }
    @Override public String getPackageName() { return pkg; }
    @Override public PackageManager getPackageManager() { return manager; }
    @Override public boolean bindService(Intent i, int flags, Executor executor, ServiceConnection client) {
      return bindClient(i, Objects.requireNonNull(executor), Objects.requireNonNull(client));
    }
    @Override public void unbindService(ServiceConnection client) {
      synchronized (clients) {
        queued.removeIf(c -> c.client == client);
        boolean pending = waiting.removeIf(c -> c.client == client);
        if (clients.remove(client) == null && !pending)
          throw new IllegalArgumentException("Service not registered: " + client);
      }
    }
  }

  // Re-submit undelivered binds to lasting services on the next install. A connection's token
  // lives only until unbind, even if the same ServiceConnection is immediately bound again.
  private record Call(ComponentName name, Intent intent, Executor executor, ServiceConnection client) {}
  private final Map<ServiceConnection, Object> clients = new IdentityHashMap<>();
  private final Map<ComponentName, Entry> previous = new LinkedHashMap<>();
  private final List<Call> waiting = new ArrayList<>(), queued = new ArrayList<>();

  private boolean bindClient(Intent intent, Executor executor, ServiceConnection client) {
    Entry entry;
    synchronized (clients) {
      entry = match(entries, intent);
      if (entry == null) {
        Entry before = match(previous, intent);
        if (before == null) return false;
        waiting.add(new Call(before.name, new Intent(intent), executor, client));
        return true;
      }
    }
    IBinder binder = entry.handler.onBind(intent);
    if (binder == null) return false;
    Call call = new Call(entry.name, new Intent(intent), executor, client);
    Object token;
    synchronized (clients) {
      token = clients.computeIfAbsent(client, key -> new Object());
      if (entry.lasting) queued.add(call);
    }
    executor.execute(() -> {
      synchronized (clients) {
        if (clients.get(client) != token) return;
        if (entry.lasting) queued.remove(call);
      }
      client.onServiceConnected(entry.name, binder);
    });
    return true;
  }

  private static Entry match(Map<ComponentName, Entry> all, Intent intent) {
    for (Entry entry : all.values()) if (entry.matches.test(intent)) return entry;
    return null;
  }

  // Only transport data and Binder transactions cross back to the DEX engine.
  @Override public List<ServicePlugins.Package> packages() {
    return packages.keySet().stream().map(this::packageInfo).toList();
  }

  @Override public ServicePlugins.Package packageInfo(String pkg) {
    PackageInfo p = packages.get(pkg);
    if (p == null) return null;
    ApplicationInfo a = p.applicationInfo;
    return new ServicePlugins.Package(pkg, p.getLongVersionCode(), p.versionName, a.uid, a.targetSdkVersion, a.enabled);
  }

  @Override public Service serviceInfo(Name name) {
    return name == null ? null : describe(serviceInfo(new ComponentName(name.pkg(), name.name())));
  }

  private static Service describe(ServiceInfo s) {
    return s == null ? null : new Service(new Name(s.packageName, s.name), s.permission, s.exported, s.enabled);
  }

  @Override public List<Service> query(Request request) {
    return manager.queryIntentServices(Intent.fromGuest(request), 0).stream().map(r -> describe(r.serviceInfo)).toList();
  }

  @Override public Binding bind(Request request) {
    Intent intent = Intent.fromGuest(request);
    Entry entry = match(entries, intent);
    if (entry == null) return null;
    IBinder binder = entry.handler.onBind(intent);
    Name name = new Name(entry.name.getPackageName(), entry.name.getClassName());
    return new Binding(name, binder == null ? null : new Endpoint(binder));
  }

  private record Endpoint(IBinder binder) implements ServicePlugins.Endpoint {
    @Override public String descriptor() {
      try { return binder.getInterfaceDescriptor(); } catch (RemoteException e) { return null; }
    }
    @Override public boolean transact(int code, ServicePlugins.Parcel data, ServicePlugins.Parcel reply, int flags) throws RemoteException {
      return binder.transact(code, Parcel.wrap(data), Parcel.wrap(reply), flags);
    }
  }
}
