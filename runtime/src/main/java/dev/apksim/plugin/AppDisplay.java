package dev.apksim.plugin;

import android.view.InputDevice;
import android.view.MotionEvent;
import java.util.Map;

/**
 * A display that the app's activities are on: the device's own ({@link PluginContext#deviceDisplay}), or one that a plugin
 * added. What arrives here goes to the window that has the keys; for touches there are apksim's own commands. Main thread.
 */
public interface AppDisplay {
  /** {@code Display.getDisplayId()}. */
  int id();

  /**
   * An input device beside the device's own, made at its first use and known by its name after that.
   *
   * @param ranges the axes it reports, each with its maximum; they start at 0
   * @param rangeSource the source those are of
   */
  InputDevice inputDevice(String name, int sources, int rangeSource, Map<Integer, Float> ranges);

  /** An event of such a device that is no touch, at its place on the device. False: no window has the keys. The caller recycles it. */
  boolean motion(MotionEvent e, InputDevice from);

  /** A key pressed and released on such a device, or on the virtual keyboard for null. False: no window has the keys. */
  boolean key(int code, InputDevice from);

  /** Back, as the device's own. False: no window has the keys. */
  boolean back();
}
