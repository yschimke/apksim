package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Boundary between guest objects and local service plugins. Android classes used by a Java plugin
 * live in a separate loader. Neither these classes nor the plugin JARs enter the guest's class space.
 * One adapter per run, with a new Application (and normally new plugin loaders) per test.
 */
public final class ServicePlugins implements AutoCloseable {
  public record Name(String pkg, String name) {
    Component component() { return new Component(pkg, name); }
    private static Name from(Component c) { return c == null ? null : new Name(c.pkg(), c.name()); }
  }
  public record Request(Name component, String action, String pkg, String type, String data, Set<String> categories, int flags) {
    private static Request from(Obj peer) {
      Intents i = Intents.of(peer);
      return new Request(Name.from(i.component), i.action, i.packageName, i.mimeType, i.data == null ? null : i.data.toString(),
          i.categories == null ? null : Set.copyOf(i.categories), i.flags);
    }
  }
  public record Package(String pkg, long version, String versionName, int uid, int targetSdk, boolean enabled) {}
  public record Service(Name name, String permission, boolean exported, boolean enabled) {}
  public record Binding(Name name, Endpoint binder) {}
  public interface Endpoint {
    String descriptor();
    boolean transact(int code, Parcel data, Parcel reply, int flags) throws Exception;
  }
  public interface Parcel {
    Object call(String method, Object... args);
  }
  public interface Adapter extends AutoCloseable {
    void configure(ServicePlugins host, List<Path> paths) throws IOException;
    void install(String packageName);
    void reset();
    List<Package> packages();
    Package packageInfo(String pkg);
    Service serviceInfo(Name name);
    List<Service> query(Request request);
    Binding bind(Request request);
    @Override void close();
  }

  private final URLClassLoader loader;
  private final Adapter adapter;
  private volatile Vm vm;
  private boolean closed;

  private ServicePlugins(URLClassLoader loader, Adapter adapter) {
    this.loader = loader;
    this.adapter = adapter;
  }

  static ServicePlugins open(Vm vm, List<Path> paths) throws IOException {
    Path jar;
    try {
      jar = Path.of(ServicePlugins.class.getProtectionDomain().getCodeSource().getLocation().toURI()).resolveSibling("art-plugin.jar");
    } catch (URISyntaxException e) {
      throw new IOException("cannot find ART service plugin adapter", e);
    }
    if (!Files.isRegularFile(jar)) throw new IOException("missing " + jar + ", rebuild ART with plugin support");
    URLClassLoader loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, ServicePlugins.class.getClassLoader());
    try {
      Adapter adapter = loader.loadClass("dev.apksim.artbridge.PluginAdapter").asSubclass(Adapter.class).getConstructor().newInstance();
      ServicePlugins host = new ServicePlugins(loader, adapter);
      adapter.configure(host, paths);
      if (vm != null) host.attach(vm);
      return host;
    } catch (ReflectiveOperationException e) {
      loader.close();
      throw new IOException("cannot load ART service plugin adapter", e);
    } catch (IOException | RuntimeException | Error e) {
      loader.close();
      throw e;
    }
  }

  void attach(Vm vm) {
    if (closed || this.vm != null) throw new IllegalStateException("plugins already attached or closed");
    this.vm = vm;
    vm.framework.plugins = this;
  }

  void install() { adapter.install(vm.framework.context.pkg); }

  void reset() {
    if (vm == null) return;
    try {
      adapter.reset();
    } finally {
      vm.framework.plugins = null;
      vm = null;
    }
  }

  @Override public void close() {
    if (closed) return;
    closed = true;
    try {
      reset();
      adapter.close();
    } finally {
      try { loader.close(); } catch (IOException e) { System.err.println("[apksim] service adapter cleanup failed: " + e); }
    }
  }

  public void post(Runnable task) { vm.framework.loopers.postMain(task); }

  // Share the actual guest parcel and its cursor. No host re-encoding or serialization round trip.
  public Parcel obtain() { return parcel((Obj) Parcels.call(vm, Parcels.TYPE, "obtain()" + Parcels.TYPE, null, new Object[0])); }

  Parcel parcel(Obj peer) {
    if (peer == null) return null;
    Vm current = vm;
    return (method, args) -> {
      try {
        Object answer = Parcels.call(current, Parcels.TYPE, method, peer, args);
        if (answer == Platform.MISSING) throw new UnsupportedOperationException("Parcel." + method);
        return answer;
      } catch (Vm.Thrown e) {
        if (e.value instanceof RuntimeException cause) throw cause;
        throw e;
      }
    };
  }

  Binding bind(Obj intent) { return adapter.bind(Request.from(intent)); }

  private static final String PM = "Landroid/content/pm/";

  private Obj application(Package p) {
    return Beans.make(vm, PM + "ApplicationInfo;", "packageName", p.pkg, "processName", p.pkg, "uid", p.uid,
        "targetSdkVersion", p.targetSdk, "enabled", p.enabled ? 1 : 0);
  }

  private Obj describe(Package p) {
    return Beans.make(vm, PM + "PackageInfo;", "packageName", p.pkg, "applicationInfo", application(p),
        "versionName", p.versionName, "versionCode", (int) p.version, "longVersionCode", p.version);
  }

  Obj packageInfo(String pkg, boolean app) {
    Package p = adapter.packageInfo(pkg);
    return p == null ? null : app ? application(p) : describe(p);
  }

  void installed(List<Object> result, boolean app) {
    for (Package p : adapter.packages()) result.add(app ? application(p) : describe(p));
  }

  private Obj service(Service s) {
    Package p = adapter.packageInfo(s.name.pkg);
    if (p == null) p = new Package(s.name.pkg, 0, null, 0, 0, true);
    return Beans.make(vm, PM + "ServiceInfo;", "name", s.name.name, "packageName", s.name.pkg, "permission", s.permission,
        "enabled", s.enabled ? 1 : 0, "exported", s.exported ? 1 : 0, "applicationInfo", application(p));
  }

  Obj serviceInfo(Component name) {
    Service s = adapter.serviceInfo(Name.from(name));
    return s == null ? null : service(s);
  }

  void query(Obj intent, List<Object> result) {
    for (Service s : adapter.query(Request.from(intent)))
      result.add(Beans.make(vm, PM + "ResolveInfo;", "serviceInfo", service(s)));
  }
}
