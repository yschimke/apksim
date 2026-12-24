package dev.apksim.plugin;

import android.app.Activity;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** The display that a plugin added ({@link PluginContext#addDisplay}). Main thread. */
public interface AddedDisplay extends AppDisplay {
  /** The app's activities there, the top one first. */
  List<Activity> activities();

  /** What {@code nodes} answers for the device's own display; empty when nothing is there. */
  String nodes();

  /** Writes a PNG of what is there. False when nothing is. */
  boolean screenshot(Path png) throws IOException;

  /** The display goes: its activities finish and the app hears that the virtual device is gone. */
  void remove();
}
