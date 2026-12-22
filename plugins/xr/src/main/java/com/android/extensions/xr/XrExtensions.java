package com.android.extensions.xr;

/**
 * Minimal {@code <uses-library>} stand-in for Android XR {@code XrExtensions}, exposed to APK DEX
 * code via {@code appPackages=com.android.extensions.xr.} when {@code --plugin xr} is active.
 */
public final class XrExtensions {
  public static final int CAPABILITY_SPATIAL_UI = 1;
  public static final int CAPABILITY_3D_CONTENT = 2;
  public static final int CAPABILITY_PASSTHROUGH_CONTROL = 4;
  public static final int CAPABILITY_APP_ENVIRONMENT = 8;
  public static final int CAPABILITY_SPATIAL_AUDIO = 16;

  private static volatile boolean fullSpace;
  private static volatile float passthroughOpacity = 1.0f;
  private static volatile int capabilities =
      CAPABILITY_SPATIAL_UI | CAPABILITY_3D_CONTENT | CAPABILITY_PASSTHROUGH_CONTROL
          | CAPABILITY_APP_ENVIRONMENT | CAPABILITY_SPATIAL_AUDIO;

  public int getApiVersion() {
    return 1;
  }

  public boolean isFullSpace() {
    return fullSpace;
  }

  public void requestFullSpaceMode(boolean enable) {
    fullSpace = enable;
  }

  public float getPassthroughOpacity() {
    return passthroughOpacity;
  }

  public void setPassthroughOpacity(float opacity) {
    passthroughOpacity = Math.max(0f, Math.min(1f, opacity));
  }

  public int getSpatialCapabilities() {
    return capabilities;
  }

  public static void setState(boolean full, float passthrough, int caps) {
    fullSpace = full;
    passthroughOpacity = passthrough;
    capabilities = caps;
  }
}
