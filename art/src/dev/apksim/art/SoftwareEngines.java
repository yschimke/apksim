package dev.apksim.art;

import java.util.*;

/**
 * This device has no GPU. A UI engine that brings its own renderer has a documented switch for such a device, and
 * needs it because it treats a missing GPU as fatal. Flutter's is `flutter run --enable-software-rendering`, which
 * its tool passes on for the engine's initialization. The engine then draws with Skia into the window's buffers.
 */
final class SoftwareEngines {
  private static final String FLUTTER = "Lio/flutter/embedding/engine/FlutterJNI;";

  /** The words of a native call, with the switches for a device without a GPU when it initializes such an engine. */
  static Object[] words(String owner, String key, Object[] words) {
    if (!owner.equals(FLUTTER) || !key.startsWith("nativeInit(Landroid/content/Context;[Ljava/lang/String;")) return words;
    if (!(words[1] instanceof Object[] given)) return words;
    List<Object> all = new ArrayList<>();
    for (Object o : given) if (!String.valueOf(o).startsWith("--enable-impeller") && !String.valueOf(o).startsWith("--impeller-backend")) all.add(o);
    // Impeller, the other renderer, has no software backend.
    all.add("--enable-impeller=false");
    if (!all.contains("--enable-software-rendering")) all.add("--enable-software-rendering");
    Object[] copy = words.clone();
    copy[1] = all.toArray(new String[0]);
    return copy;
  }
}
