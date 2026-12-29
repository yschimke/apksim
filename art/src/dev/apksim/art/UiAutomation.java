package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.io.IOException;

/** Test-only automation. Shell commands have the guest ADB allowlist and no access to a host shell. */
final class UiAutomation implements Dynamic.Target {
  private static final String TYPE = "Landroid/app/UiAutomation;";
  private static final String SERVICE = "Landroid/accessibilityservice/AccessibilityServiceInfo;";
  private static final String EVENT = "Landroid/view/accessibility/AccessibilityEvent;";
  private static final String INFO = AccessNodes.INFO, WINDOW = "Landroid/view/accessibility/AccessibilityWindowInfo;";
  private volatile Object listener;
  private volatile long lastEvent;

  static void publish(Vm vm, Obj event) {
    if (vm.instrumentation == null || vm.instrumentation.automation == null) return;
    UiAutomation automation = vm.instrumentation.automation;
    Object target = automation.listener;
    if (target == null) return;
    Obj copy = Beans.copy(vm, event, EVENT);
    if (((int) Beans.value(copy, "eventType", "I") & (int) Beans.value(automation.service, "eventTypes", "I")) == 0) return;
    automation.lastEvent = System.nanoTime();
    vm.framework.loopers.postMain(() -> {
      if (target == automation.listener) vm.call(target, "onAccessibilityEvent", "(" + EVENT + ")V", copy);
    });
  }

  static void publish(Widget view, int type) {
    Vm vm = view.vm;
    if (vm.instrumentation == null || vm.instrumentation.automation == null) return;
    Obj event = Beans.make(vm, EVENT, "eventType", type, "eventTime", vm.framework.now());
    Nodes.event(view, event);
    publish(vm, event);
  }

  /** Each service query sees the actual view tree including nodes from virtual providers. */
  private record NodeKey(Widget view, int id) {}
  private static Obj snapshot(Vm vm, Widget view, int id, Obj parent, Obj window, java.util.Set<NodeKey> seen) {
    if (!seen.add(new NodeKey(view, id))) return null;
    Object provider = AccessNodes.provider(vm, view.peer, view.accessibilityDelegate);
    Obj info = provider == null ? Nodes.create(view) : (Obj) vm.call(provider, "createAccessibilityNodeInfo", "(I)" + INFO, id);
    if (info == null) return null;
    var children = new java.util.ArrayList<Obj>();
    if (provider == null) {
      for (View child : view.children) if (child.visibility == 0 && child instanceof Widget w) {
        Obj found = snapshot(vm, w, -1, info, window, seen);
        if (found != null) children.add(found);
      }
    } else for (Object child : new java.util.ArrayList<>(AccessNodes.children(info))) {
      Widget w = child instanceof Obj obj && obj.data instanceof Widget other ? other : view;
      Obj found = snapshot(vm, w, child instanceof Integer number ? number : -1, info, window, seen);
      if (found != null) children.add(found);
    }
    info.data = new Dynamic.Target() {
      public boolean matches(String key) {
        return key.startsWith("getChild(") || key.startsWith("getParent(") || key.equals("getChildCount()I")
            || key.equals("getWindow()" + WINDOW) || key.equals("getWindowId()I") || key.equals("refresh()Z");
      }
      public Object call(Vm guest, String key, Object[] words) {
        if (key.startsWith("getChild(")) {
          int index = (int) words[1];
          return index >= 0 && index < children.size() ? children.get(index) : null;
        }
        if (key.startsWith("getParent(")) return parent;
        if (key.startsWith("getWindowId(")) return Beans.value(window, "id", "I");
        if (key.startsWith("getWindow(")) return window;
        if (key.equals("refresh()Z")) return InstrumentationApi.main(guest, () -> {
          if (!view.attached || !view.isShown()) return 0;
          Obj fresh = snapshot(guest, view, id, parent, window, new java.util.HashSet<>());
          if (fresh == null) return 0;
          Obj current = (Obj) words[0];
          current.fields = fresh.fields;
          current.data = fresh.data;
          return 1;
        });
        return children.size();
      }
    };
    return info;
  }

  private static Obj window(Vm vm, Win win, int layer) {
    Obj window = Beans.make(vm, WINDOW, "id", System.identityHashCode(win), "displayId", 0, "layer", layer,
        "type", 1, "focused", win.focused ? 1 : 0, "active", vm.framework.windows.top() == win ? 1 : 0);
    window.data = new Dynamic.Target() {
      public boolean matches(String key) { return key.startsWith("getRoot(") || key.equals("getBoundsInScreen(Landroid/graphics/Rect;)V") || key.equals("recycle()V"); }
      public Object call(Vm guest, String key, Object[] words) {
        if (key.startsWith("getBoundsInScreen(")) {
          vm.call(words[1], "set", "(IIII)V", win.x, win.y, win.x + win.width, win.y + win.height);
          return null;
        }
        if (key.equals("recycle()V")) return null; // no object pool
        return InstrumentationApi.main(guest, () -> win.removed ? null : snapshot(guest, win.root, -1, null, window, new java.util.HashSet<>()));
      }
    };
    return window;
  }

  private Obj service;
  private final Obj peer = new Obj(TYPE);

  private UiAutomation(Vm vm) {
    peer.data = this;
    service = Beans.make(vm, SERVICE, "eventTypes", -1, "feedbackType", 16, "flags", 0x12, "notificationTimeout", 0L);
  }
  static Obj of(Vm vm) {
    return (Obj) InstrumentationApi.main(vm, () -> {
      if (vm.instrumentation.automation == null) vm.instrumentation.automation = new UiAutomation(vm);
      return vm.instrumentation.automation.peer;
    });
  }

  @Override public boolean matches(String method) {
    return switch (method) {
      case "takeScreenshot()Landroid/graphics/Bitmap;", "setOnAccessibilityEventListener(Landroid/app/UiAutomation$OnAccessibilityEventListener;)V",
          "setRotation(I)Z", "getWindows()Ljava/util/List;", "getWindowsOnAllDisplays()Landroid/util/SparseArray;", "waitForIdle(JJ)V", "getServiceInfo()" + SERVICE, "setServiceInfo(" + SERVICE + ")V",
          "executeShellCommand(Ljava/lang/String;)Landroid/os/ParcelFileDescriptor;",
          "injectInputEvent(Landroid/view/InputEvent;Z)Z",
          "grantRuntimePermission(Ljava/lang/String;Ljava/lang/String;)V",
          "revokeRuntimePermission(Ljava/lang/String;Ljava/lang/String;)V",
          "getRootInActiveWindow()Landroid/view/accessibility/AccessibilityNodeInfo;" -> true;
      default -> false;
    };
  }

  @Override public Object call(Vm vm, String key, Object[] words) {
    if (key.equals("waitForIdle(JJ)V")) {
      long start = System.nanoTime(), quiet = (long) words[1], limit = (long) words[3];
      while ((System.nanoTime() - lastEvent) / 1_000_000L < quiet) {
        if ((System.nanoTime() - start) / 1_000_000L >= limit) throw new Vm.Thrown(new java.util.concurrent.TimeoutException());
        try { Thread.sleep(5); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new Vm.Thrown(e); }
      }
    }
    return InstrumentationApi.main(vm, () -> {
      if (key.equals("takeScreenshot()Landroid/graphics/Bitmap;")) {
        // Transfer ownership to the guest. Returning this frame to Scratch could change a saved screenshot.
        for (Win win : vm.framework.windows.shown()) if ((win.params.flags & 0x2000) != 0) return null; // FLAG_SECURE
        return Bitmaps.peer(vm, vm.framework.render());
      }
      if (key.equals("waitForIdle(JJ)V")) { InstrumentationApi.idle(vm); return null; }
      if (key.startsWith("setOnAccessibilityEventListener")) { listener = words[1]; return null; }
      if (key.equals("setRotation(I)Z")) {
        int to = (int) words[1];
        if (to < -2 || to > 3) throw new Vm.Thrown(new IllegalArgumentException("rotation"));
        // -2 unfreezes, -1 freezes at the current angle. The simulated phone has no
        // automatic orientation sensor, so both leave the current rotation unchanged.
        if (to >= 0) {
          int turns = (to - vm.framework.rotation + 4) % 4;
          for (int i = 0; i < (turns == 3 ? 1 : turns); i++) {
            String result = DisplayControls.command(vm.framework, "rotate", turns == 3 ? "left" : "right");
            if (!result.equals("ok")) return 0;
          }
          InstrumentationApi.idle(vm);
        }
        return 1;
      }
      if (key.startsWith("getWindows")) {
        var result = new java.util.ArrayList<Obj>();
        var shown = vm.framework.windows.shown();
        for (int i = shown.size()-1; i >= 0; i--) result.add(window(vm, shown.get(i), i));
        if (key.startsWith("getWindowsOnAllDisplays")) {
          Obj array = vm.construct("Landroid/util/SparseArray;");
          vm.call(array, "put", "(ILjava/lang/Object;)V", 0, result);
          return array;
        }
        return result;
      }
      if (key.startsWith("getServiceInfo")) return Beans.copy(vm, service, SERVICE);
      if (key.startsWith("setServiceInfo")) {
        service = Beans.copy(vm, (Obj) words[1], SERVICE);
        return null;
      }
      if (key.startsWith("executeShellCommand")) {
        try {
          byte[] data = new AdbShell(vm, null).run((String) words[1]);
          return Descriptors.output(vm, data);
        } catch (IOException e) { throw new Vm.Thrown(e); }
      }
      if (key.startsWith("injectInputEvent")) {
        boolean delivered = TestInput.inject(vm.framework, (Obj) words[1], false);
        if (delivered) lastEvent = System.nanoTime();
        if ((int) words[2] != 0) InstrumentationApi.idle(vm);
        return delivered ? 1 : 0;
      }
      if (key.startsWith("getRootInActiveWindow")) {
        Win top = vm.framework.windows.top();
        return top == null ? null : snapshot(vm, top.root, -1, null, window(vm, top, 0), new java.util.HashSet<>());
      }
      if (!vm.framework.context.pkg.equals(words[1]))
        throw new Vm.Thrown(new IllegalArgumentException("unknown package " + words[1]));
      vm.framework.context.permissions.automate((String) words[2], key.startsWith("grant"));
      return null;
    });
  }
}
