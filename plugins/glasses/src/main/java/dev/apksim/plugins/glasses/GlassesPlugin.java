package dev.apksim.plugins.glasses;

import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.PluginContext;
import java.util.Locale;

/**
 * Opt-in Android XR AI Glasses plugin ({@code --plugin glasses}).
 *
 * <p>Registers projected-glasses system feature, simulates temple touchpad gestures, optical
 * display state, and audio/camera link status via {@code glasses} control commands.
 */
public final class GlassesPlugin implements ApksimPlugin {
  private volatile boolean connected = true;
  private volatile boolean displayOn = true;
  private volatile String visualMode = "HUD"; // HUD | AMBIENT | OFF
  private volatile int batteryPercent = 90;
  private volatile String lastGesture = "none";
  private volatile int gestureCount;

  @Override
  public String id() {
    return "glasses";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    ctx.addSystemFeature("android.software.xr.api.projected", 1);
    ctx.addCommand("glasses", this::handleCommand);
  }

  @Override
  public void onReset() {
    connected = true;
    displayOn = true;
    visualMode = "HUD";
    lastGesture = "none";
    gestureCount = 0;
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      return String.format(
          Locale.ROOT,
          "glasses connected=%s display=%s mode=%s battery=%d%% lastGesture=%s gestures=%d",
          connected, displayOn, visualMode, batteryPercent, lastGesture, gestureCount);
    }
    return switch (a[1]) {
      case "connect" -> {
        connected = true;
        yield "ok connected=true";
      }
      case "disconnect" -> {
        connected = false;
        displayOn = false;
        yield "ok connected=false";
      }
      case "mode" -> {
        if (a.length < 3) yield "error: usage: glasses mode HUD|AMBIENT|OFF";
        visualMode = a[2].toUpperCase(Locale.ROOT);
        displayOn = !"OFF".equals(visualMode);
        yield "ok mode=" + visualMode;
      }
      case "gesture" -> {
        if (a.length < 3) yield "error: usage: glasses gesture tap|swipe-forward|swipe-back|long-press";
        lastGesture = a[2];
        gestureCount++;
        yield "ok gesture=" + lastGesture;
      }
      case "battery" -> {
        if (a.length < 3) yield "error: usage: glasses battery 0..100";
        batteryPercent = Math.max(0, Math.min(100, Integer.parseInt(a[2])));
        yield "ok battery=" + batteryPercent;
      }
      default -> "error: usage: glasses status|connect|disconnect|mode HUD|AMBIENT|OFF|gesture NAME|battery PCT";
    };
  }
}
