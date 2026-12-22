package dev.apksim.plugins.nearby;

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
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Opt-in GMS Nearby Connections plugin ({@code --plugin gms-nearby}).
 *
 * <p>Registers Nearby Connections GMS Binder service and simulates advertising, discovery,
 * endpoint connections, and payload transfers via {@code nearby} control commands.
 */
public final class GmsNearbyPlugin implements ApksimPlugin {
  public static final String GMS_PACKAGE = "com.google.android.gms";
  public static final String ACTION_START = "com.google.android.gms.nearby.connection.service.START";
  public static final ComponentName COMPONENT =
      new ComponentName(GMS_PACKAGE, "com.google.android.gms.nearby.connection.service.NearbyConnectionsService");
  private static final String GMS_BROKER_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsServiceBroker";
  private static final String GMS_CALLBACKS_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsCallbacks";
  private static final String NEARBY_DESCRIPTOR =
      "com.google.android.gms.nearby.internal.connection.INearbyConnectionService";
  private static final int TX_GMS_GET_SERVICE = 46;

  private record Peer(String id, String name, String serviceId, boolean connected) {}

  private final Map<String, Peer> peers = Collections.synchronizedMap(new LinkedHashMap<>());
  private final List<String> payloads = Collections.synchronizedList(new ArrayList<>());
  private volatile boolean advertising;
  private volatile boolean discovering;

  @Override
  public String id() {
    return "gms-nearby";
  }

  @Override
  public void onInstall(PluginContext ctx) {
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
    ri.filter = new IntentFilter(ACTION_START);
    ctx.addPackage(pkg, List.of(), List.of(ri));

    ctx.addBoundService(
        COMPONENT,
        i -> i != null && (ACTION_START.equals(i.getAction()) || COMPONENT.equals(i.getComponent())),
        i -> new NearbyBinder());
    ctx.addCommand("nearby", this::handleCommand);
  }

  @Override
  public void onReset() {
    peers.clear();
    payloads.clear();
    advertising = false;
    discovering = false;
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      long conn = peers.values().stream().filter(Peer::connected).count();
      return "nearby advertising=" + advertising + " discovering=" + discovering
          + " peers=" + peers.size() + " connected=" + conn + " payloads=" + payloads.size();
    }
    return switch (a[1]) {
      case "advertise" -> {
        advertising = a.length < 3 || "on".equalsIgnoreCase(a[2]);
        yield "ok advertising=" + advertising;
      }
      case "discover" -> {
        discovering = a.length < 3 || "on".equalsIgnoreCase(a[2]);
        yield "ok discovering=" + discovering;
      }
      case "add-peer" -> {
        if (a.length < 4) yield "error: usage: nearby add-peer ID NAME [SERVICE_ID]";
        String svc = a.length >= 5 ? a[4] : "default";
        peers.put(a[2], new Peer(a[2], a[3], svc, false));
        yield "ok peer " + a[2];
      }
      case "connect" -> {
        if (a.length < 3) yield "error: usage: nearby connect ID";
        Peer p = peers.get(a[2]);
        if (p == null) yield "error: unknown peer";
        peers.put(a[2], new Peer(p.id(), p.name(), p.serviceId(), true));
        yield "ok connected " + a[2];
      }
      case "send" -> {
        if (a.length < 4) yield "error: usage: nearby send PEER_ID PAYLOAD";
        payloads.add(a[2] + ":" + a[3]);
        yield "ok sent " + a[2];
      }
      case "payloads" -> payloads.isEmpty() ? "payloads: empty" : "payloads: " + String.join(" ", payloads);
      default -> "error: usage: nearby status|advertise on|off|discover on|off|add-peer|connect|send|payloads";
    };
  }

  private static final class NearbyBinder extends Binder {
    NearbyBinder() {
      attachInterface(null, NEARBY_DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(NEARBY_DESCRIPTOR);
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
