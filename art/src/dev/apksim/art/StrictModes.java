package dev.apksim.art;

import dev.apksim.art.Vm.Obj;

/**
 * Builders of StrictMode's policies. The engine does not look for violations: files and the network are the host's, and
 * are not slow in the way a policy watches for. A penalty therefore never comes, and a policy only has to exist.
 */
final class StrictModes {
  private static final String OWNER = "Landroid/os/StrictMode$";

  private StrictModes() {}

  static Object call(Vm vm, String owner, String method, Obj self) {
    if (!owner.startsWith(OWNER) || !owner.endsWith("Policy$Builder;")) return Platform.MISSING;
    String policy = owner.substring(0, owner.indexOf("$Builder")) + ";", name = method.substring(0, method.indexOf('('));
    if (name.equals("<init>")) return null;
    if (method.equals("build()" + policy)) return vm.allocate(policy);
    boolean option = name.startsWith("detect") || name.startsWith("permit") || name.startsWith("penalty") || name.equals("setClassInstanceLimit");
    return option && method.endsWith(")" + owner) ? self : Platform.MISSING;
  }
}
