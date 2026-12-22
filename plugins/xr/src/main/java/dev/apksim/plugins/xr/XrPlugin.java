package dev.apksim.plugins.xr;

import com.android.extensions.xr.XrExtensions;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.PluginContext;
import java.util.Locale;

/**
 * Opt-in Android XR Spatial plugin ({@code --plugin xr}).
 *
 * <p>Registers {@code android.software.xr.api.spatial} and {@code android.software.xr.api.openxr}
 * features, exposes {@link XrExtensions} to APK code via {@code appPackages}, and simulates Home/Full
 * space, passthrough opacity, capabilities, and head pose via {@code xr} control commands.
 */
public final class XrPlugin implements ApksimPlugin {
  private volatile boolean fullSpace;
  private volatile float passthrough = 1.0f;
  private volatile int capabilities = 31;
  private volatile float headX;
  private volatile float headY = 1.6f;
  private volatile float headZ;
  private volatile float yaw;
  private volatile float pitch;

  @Override
  public String id() {
    return "xr";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    ctx.addSystemFeature("android.software.xr.api.spatial", 1);
    ctx.addSystemFeature("android.software.xr.api.openxr", 1);
    XrExtensions.setState(fullSpace, passthrough, capabilities);
    ctx.addCommand("xr", this::handleCommand);
  }

  @Override
  public void onReset() {
    fullSpace = false;
    passthrough = 1.0f;
    capabilities = 31;
    headX = 0f;
    headY = 1.6f;
    headZ = 0f;
    yaw = 0f;
    pitch = 0f;
    XrExtensions.setState(fullSpace, passthrough, capabilities);
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      return String.format(
          Locale.ROOT,
          "xr space=%s passthrough=%.2f caps=%d pose=%.2f,%.2f,%.2f yaw=%.1f pitch=%.1f",
          fullSpace ? "FULL" : "HOME", passthrough, capabilities, headX, headY, headZ, yaw, pitch);
    }
    return switch (a[1]) {
      case "space" -> {
        if (a.length < 3) yield "error: usage: xr space home|full";
        fullSpace = "full".equalsIgnoreCase(a[2]);
        XrExtensions.setState(fullSpace, passthrough, capabilities);
        yield "ok space=" + (fullSpace ? "FULL" : "HOME");
      }
      case "passthrough" -> {
        if (a.length < 3) yield "error: usage: xr passthrough 0.0..1.0";
        passthrough = Math.max(0f, Math.min(1f, Float.parseFloat(a[2])));
        XrExtensions.setState(fullSpace, passthrough, capabilities);
        yield String.format(Locale.ROOT, "ok passthrough=%.2f", passthrough);
      }
      case "capabilities" -> {
        if (a.length < 3) yield "error: usage: xr capabilities BITMASK";
        capabilities = Integer.parseInt(a[2]);
        XrExtensions.setState(fullSpace, passthrough, capabilities);
        yield "ok caps=" + capabilities;
      }
      case "pose" -> {
        if (a.length < 5) yield "error: usage: xr pose X Y Z [YAW] [PITCH]";
        headX = Float.parseFloat(a[2]);
        headY = Float.parseFloat(a[3]);
        headZ = Float.parseFloat(a[4]);
        if (a.length >= 6) yaw = Float.parseFloat(a[5]);
        if (a.length >= 7) pitch = Float.parseFloat(a[6]);
        yield String.format(Locale.ROOT, "ok pose=%.2f,%.2f,%.2f", headX, headY, headZ);
      }
      default -> "error: usage: xr status|space home|full|passthrough 0..1|capabilities MASK|pose X Y Z [YAW] [PITCH]";
    };
  }
}
