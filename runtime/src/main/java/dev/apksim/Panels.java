package dev.apksim;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import dev.apksim.plugin.WindowScene;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Function;

/** The windows on the panels of a plugin's {@link WindowScene}. Callers ask Plugins.ACTIVE first. */
final class Panels {
  private Panels() {}

  static boolean active() {
    WindowScene s = Plugins.scene();
    return s != null && s.active();
  }

  static boolean changed() {
    WindowScene s = Plugins.scene();
    return s != null && s.changed();
  }

  static List<View> windows(List<View> windows) {
    WindowScene s = Plugins.scene();
    return s == null ? windows : new ArrayList<>(s.windows(windows));
  }

  static void starting(String activity, Bundle options) {
    WindowScene s = Plugins.scene();
    if (s != null) s.starting(activity, options);
  }

  private static WindowScene.Panel of(View window) {
    WindowScene s = Plugins.scene();
    return s == null || window == null || !s.active() ? null : s.panel(window);
  }

  /** Whether a window is itself a panel, which it fills. */
  static boolean fills(View window) {
    WindowScene.Panel p = of(window);
    return p != null && p.root() == window;
  }

  /** Whether a window is a panel other than the front activity's own: a view the app put in the scene. */
  static boolean embedded(View window) {
    Activity front = Host.front();
    return front != null && fills(window) && window != front.getWindow().peekDecorView();
  }

  /** The windows of each panel, in their order; null when no scene places them. */
  static Collection<List<View>> byPanel(List<View> windows) {
    if (!active()) return null;
    IdentityHashMap<View, List<View>> of = new IdentityHashMap<>();
    List<List<View>> out = new ArrayList<>();
    for (View w : windows) {
      WindowScene.Panel p = of(w);
      if (p == null) continue;
      of.computeIfAbsent(p.root(), k -> {
        List<View> on = new ArrayList<>();
        out.add(on);
        return on;
      }).add(w);
    }
    return out;
  }

  /** Another scene, or none: a gesture's panel was the old one's, and the picture is drawn again without it. */
  static void replaced() {
    touched = null;
    if (Host.front() != null) for (View w : Host.rootViews()) w.invalidate();
  }

  /** The panel that a gesture went down on, whose coordinates its events have; null for none. */
  private static WindowScene.Panel touched;

  /** A gesture goes down there. {@code place} says where on its panel a window is. */
  static void down(List<View> windows, Function<View, int[]> place, float x, float y) {
    touched = at(windows, place, x, y);
  }

  /** Whether the gesture went down beside the panels, on no window. */
  static boolean beside() {
    return touched == null && active();
  }

  /** The pointer moved, for the scene. */
  static void pointer(int action, float x, float y) {
    WindowScene s = Plugins.scene();
    if (s != null) s.pointer(action, x, y, touched);
  }

  /** A point on the screen as a place on the panel the gesture went down on. */
  static float[] onTouched(float x, float y) {
    return touched == null ? new float[] {x, y} : touched.toPanel(x, y);
  }

  /** The windows on the panel the gesture went down on; all of them when no scene places them. */
  static List<View> touched(List<View> windows) {
    WindowScene.Panel panel = touched;
    if (panel == null) return windows;
    List<View> out = new ArrayList<>();
    for (View w : windows) {
      WindowScene.Panel p = of(w);
      if (p != null && p.root() == panel.root()) out.add(w);
    }
    return out;
  }

  /**
   * The panel under a point on the screen: that of the topmost window there, a panel's own or one on it (a menu may
   * reach over its edge); null beside them.
   */
  private static WindowScene.Panel at(List<View> windows, Function<View, int[]> place, float x, float y) {
    for (int i = windows.size() - 1; i >= 0; i--) {
      View w = windows.get(i);
      WindowScene.Panel p = w.getVisibility() == View.VISIBLE ? of(w) : null;
      if (p == null) continue;
      float[] at = p.toPanel(x, y);
      int[] from = place.apply(w);
      if (at[0] >= from[0] && at[1] >= from[1] && at[0] < from[0] + w.getWidth() && at[1] < from[1] + w.getHeight()) return p;
    }
    return null;
  }

  /** A node's bounds, from its place on its panel to that on the screen. */
  static void toScreen(View window, AccessibilityNodeInfo info) {
    WindowScene.Panel p = of(window);
    if (p == null) return;
    Rect r = new Rect();
    info.getBoundsInScreen(r);
    p.toScreen(r);
    info.setBoundsInScreen(r);
  }
}
