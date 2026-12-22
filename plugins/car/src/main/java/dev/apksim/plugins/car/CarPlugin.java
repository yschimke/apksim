package dev.apksim.plugins.car;

import android.app.Application;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.PluginContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Opt-in Android Auto / Car App Library plugin ({@code --plugin car}).
 *
 * <p>Registers {@code android.hardware.type.automotive}, discovers {@code androidx.car.app.CarAppService}
 * declarations, simulates vehicle driving state and hardware telemetry (speed, gear, EV battery),
 * and exposes {@code car} control commands.
 */
public final class CarPlugin implements ApksimPlugin {
  public static final String ACTION_CAR_APP = "androidx.car.app.CarAppService";

  private PluginContext ctx;
  private volatile String drivingState = "PARKED"; // PARKED | IDLING | MOVING
  private volatile float speedMps;
  private volatile String gear = "P"; // P | R | N | D
  private volatile int batteryPercent = 82;
  private volatile boolean nightMode;

  @Override
  public String id() {
    return "car";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    this.ctx = ctx;
    ctx.addSystemFeature("android.hardware.type.automotive", 0);
    ctx.addCommand("car", this::handleCommand);
  }

  @Override
  public void onReset() {
    drivingState = "PARKED";
    speedMps = 0f;
    gear = "P";
    batteryPercent = 82;
    nightMode = false;
  }

  private List<String> discoverCarServices() {
    Application app = ctx != null ? ctx.application() : null;
    if (app == null) return List.of();
    PackageManager pm = app.getPackageManager();
    List<ResolveInfo> list = pm.queryIntentServices(new Intent(ACTION_CAR_APP).setPackage(app.getPackageName()), 0);
    List<String> out = new ArrayList<>();
    if (list != null) {
      for (ResolveInfo ri : list) {
        if (ri.serviceInfo != null) out.add(ri.serviceInfo.packageName + "/" + ri.serviceInfo.name);
      }
    }
    return out;
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      return String.format(
          Locale.ROOT,
          "car state=%s gear=%s speed=%.1fmps battery=%d%% night=%s services=%d",
          drivingState, gear, speedMps, batteryPercent, nightMode, discoverCarServices().size());
    }
    return switch (a[1]) {
      case "list" -> {
        List<String> svcs = discoverCarServices();
        yield svcs.isEmpty() ? "car services: none" : "car services: " + String.join(" ", svcs);
      }
      case "drive" -> {
        if (a.length < 3) yield "error: usage: car drive PARKED|IDLING|MOVING [SPEED_MPS]";
        drivingState = a[2].toUpperCase(Locale.ROOT);
        if ("PARKED".equals(drivingState)) {
          gear = "P";
          speedMps = 0f;
        } else if ("MOVING".equals(drivingState)) {
          gear = "D";
          speedMps = a.length >= 4 ? Float.parseFloat(a[3]) : 15.0f;
        } else {
          gear = "D";
          speedMps = 0f;
        }
        yield String.format(Locale.ROOT, "ok state=%s gear=%s speed=%.1f", drivingState, gear, speedMps);
      }
      case "gear" -> {
        if (a.length < 3) yield "error: usage: car gear P|R|N|D";
        gear = a[2].toUpperCase(Locale.ROOT);
        yield "ok gear=" + gear;
      }
      case "battery" -> {
        if (a.length < 3) yield "error: usage: car battery 0..100";
        batteryPercent = Math.max(0, Math.min(100, Integer.parseInt(a[2])));
        yield "ok battery=" + batteryPercent;
      }
      case "night" -> {
        nightMode = a.length < 3 || "on".equalsIgnoreCase(a[2]);
        yield "ok night=" + nightMode;
      }
      default -> "error: usage: car status|list|drive PARKED|IDLING|MOVING [SPEED]|gear P|R|N|D|battery PCT|night on|off";
    };
  }
}
