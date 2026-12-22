package dev.apksim.plugins.utilities;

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
import java.util.Map;

/**
 * Opt-in GMS Utilities plugin ({@code --plugin gms-utilities}).
 *
 * <p>Covers Block Store, TrustedTime, Play Integrity, and ProviderInstaller over GMS/Play Binder
 * IPC, controlled via {@code gmsutil} commands.
 */
public final class GmsUtilitiesPlugin implements ApksimPlugin {
  public static final String GMS_PACKAGE = "com.google.android.gms";
  public static final String VENDING_PACKAGE = "com.android.vending";
  public static final String ACTION_BLOCKSTORE = "com.google.android.gms.auth.blockstore.service.START";
  public static final String ACTION_TRUSTED_TIME = "com.google.android.gms.time.trustedtime.service.START";
  public static final String ACTION_INTEGRITY = "com.google.android.play.core.integrity.BIND_INTEGRITY_SERVICE";
  private static final String GMS_BROKER_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsServiceBroker";
  private static final String GMS_CALLBACKS_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsCallbacks";
  private static final int TX_GMS_GET_SERVICE = 46;

  private PluginContext ctx;
  private final Map<String, String> blockStore = Collections.synchronizedMap(new LinkedHashMap<>());
  private volatile long trustedTimeOffsetMs;
  private volatile String integrityVerdict = "MEETS_DEVICE_INTEGRITY";
  private volatile boolean providerInstalled = true;

  @Override
  public String id() {
    return "gms-utilities";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    this.ctx = ctx;
    String offset = ctx.options().get("trustedTimeOffsetMs");
    if (offset != null && !offset.isEmpty()) trustedTimeOffsetMs = Long.parseLong(offset);
    integrityVerdict = ctx.options().getOrDefault("integrity", integrityVerdict);

    ComponentName bsCn = new ComponentName(GMS_PACKAGE, "com.google.android.gms.auth.blockstore.service.BlockstoreService");
    ComponentName ttCn = new ComponentName(GMS_PACKAGE, "com.google.android.gms.time.trustedtime.service.TrustedTimeService");
    ctx.addPackage(pkg(GMS_PACKAGE, "26.48.32", 264_832_038L), List.of(), List.of(
        resolve(bsCn, ACTION_BLOCKSTORE),
        resolve(ttCn, ACTION_TRUSTED_TIME)));

    ComponentName intCn = new ComponentName(VENDING_PACKAGE, "com.google.android.finsky.integrityservice.IntegrityService");
    ctx.addPackage(pkg(VENDING_PACKAGE, "44.0.19-34", 844_019_00L), List.of(), List.of(resolve(intCn, ACTION_INTEGRITY)));

    ctx.addBoundService(bsCn, i -> matches(i, ACTION_BLOCKSTORE, bsCn), i -> new GmsBrokerBinder("com.google.android.gms.auth.blockstore.internal.IBlockstoreService"));
    ctx.addBoundService(ttCn, i -> matches(i, ACTION_TRUSTED_TIME, ttCn), i -> new GmsBrokerBinder("com.google.android.gms.time.trustedtime.internal.ITrustedTimeService"));
    ctx.addBoundService(intCn, i -> matches(i, ACTION_INTEGRITY, intCn), i -> new GmsBrokerBinder("com.google.android.play.core.integrity.protocol.IIntegrityService"));
    ctx.addCommand("gmsutil", this::handleCommand);
  }

  @Override
  public void onReset() {
    blockStore.clear();
    trustedTimeOffsetMs = 0;
    integrityVerdict = "MEETS_DEVICE_INTEGRITY";
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      long now = (ctx != null ? ctx.currentTimeMillis() : System.currentTimeMillis()) + trustedTimeOffsetMs;
      return "gmsutil blockstore=" + blockStore.size()
          + " trustedTimeOffsetMs=" + trustedTimeOffsetMs
          + " trustedTime=" + now
          + " integrity=" + integrityVerdict
          + " providerInstalled=" + providerInstalled;
    }
    return switch (a[1]) {
      case "blockstore" -> {
        if (a.length < 3) yield "blockstore: " + blockStore.keySet();
        yield switch (a[2]) {
          case "put" -> {
            if (a.length < 5) yield "error: usage: gmsutil blockstore put KEY VALUE";
            blockStore.put(a[3], a[4]);
            yield "ok put " + a[3];
          }
          case "get" -> a.length < 4 ? "error: usage: gmsutil blockstore get KEY"
              : "blockstore " + a[3] + "=" + blockStore.getOrDefault(a[3], "unset");
          case "clear" -> {
            blockStore.clear();
            yield "ok cleared";
          }
          default -> "error: usage: gmsutil blockstore put|get|clear";
        };
      }
      case "time-offset" -> {
        if (a.length < 3) yield "error: usage: gmsutil time-offset MS";
        trustedTimeOffsetMs = Long.parseLong(a[2]);
        yield "ok trustedTimeOffsetMs=" + trustedTimeOffsetMs;
      }
      case "integrity" -> {
        if (a.length < 3) yield "error: usage: gmsutil integrity VERDICT";
        integrityVerdict = a[2].toUpperCase();
        yield "ok integrity=" + integrityVerdict;
      }
      default -> "error: usage: gmsutil status|blockstore put|get|clear|time-offset MS|integrity VERDICT";
    };
  }

  private static PackageInfo pkg(String name, String ver, long code) {
    PackageInfo p = new PackageInfo();
    p.packageName = name;
    p.versionName = ver;
    p.setLongVersionCode(code);
    ApplicationInfo ai = new ApplicationInfo();
    ai.packageName = name;
    ai.name = name;
    ai.enabled = true;
    ai.flags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_INSTALLED;
    p.applicationInfo = ai;
    return p;
  }

  private static ResolveInfo resolve(ComponentName cn, String action) {
    ResolveInfo ri = new ResolveInfo();
    ServiceInfo si = new ServiceInfo();
    si.packageName = cn.getPackageName();
    si.name = cn.getClassName();
    si.exported = true;
    si.enabled = true;
    ri.serviceInfo = si;
    ri.filter = new IntentFilter(action);
    return ri;
  }

  private static boolean matches(Intent intent, String action, ComponentName cn) {
    return intent != null && (action.equals(intent.getAction()) || cn.equals(intent.getComponent()));
  }

  private static final class GmsBrokerBinder extends Binder {
    private final String desc;

    GmsBrokerBinder(String desc) {
      this.desc = desc;
      attachInterface(null, desc);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(desc);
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
