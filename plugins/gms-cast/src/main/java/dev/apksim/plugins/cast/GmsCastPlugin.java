package dev.apksim.plugins.cast;

import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.PluginContext;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Opt-in Google Cast plugin ({@code --plugin gms-cast}).
 *
 * <p>Simulates Cast device discovery, session lifecycle, media playback state, and GMS Cast
 * Binder service binding ({@code com.google.android.gms.cast.service.BIND_CAST_DEVICE_CONTROLLER_SERVICE}).
 */
public final class GmsCastPlugin implements ApksimPlugin {
  public static final String GMS_PACKAGE = "com.google.android.gms";
  public static final String ACTION_BIND =
      "com.google.android.gms.cast.service.BIND_CAST_DEVICE_CONTROLLER_SERVICE";
  public static final ComponentName COMPONENT =
      new ComponentName(GMS_PACKAGE, "com.google.android.gms.cast.service.CastDeviceControllerService");
  private static final String GMS_BROKER_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsServiceBroker";
  private static final String GMS_CALLBACKS_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsCallbacks";
  private static final String CAST_DESCRIPTOR = "com.google.android.gms.cast.internal.ICastDeviceController";
  private static final int TX_GMS_GET_SERVICE = 46;

  private record CastDevice(String id, String name, String model) {}

  private final Map<String, CastDevice> devices = Collections.synchronizedMap(new LinkedHashMap<>());
  private volatile String connectedDeviceId;
  private volatile String playbackState = "IDLE"; // IDLE | PLAYING | PAUSED
  private volatile String mediaUrl = "";
  private volatile double volume = 0.7;

  @Override
  public String id() {
    return "gms-cast";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    devices.put("living-room", new CastDevice("living-room", "Living Room TV", "Chromecast"));
    devices.put("kitchen-hub", new CastDevice("kitchen-hub", "Kitchen Display", "Nest Hub"));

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

    ResolveInfo ri = new ResolveInfo();
    ServiceInfo si = new ServiceInfo();
    si.packageName = GMS_PACKAGE;
    si.name = COMPONENT.getClassName();
    si.exported = true;
    si.enabled = true;
    ri.serviceInfo = si;
    ri.filter = new IntentFilter(ACTION_BIND);
    ctx.addPackage(pkg, List.of(), List.of(ri));

    ctx.addBoundService(
        COMPONENT,
        i -> i != null && (ACTION_BIND.equals(i.getAction()) || COMPONENT.equals(i.getComponent())),
        i -> new CastControllerBinder());
    ctx.addCommand("cast", this::handleCommand);
  }

  @Override
  public void onReset() {
    connectedDeviceId = null;
    playbackState = "IDLE";
    mediaUrl = "";
    volume = 0.7;
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      return String.format(
          Locale.ROOT,
          "cast devices=%d connected=%s state=%s vol=%.2f media=%s",
          devices.size(),
          connectedDeviceId == null ? "none" : connectedDeviceId,
          playbackState,
          volume,
          mediaUrl.isEmpty() ? "none" : mediaUrl);
    }
    return switch (a[1]) {
      case "devices" -> "devices: " + String.join(" ", devices.keySet());
      case "add-device" -> {
        if (a.length < 4) yield "error: usage: cast add-device ID NAME [MODEL]";
        devices.put(a[2], new CastDevice(a[2], a[3], a.length >= 5 ? a[4] : "Chromecast"));
        yield "ok device " + a[2];
      }
      case "connect" -> {
        if (a.length < 3 || !devices.containsKey(a[2])) yield "error: unknown device";
        connectedDeviceId = a[2];
        yield "ok connected " + connectedDeviceId;
      }
      case "disconnect" -> {
        connectedDeviceId = null;
        playbackState = "IDLE";
        yield "ok disconnected";
      }
      case "play" -> {
        if (a.length >= 3) mediaUrl = a[2];
        playbackState = "PLAYING";
        yield "ok playing " + mediaUrl;
      }
      case "pause" -> {
        playbackState = "PAUSED";
        yield "ok paused";
      }
      case "volume" -> {
        if (a.length < 3) yield "error: usage: cast volume 0.0..1.0";
        volume = Math.max(0.0, Math.min(1.0, Double.parseDouble(a[2])));
        yield String.format(Locale.ROOT, "ok volume=%.2f", volume);
      }
      default -> "error: usage: cast status|devices|add-device|connect ID|disconnect|play [URL]|pause|volume V";
    };
  }

  private static final class CastControllerBinder extends Binder {
    CastControllerBinder() {
      attachInterface(null, CAST_DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(CAST_DESCRIPTOR);
        return true;
      }
      if (code == TX_GMS_GET_SERVICE) {
        data.enforceInterface(GMS_BROKER_DESCRIPTOR);
        IBinder cb = data.readStrongBinder();
        if (cb != null) {
          Parcel p = Parcel.obtain();
          Parcel r = Parcel.obtain();
          try {
            p.writeInterfaceToken(GMS_CALLBACKS_DESCRIPTOR);
            p.writeInt(0);
            p.writeStrongBinder(this);
            p.writeInt(1);
            new Bundle().writeToParcel(p, 0);
            cb.transact(FIRST_CALL_TRANSACTION, p, r, 0);
          } finally {
            p.recycle();
            r.recycle();
          }
        }
        reply.writeNoException();
        return true;
      }
      return super.onTransact(code, data, reply, flags);
    }
  }
}
