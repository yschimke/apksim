package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.nio.file.Path;

/** One frame per refresh of the display however often the app asks, and none for a value set to what it already is. */
public final class FramePacingTest {
  private static final String DRAWABLES = "Landroid/graphics/drawable/", DRAWABLE = DRAWABLES + "Drawable;", CONTEXT = "Landroid/content/Context;";
  private static long now = 5000;

  private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

  private static void pacing(Framework app) {
    app.turn();
    now += 500;
    int before = app.frames();
    app.invalidate();
    check(app.nextDelay() == 0, "a frame after a pause is due at once, not in " + app.nextDelay() + " ms");
    app.turn();
    check(app.frames() == before + 1, "the frame after a pause was not drawn");
    // What a view does that changes something of its own in every draw.
    long end = now + 1000;
    int turns = 0;
    while (now < end) {
      app.invalidate();
      int drawn = app.frames();
      app.turn();
      if (app.frames() == drawn) {
        long wait = app.nextDelay();
        check(wait > 0 && wait <= 17, "waits " + wait + " ms for the next frame");
        now += wait;
      }
      check(++turns < 1000, "the loop spins");
    }
    int shown = app.frames() - before;
    check(shown >= 59 && shown <= 62, shown + " frames in a second");
    // A command's answer includes its effect, so its turn draws at once.
    app.invalidate();
    int drawn = app.frames();
    app.tick();
    app.invalidate();
    app.tick();
    check(app.frames() == drawn + 2, "a command waited for the display");
    check(!app.dirty && app.nextDelay() > 17, "an unchanged screen is drawn again");
  }

  /** Setting the value a second time must not ask for a frame, and a new value must. */
  private static void once(Framework app, Obj target, String name, String type, Object value, Object other) {
    Vm vm = app.vm;
    vm.call(target, name, type, value);
    app.dirty = false;
    vm.call(target, name, type, value);
    check(!app.dirty, target.type + name + " redraws for the value it has");
    vm.call(target, name, type, other);
    check(app.dirty, target.type + name + " does not redraw for a new value");
  }

  private static void unchanged(Framework app) {
    Vm vm = app.vm;
    Obj color = vm.construct(DRAWABLES + "ColorDrawable;", "(I)V", 0xff336699);
    once(app, color, "setColor", "(I)V", 0xff112233, 0xff445566);
    once(app, color, "setAlpha", "(I)V", 0, 255);
    // The color set anew also undoes the alpha, although the base color is the same.
    vm.call(color, "setAlpha", "(I)V", 10);
    app.dirty = false;
    vm.call(color, "setColor", "(I)V", 0xff445566);
    check(app.dirty && (int) vm.call(color, "getColor", "()I") == 0xff445566, "setColor after setAlpha");
    Obj rotate = vm.construct(DRAWABLES + "RotateDrawable;");
    once(app, rotate, "setToDegrees", "(F)V", Gfx.bits(90), Gfx.bits(180));
    once(app, rotate, "setPivotXRelative", "(Z)V", 0, 1);
    Obj context = vm.construct("Landroid/view/ContextThemeWrapper;", "(" + CONTEXT + "I)V", vm.allocate(CONTEXT), 0x01030237); // Theme.Material.Light
    Obj image = vm.construct("Landroid/widget/ImageView;", "(" + CONTEXT + ")V", context);
    once(app, image, "setBackgroundColor", "(I)V", 0xff112233, 0xff445566);
    once(app, image, "setImageAlpha", "(I)V", 40, 41);
    once(app, image, "setCropToPadding", "(Z)V", 1, 0);
    once(app, image, "setClipToOutline", "(Z)V", 1, 0);
    once(app, image, "setPivotX", "(F)V", Gfx.bits(3), Gfx.bits(4));
    once(app, image, "setLeft", "(I)V", 3, 4);
    Obj a = vm.construct("Landroid/graphics/Matrix;"), b = vm.construct("Landroid/graphics/Matrix;");
    vm.call(b, "setTranslate", "(FF)V", Gfx.bits(5), Gfx.bits(6));
    once(app, image, "setImageMatrix", "(Landroid/graphics/Matrix;)V", a, b);
    String rect = "Landroid/graphics/Rect;";
    once(app, image, "setClipBounds", "(" + rect + ")V", vm.construct(rect, "(IIII)V", 0, 0, 5, 5), vm.construct(rect, "(IIII)V", 0, 0, 5, 6));
    Obj text = vm.construct("Landroid/widget/TextView;", "(" + CONTEXT + ")V", context);
    once(app, text, "setHighlightColor", "(I)V", 1, 2);
    once(app, text, "setCursorVisible", "(Z)V", 0, 1);
    Obj frame = vm.construct("Landroid/widget/FrameLayout;", "(" + CONTEXT + ")V", context);
    once(app, frame, "setClipChildren", "(Z)V", 0, 1);
    once(app, frame, "setClipToPadding", "(Z)V", 0, 1);
  }

  public static void main(String[] args) throws Exception {
    Path file = Path.of("testapks/graphics-fixture/graphics-fixture.apk");
    var apk = Apk.read(file);
    Vm vm = new Vm(apk.files(), apk.manifest().packageName());
    vm.resources.configure(file, "en-US");
    vm.framework.manifest = apk.manifest();
    vm.framework.clock = () -> now;
    vm.framework.launch("Landroid/app/Activity;");
    pacing(vm.framework);
    unchanged(vm.framework);
    System.out.println("frame pacing checks passed");
  }
}
