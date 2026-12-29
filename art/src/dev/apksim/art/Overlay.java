package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.util.ArrayList;
import java.util.List;

/** ViewOverlay and ViewGroupOverlay: drawables and views painted above a view without being laid out in it. */
final class Overlay implements Hosts.Peer {
  private final Vm vm;
  private Widget host;
  private final List<Obj> drawables = new ArrayList<>();
  private final List<Widget> views = new ArrayList<>();
  Overlay(Vm vm, Obj peer) { this.vm = vm; }

  static Obj make(Vm vm, Widget host) {
    Obj peer = vm.allocate(host instanceof Group ? "Landroid/view/ViewGroupOverlay;" : "Landroid/view/ViewOverlay;");
    Overlay o = new Overlay(vm, peer);
    o.host = host;
    peer.data = o;
    return peer;
  }
  @Hosts.Sig("(Landroid/graphics/drawable/Drawable;)") void add(Obj d) {
    if (drawables.contains(d)) return;
    drawables.add(d);
    vm.call(d, "setCallback", "(Landroid/graphics/drawable/Drawable$Callback;)V", host.peer);
    host.invalidate();
  }
  @Hosts.Sig("(Landroid/graphics/drawable/Drawable;)") void remove(Obj d) { if (drawables.remove(d)) host.invalidate(); }
  @Hosts.Sig("(Landroid/view/View;)") void add(View v) {
    Widget w = (Widget) v;
    if (w.parent instanceof Group old) {
      int[] here = new int[2], there = new int[2];
      host.getLocationInWindow(here);
      old.getLocationInWindow(there);
      old.removeView(w);
      w.offsetLeftAndRight(there[0] - here[0]);
      w.offsetTopAndBottom(there[1] - here[1]);
    }
    if (!views.contains(w)) views.add(w);
    host.invalidate();
  }
  @Hosts.Sig("(Landroid/view/View;)") void remove(View v) { if (views.remove(v)) host.invalidate(); }
  void clear() { drawables.clear(); views.clear(); host.invalidate(); }

  void draw(Obj canvas) {
    GuestCanvas c = (GuestCanvas) canvas.data;
    for (Obj d : List.copyOf(drawables)) Drawing.draw(vm, d, c);
    for (Widget w : List.copyOf(views)) Drawing.child(w, c);
  }
}
