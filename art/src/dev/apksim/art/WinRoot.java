package dev.apksim.art;

import dev.apksim.art.Vm.Obj;

/** android.view.ViewRootImpl as an app sees it: the parent of a window's root view, and nobody's child. */
final class WinRoot implements Hosts.Attached {
  static final String TYPE = "Landroid/view/ViewRootImpl;";
  private final Win win;
  private final Obj peer;

  WinRoot(Win win) {
    this.win = win;
    peer = win.vm.allocate(TYPE);
    peer.data = this;
  }
  @Override public Obj peer() { return peer; }

  Obj getParent() { return null; }
  Obj getParentForAccessibility() { return null; }
  void requestLayout() { win.requestLayout(); }
  boolean isLayoutRequested() { return win.layoutRequested; }
  void requestFitSystemWindows() { win.insetsDirty = true; win.fw.invalidate(); }
  void onDescendantInvalidated(View child, View target) { win.fw.invalidate(); }
  void invalidateChild(View child, Obj rect) { win.fw.invalidate(); }
  Obj invalidateChildInParent(int[] at, Obj rect) { win.fw.invalidate(); return null; }
  void requestChildFocus(View child, View focused) { win.fw.invalidate(); }
  void clearChildFocus(View child) { win.fw.invalidate(); }
  void focusableViewAvailable(View v) {}
  void childDrawableStateChanged(View v) {}
  void recomputeViewAttributes(View v) { win.systemUi(); }
  void requestTransparentRegion(View v) {} // surfaces are drawn in place, without a hole in the window
  void requestDisallowInterceptTouchEvent(boolean v) {} // nothing above the window intercepts
  boolean requestChildRectangleOnScreen(View child, Obj rect, boolean immediate) { return false; }
  View focusSearch(View from, int direction) { return win.nearest(win.root, from, direction); }
  View keyboardNavigationClusterSearch(View from, int direction) { return null; }
  void bringChildToFront(View v) {}
  boolean getChildVisibleRect(View child, Obj rect, Obj offset) {
    return (int) win.vm.call(rect, "intersect", "(IIII)Z", 0, 0, win.width, win.height) != 0;
  }
  boolean showContextMenuForChild(View v) { return false; }
  boolean showContextMenuForChild(View v, float x, float y) { return false; }
  Obj startActionModeForChild(View v, Obj callback) { return null; }
  Obj startActionModeForChild(View v, Obj callback, int type) { return null; } // the window's own callback answers next
  void childHasTransientStateChanged(View v, boolean on) {}
  // Accessibility events go to services, and none is connected.
  boolean requestSendAccessibilityEvent(View child, Obj event) { return false; }
  void notifySubtreeAccessibilityStateChanged(View child, View source, int type) {}
  boolean canResolveLayoutDirection() { return true; }
  boolean isLayoutDirectionResolved() { return true; }
  int getLayoutDirection() { return win.fw.rtl() ? 1 : 0; }
  boolean canResolveTextDirection() { return true; }
  boolean isTextDirectionResolved() { return true; }
  int getTextDirection() { return 1; }
  boolean canResolveTextAlignment() { return true; }
  boolean isTextAlignmentResolved() { return true; }
  int getTextAlignment() { return 1; }
  boolean onStartNestedScroll(View child, View target, int axes) { return false; }
  void onNestedScrollAccepted(View child, View target, int axes) {}
  void onStopNestedScroll(View target) {}
  void onNestedScroll(View target, int dx, int dy, int ux, int uy) {}
  void onNestedPreScroll(View target, int dx, int dy, int[] consumed) {}
  boolean onNestedFling(View target, float vx, float vy, boolean consumed) { return false; }
  boolean onNestedPreFling(View target, float vx, float vy) { return false; }
  boolean onNestedPrePerformAccessibilityAction(View target, int action, Obj args) { return false; }
}
