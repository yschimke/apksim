package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Guest side of the API 1 greeting example. Pass its JAR and optionally the independent probe. */
public final class ServicePluginTest {
  private static final String PKG = "example.greeting", SERVICE = PKG + ".Service", CONNECTION = "Landroid/content/ServiceConnection;";

  public static void main(String[] args) throws Exception {
    try (ServicePlugins plugins = ServicePlugins.open(null, Arrays.stream(args).map(Path::of).toList())) {
      for (int test = 0; test < 4; test++) {
        Vm vm = new Vm(List.of(), "check.client");
        vm.network = false;
        plugins.attach(vm);
        try {
          vm.framework.application(null);
          exercise(vm);
        } finally {
          plugins.reset();
        }
      }
    }
    System.out.println("ServicePluginTest: passed");
  }

  private static void exercise(Vm vm) {
    Object app = vm.framework.app;
    Obj request = Intents.explicit(PKG, SERVICE);
    Object pm = vm.call(app, "getPackageManager", "()" + Packages.PM);
    Object info = vm.call(pm, "getPackageInfo", "(Ljava/lang/String;I)Landroid/content/pm/PackageInfo;", PKG, 0);
    if ((long) vm.call(info, "getLongVersionCode", "()J") != 1L) throw new AssertionError("package version");
    Obj result = (Obj) vm.call(pm, "resolveService", "(" + Intents.TYPE + "I)Landroid/content/pm/ResolveInfo;", request, 0);
    Obj service = (Obj) Beans.value(result, "serviceInfo", "L");
    if (!SERVICE.equals(Beans.value(service, "name", "L"))) throw new AssertionError("discovery");

    List<Object> binders = new ArrayList<>();
    Obj connection = new Obj(CONNECTION);
    connection.data = new Dynamic.Target() {
      public boolean matches(String key) { return key.startsWith("onServiceConnected("); }
      public Object call(Vm vm, String key, Object[] words) {
        if (!Component.of(words[1]).equals(new Component(PKG, SERVICE))) throw new AssertionError("component");
        binders.add(words[2]);
        return null;
      }
    };
    // Cancel a queued connection. Re-using the same connection must not revive the stale callback.
    for (int attempt = 0; attempt < 2; attempt++) {
      if ((int) vm.call(app, "bindService", "(" + Intents.TYPE + CONNECTION + "I)Z", request, connection, 1) == 0)
        throw new AssertionError("bind");
      if (attempt == 0) vm.call(app, "unbindService", "(" + CONNECTION + ")V", connection);
    }
    for (int i = 0; i < 20 && vm.framework.loopers.dispatch(vm.framework.now()); i++) {}
    if (binders.size() != 1) throw new AssertionError("connected " + binders.size() + " times");
    Object data = vm.callStatic(Parcels.TYPE, "obtain", "()" + Parcels.TYPE);
    Object reply = vm.callStatic(Parcels.TYPE, "obtain", "()" + Parcels.TYPE);
    try {
      String signature = "(I" + Parcels.TYPE + Parcels.TYPE + "I)Z";
      if ((int) vm.call(binders.get(0), "transact", signature, 2, data, reply, 0) != 0) throw new AssertionError("unknown code");
      if ((int) vm.call(binders.get(0), "transact", signature, 1, data, reply, 0) == 0) throw new AssertionError("transact");
      vm.call(reply, "readException", "()V");
      if (!"Hello from apksim".equals(vm.call(reply, "readString", "()Ljava/lang/String;"))) throw new AssertionError("reply");
    } finally {
      vm.call(data, "recycle", "()V");
      vm.call(reply, "recycle", "()V");
      vm.call(app, "unbindService", "(" + CONNECTION + ")V", connection);
    }
  }
}
