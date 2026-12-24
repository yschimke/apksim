package dev.apksim.plugin;

import java.util.Set;

/**
 * A display that a plugin adds ({@link PluginContext#addDisplay}): a virtual device with one display, which is no touch
 * screen and has a D-pad.
 *
 * @param deviceName the virtual device's name
 * @param displayName the display's
 * @param width in pixels, as {@code height}
 * @param categories the display's, which an activity may require
 */
public record DisplaySpec(String deviceName, String displayName, int width, int height, int densityDpi, Set<String> categories) {}
