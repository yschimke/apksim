package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.util.ArrayList;
import java.util.List;

/** What toolkits that bring their own widgets ask of the platform: windows of their own, hover, insets, held keys and keyboards. */
public final class WindowsTest {
  private static final String VIEW = "Landroid/view/View;", PARAMS = "Landroid/view/ViewGroup$LayoutParams;", WINDOWS = "Landroid/view/WindowManager;",
      LAYOUT = "Landroid/view/WindowManager$LayoutParams;", INSETS = "Landroid/view/WindowInsets;";
  private static Vm vm;
  private static Obj activity;

  private static void expect(Object expected, Object actual) {
    if (!java.util.Objects.equals(expected, actual)) throw new AssertionError("expected " + expected + ", got " + actual);
  }

  private static void refused(String type, Runnable work) {
    try { work.run(); }
    catch (Vm.Thrown e) {
      if (e.toString().contains(type) || e.value.toString().contains(type) || e.value instanceof Obj o && o.type.contains(type)) return;
      throw e;
    }
    throw new AssertionError("expected " + type);
  }

  private static Obj text(String value) {
    Obj view = vm.construct("Landroid/widget/TextView;", "(Landroid/content/Context;)V", activity);
    vm.call(view, "setText", "(Ljava/lang/CharSequence;)V", value);
    return view;
  }

  private static Obj panel(int w, int h, int type, int flags, Object token, int x, int y) {
    Obj p = vm.construct(LAYOUT, "(IIIII)V", w, h, type, flags, -3);
    Lp.Window lp = (Lp.Window) p.data;
    lp.token = token;
    lp.gravity = 51;
    lp.x = x;
    lp.y = y;
    return p;
  }

  private static void frame() { vm.framework.invalidate(); vm.framework.tick(); }
  private static String place(Obj view) { Win w = vm.framework.windows.of(view); return w.x + "," + w.y + " " + w.width + "x" + w.height; }

  private static void windows() {
    Object manager = vm.call(activity, "getSystemService", "(Ljava/lang/String;)Ljava/lang/Object;", "window");
    Obj content = text("behind");
    vm.call(activity, "setContentView", "(" + VIEW + ")V", content);
    frame();
    Object token = vm.call(content, "getApplicationWindowToken", "()Landroid/os/IBinder;");
    String add = "(" + VIEW + PARAMS + ")V";

    // A panel counts its position from the window that owns it and stays on the screen.
    Obj floating = text("floating"), at = panel(200, 100, 1000, 8, token, 60, 300);
    vm.call(manager, "addView", add, floating, at);
    frame();
    expect("60,300 200x100", place(floating));
    expect(true, vm.framework.nodes().contains("floating"));
    expect(1, vm.call(floating, "isAttachedToWindow", "()Z"));
    ((Lp.Window) at.data).x = 5000;
    vm.call(manager, "updateViewLayout", add, floating, at);
    frame();
    expect("622,300 200x100", place(floating));
    ((Lp.Window) at.data).flags |= 0x200; // no limits
    vm.call(manager, "updateViewLayout", add, floating, at);
    frame();
    expect("5000,300 200x100", place(floating));

    refused("already been added", () -> vm.call(manager, "addView", add, floating, at));
    refused("BadToken", () -> vm.call(manager, "addView", add, text("orphan"), panel(10, 10, 1000, 8, null, 0, 0)));
    refused("BadToken", () -> vm.call(manager, "addView", add, text("overlay"), panel(10, 10, 2038, 8, null, 0, 0)));
    vm.call(manager, "removeViewImmediate", "(" + VIEW + ")V", floating);
    expect(0, vm.call(floating, "isAttachedToWindow", "()Z"));
    refused("not attached to window manager", () -> vm.call(manager, "removeView", "(" + VIEW + ")V", floating));

    // The views' parents end at the window's root, which is no view.
    Object parent = vm.call(content, "getParent", "()Landroid/view/ViewParent;");
    while (vm.isInstance(parent, VIEW)) parent = vm.call(parent, "getParent", "()Landroid/view/ViewParent;");
    expect(true, vm.isInstance(parent, "Landroid/view/ViewParent;"));

    Object insets = vm.call(content, "getRootWindowInsets", "()" + INSETS);
    List<String> bars = new ArrayList<>();
    for (Object r : (List<?>) vm.call(insets, "getBoundingRects", "(I)Ljava/util/List;", 3)) bars.add(java.util.Arrays.toString(Rects.get((Obj) r)));
    expect(List.of("[0, 0, 822, 48]", "[0, 1734, 822, 1782]"), bars);
  }

  /** Bars hidden before the window is on the screen stay hidden there, as an intro screen does it in onCreate. */
  private static void hiddenBars() {
    for (boolean hide : new boolean[]{false, true}) {
      Obj dialog = vm.construct("Landroid/app/Dialog;", "(Landroid/content/Context;I)V", activity, 16974382 /* Theme_Material_NoActionBar */);
      Object window = vm.call(dialog, "getWindow", "()Landroid/view/Window;");
      Obj content = text("intro");
      vm.call(dialog, "setContentView", "(" + VIEW + ")V", content);
      if (hide) vm.call(vm.call(window, "getInsetsController", "()Landroid/view/WindowInsetsController;"), "hide", "(I)V", 7);
      vm.call(dialog, "show", "()V");
      frame();
      Object insets = vm.call(content, "getRootWindowInsets", "()" + INSETS);
      expect(hide ? 0 : 48, Insets.type((Obj) insets, 1)[1]);
      expect(hide ? 0 : 1, vm.call(insets, "isVisible", "(I)Z", 1));
      vm.call(dialog, "dismiss", "()V");
      frame();
    }
  }

  private static void hover() {
    List<Integer> seen = new ArrayList<>();
    Obj target = text("target"), listener = new Obj("Landroid/view/View$OnHoverListener;");
    listener.data = new Dynamic.Target() {
      public boolean matches(String key) { return key.startsWith("onHover("); }
      public Object call(Vm vm, String key, Object[] words) { seen.add((int) vm.call(words[2], "getActionMasked", "()I")); return 1; }
    };
    vm.call(target, "setOnHoverListener", "(Landroid/view/View$OnHoverListener;)V", listener);
    vm.call(activity, "setContentView", "(" + VIEW + ")V", target);
    frame();
    vm.framework.windows.hover(400, 800);
    vm.framework.windows.hover(410, 800);
    expect(List.of(9, 7, 7), seen); // enter, move, move
  }

  private static void keys() {
    Obj state = vm.construct(KeyTracking.TYPE);
    Object me = new Object();
    Obj down = vm.construct("Landroid/view/KeyEvent;", "(II)V", 0, 4), up = vm.construct("Landroid/view/KeyEvent;", "(II)V", 1, 4);
    String start = "(Landroid/view/KeyEvent;Ljava/lang/Object;)V", one = "(Landroid/view/KeyEvent;)";
    vm.call(state, "startTracking", start, down, me);
    expect(1, vm.call(state, "isTracking", one + "Z", down));
    vm.call(state, "handleUpEvent", one + "V", up);
    expect(1, vm.call(up, "isTracking", "()Z"));
    expect(0, vm.call(up, "isCanceled", "()Z"));
    expect(0, vm.call(state, "isTracking", one + "Z", down));
    refused("down event", () -> vm.call(state, "startTracking", start, up, me));
    Obj late = vm.construct("Landroid/view/KeyEvent;", "(II)V", 1, 4);
    vm.call(state, "startTracking", start, down, me);
    vm.call(state, "performedLongPress", one + "V", down);
    vm.call(state, "handleUpEvent", one + "V", late);
    expect(1, vm.call(late, "isCanceled", "()Z"));
  }

  /** The listeners an app extends to handle only some gestures decline the rest. */
  private static void gestures() {
    Obj simple = vm.construct("Landroid/view/GestureDetector$SimpleOnGestureListener;"), scale = vm.construct("Landroid/view/ScaleGestureDetector$SimpleOnScaleGestureListener;");
    expect(0, vm.call(simple, "onDown", "(Landroid/view/MotionEvent;)Z", (Object) null));
    expect(1, vm.call(scale, "onScaleBegin", "(Landroid/view/ScaleGestureDetector;)Z", (Object) null));
  }

  private static void keyboards() {
    Object manager = vm.call(activity, "getSystemService", "(Ljava/lang/String;)Ljava/lang/Object;", "input_method");
    List<?> on = (List<?>) vm.call(manager, "getEnabledInputMethodList", "()Ljava/util/List;");
    expect(1, on.size());
    expect("com.android.inputmethod.latin/.LatinIME", vm.call(on.get(0), "getId", "()Ljava/lang/String;"));
    expect("com.android.inputmethod.latin", vm.call(on.get(0), "getPackageName", "()Ljava/lang/String;"));
  }

  /** An app may say in code which languages it speaks. */
  private static void languages() {
    String config = "Landroid/app/LocaleConfig;", list = "Landroid/os/LocaleList;";
    Object manager = vm.call(activity, "getSystemService", "(Ljava/lang/String;)Ljava/lang/Object;", "locale");
    expect(null, vm.call(manager, "getOverrideLocaleConfig", "()" + config));
    Object said = vm.construct(config, "(" + list + ")V", vm.callStatic(list, "forLanguageTags", "(Ljava/lang/String;)" + list, "de,pt-BR"));
    vm.call(manager, "setOverrideLocaleConfig", "(" + config + ")V", said);
    Object read = vm.call(manager, "getOverrideLocaleConfig", "()" + config);
    expect("de,pt-BR", vm.call(vm.call(read, "getSupportedLocales", "()" + list), "toLanguageTags", "()Ljava/lang/String;"));
    expect(0, vm.call(read, "getStatus", "()I"));
    expect(1, vm.call(vm.construct(config, "(Landroid/content/Context;)V", activity), "getStatus", "()I")); // its manifest names none
  }

  public static void main(String[] args) throws Exception {
    vm = new Vm(List.of(), "fixture");
    vm.framework.launch("Landroid/app/Activity;");
    activity = vm.framework.stack.element().activity;
    windows();
    hiddenBars();
    hover();
    keys();
    gestures();
    keyboards();
    languages();
    System.out.println("windows, hover, keys and keyboards checks passed");
  }
}
