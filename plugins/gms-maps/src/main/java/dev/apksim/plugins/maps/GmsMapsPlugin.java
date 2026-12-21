package dev.apksim.plugins.maps;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.location.Location;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.PluginContext;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Opt-in GMS Maps plugin ({@code --plugin gms-maps}).
 *
 * <p>Provides simulated Google Maps camera, markers, map type, and blue-dot location tracking
 * bridged from core {@code LocationSim}, controlled via {@code maps} commands.
 */
public final class GmsMapsPlugin implements ApksimPlugin {
  public static final String GMS_PACKAGE = "com.google.android.gms";

  private record Marker(String id, double lat, double lon, String title) {}

  private volatile double cameraLat = 37.4220;
  private volatile double cameraLon = -122.0841;
  private volatile float zoom = 14.0f;
  private volatile String mapType = "NORMAL";
  private volatile Location myLocation;
  private final Map<String, Marker> markers = Collections.synchronizedMap(new LinkedHashMap<>());

  @Override
  public String id() {
    return "gms-maps";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    String lat = ctx.options().get("lat");
    String lon = ctx.options().get("lon");
    if (lat != null && lon != null) {
      cameraLat = Double.parseDouble(lat);
      cameraLon = Double.parseDouble(lon);
    }
    String z = ctx.options().get("zoom");
    if (z != null && !z.isEmpty()) zoom = Float.parseFloat(z);

    PackageInfo pkg = new PackageInfo();
    pkg.packageName = GMS_PACKAGE;
    pkg.versionName = "26.48.32";
    pkg.setLongVersionCode(264_832_038L);
    ApplicationInfo ai = new ApplicationInfo();
    ai.packageName = GMS_PACKAGE;
    ai.name = GMS_PACKAGE;
    ai.enabled = true;
    ai.flags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_INSTALLED;
    pkg.applicationInfo = ai;
    ctx.addPackage(pkg, List.of(), List.of());

    ctx.addLocationObserver(loc -> myLocation = loc);
    ctx.addCommand("maps", this::handleCommand);
  }

  @Override
  public void onReset() {
    markers.clear();
    mapType = "NORMAL";
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      String loc = myLocation == null
          ? "none"
          : String.format(Locale.ROOT, "%.5f,%.5f", myLocation.getLatitude(), myLocation.getLongitude());
      return String.format(
          Locale.ROOT,
          "maps camera=%.5f,%.5f zoom=%.1f type=%s markers=%d myLocation=%s",
          cameraLat, cameraLon, zoom, mapType, markers.size(), loc);
    }
    return switch (a[1]) {
      case "camera" -> {
        if (a.length < 4) yield "error: usage: maps camera LAT LON [ZOOM]";
        cameraLat = Double.parseDouble(a[2]);
        cameraLon = Double.parseDouble(a[3]);
        if (a.length >= 5) zoom = Float.parseFloat(a[4]);
        yield String.format(Locale.ROOT, "ok camera %.5f,%.5f z=%.1f", cameraLat, cameraLon, zoom);
      }
      case "type" -> {
        if (a.length < 3) yield "error: usage: maps type NORMAL|SATELLITE|TERRAIN|HYBRID";
        mapType = a[2].toUpperCase(Locale.ROOT);
        yield "ok type=" + mapType;
      }
      case "add-marker" -> {
        if (a.length < 5) yield "error: usage: maps add-marker ID LAT LON [TITLE]";
        String title = a.length >= 6 ? a[5] : a[2];
        markers.put(a[2], new Marker(a[2], Double.parseDouble(a[3]), Double.parseDouble(a[4]), title));
        yield "ok marker " + a[2];
      }
      case "markers" -> markers.isEmpty() ? "markers: empty" : "markers: " + String.join(" ", markers.keySet());
      case "clear" -> {
        markers.clear();
        yield "ok cleared";
      }
      default -> "error: usage: maps status|camera LAT LON [ZOOM]|type TYPE|add-marker ID LAT LON [TITLE]|markers|clear";
    };
  }
}
