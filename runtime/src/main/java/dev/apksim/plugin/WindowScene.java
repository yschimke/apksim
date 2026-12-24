package dev.apksim.plugin;

import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.View;
import java.util.List;

/**
 * Where the app's windows are when they do not simply lie on the screen: on panels in a headset's room, say. It says which
 * windows there are and which panel each is on; drawing, touches, focus and `nodes` go through the panels.
 * Main thread only. While {@link #active} is false, windows are as on any device.
 */
public interface WindowScene {
  /** Whether it places the windows now. */
  boolean active();

  /** Whether it looks other than when it was last drawn. Asked in every turn of the loop, so it must be cheap. */
  boolean changed();

  /** The app's root views as they are drawn, the lowest first: those given, with the scene's own added or left out. Asked often. */
  List<View> windows(List<View> windows);

  /** The panel that window is on; null when it is on none, and then it is not drawn. */
  Panel panel(View window);

  /** Draws what is behind the panels. Called for each frame, also while not active; returns {@link #active}. */
  boolean drawBackground(Canvas canvas, int width, int height);

  /** The pointer, a {@code MotionEvent} action at a place on the screen; {@code on} is the panel it went down on, or null. */
  default void pointer(int action, float x, float y, Panel on) {}

  /** The app starts an activity of its own with those options, which it creates next. */
  default void starting(String activity, Bundle options) {}

  /** A flat surface with windows on it, whose coordinates are its pixels. The same object as long as nothing moved. */
  interface Panel {
    /** The window that is the panel and fills it. Others, a dialog or a menu, are on it at their own places. */
    View root();

    /** A point on the screen as a place on the panel. */
    float[] toPanel(float x, float y);

    /** Makes a rectangle on the panel the one on the screen that it is seen within. */
    void toScreen(Rect bounds);

    /** Makes the canvas, whose state the caller restores, the panel's, to draw that window on. */
    void enter(Canvas canvas, View window);
  }
}
