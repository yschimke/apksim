package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.util.ArrayList;
import java.util.List;

/** The input methods of this phone: the engine's own keyboard, on, and any the app brings, not turned on in settings. */
final class Keyboards {
  static final String INFO = "Landroid/view/inputmethod/InputMethodInfo;";
  private static final String PACKAGE = "com.android.inputmethod.latin", CLASS = PACKAGE + ".LatinIME", TEXT = "Ljava/lang/String;", LABEL = "Ljava/lang/CharSequence;",
      MANAGER = "Landroid/content/pm/PackageManager;", COMPONENT = "Landroid/content/ComponentName;";
  private Keyboards() {}

  private static Obj info(Vm vm, String pkg, String type, String label) { return Beans.make(vm, INFO, "packageName", pkg, "serviceName", type, "label", label); }
  static Obj current(Vm vm) { return info(vm, PACKAGE, CLASS, "Android Keyboard"); }
  static List<Object> enabled(Vm vm) { return new ArrayList<>(List.of(current(vm))); }
  static List<Object> all(Vm vm) {
    List<Object> out = enabled(vm);
    Obj intent = vm.construct("Landroid/content/Intent;", "(" + TEXT + ")V", "android.view.InputMethod");
    Obj manager = (Obj) vm.call(vm.framework.app, "getPackageManager", "()" + MANAGER);
    for (Object o : (List<?>) Interpreter.identity(vm.call(manager, "queryIntentServices", "(Landroid/content/Intent;I)Ljava/util/List;", intent, 0))) {
      Obj service = (Obj) Beans.value((Obj) o, "serviceInfo", "Landroid/content/pm/ServiceInfo;");
      String pkg = (String) Beans.value(service, "packageName", TEXT), type = (String) Beans.value(service, "name", TEXT);
      out.add(info(vm, pkg, type, String.valueOf(vm.call(service, "loadLabel", "(" + MANAGER + ")" + LABEL, manager))));
    }
    return out;
  }

  static Object invoke(Vm vm, Obj self, String method, Object[] a) {
    String pkg = self == null ? null : (String) Beans.value(self, "packageName", TEXT), type = self == null ? null : (String) Beans.value(self, "serviceName", TEXT);
    return switch (method) {
      case "getId()" + TEXT -> pkg + "/" + (type.startsWith(pkg + ".") ? type.substring(pkg.length()) : type);
      case "getComponent()" + COMPONENT -> vm.construct(COMPONENT, "(" + TEXT + TEXT + ")V", pkg, type);
      case "loadLabel(" + MANAGER + ")" + LABEL -> Beans.value(self, "label", LABEL);
      case "getServiceInfo()Landroid/content/pm/ServiceInfo;" -> Beans.make(vm, "Landroid/content/pm/ServiceInfo;", "packageName", pkg, "name", type, "enabled", 1, "exported", 1,
          "permission", "android.permission.BIND_INPUT_METHOD");
      case "getSubtypeCount()I", "getIsDefaultResourceId()I" -> 0;
      default -> Platform.MISSING;
    };
  }
}
