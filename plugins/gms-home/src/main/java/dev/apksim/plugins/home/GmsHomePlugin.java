package dev.apksim.plugins.home;

import android.app.Activity;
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
import dev.apksim.plugin.ActivityResultHandler;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.PluginContext;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Opt-in Google Home / Matter &amp; Thread Network plugin ({@code --plugin gms-home}).
 *
 * <p>Registers {@code android.hardware.thread_network}, synthetic Matter and Thread GMS Binder
 * services, {@link ActivityResultHandler} commissioning resolution, and {@code home} commands.
 */
public final class GmsHomePlugin implements ApksimPlugin {
  public static final String GMS_PACKAGE = "com.google.android.gms";
  public static final String ACTION_MATTER = "com.google.android.gms.home.matter.service.START";
  public static final String ACTION_THREAD = "com.google.android.gms.threadnetwork.service.START";
  public static final String ACTION_COMMISSION = "dev.apksim.plugins.home.COMMISSION_DEVICE";
  private static final String GMS_BROKER_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsServiceBroker";
  private static final String GMS_CALLBACKS_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsCallbacks";
  private static final int TX_GMS_GET_SERVICE = 46;

  private record SmartDevice(String id, String name, String type, boolean on) {}

  private final Map<String, SmartDevice> devices = Collections.synchronizedMap(new LinkedHashMap<>());
  private volatile String threadNetworkName = "SimThreadNet";
  private volatile boolean commissioned;

  @Override
  public String id() {
    return "gms-home";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    ctx.addSystemFeature("android.hardware.thread_network", 0);
    devices.put("lamp-1", new SmartDevice("lamp-1", "Desk Lamp", "LIGHT", false));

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

    ComponentName matterCn = new ComponentName(GMS_PACKAGE, "com.google.android.gms.home.matter.service.MatterService");
    ComponentName threadCn = new ComponentName(GMS_PACKAGE, "com.google.android.gms.threadnetwork.service.ThreadNetworkService");
    ctx.addPackage(pkg, List.of(), List.of(resolve(matterCn, ACTION_MATTER), resolve(threadCn, ACTION_THREAD)));
    ctx.addBoundService(matterCn, i -> matches(i, ACTION_MATTER, matterCn), i -> new GmsBrokerBinder("com.google.android.gms.home.matter.commissioning.internal.ICommissioningService"));
    ctx.addBoundService(threadCn, i -> matches(i, ACTION_THREAD, threadCn), i -> new GmsBrokerBinder("com.google.android.gms.threadnetwork.internal.IThreadNetworkService"));
    ctx.addActivityResultHandler(this::handleCommissioning);
    ctx.addCommand("gmshome", this::handleCommand);
    ctx.addCommand("matter", this::handleCommand);
  }

  @Override
  public void onReset() {
    devices.clear();
    devices.put("lamp-1", new SmartDevice("lamp-1", "Desk Lamp", "LIGHT", false));
    commissioned = false;
  }

  private boolean handleCommissioning(
      Activity requester, Intent intent, ActivityResultHandler.ResultCallback callback) {
    if (intent == null || !ACTION_COMMISSION.equals(intent.getAction())) return false;
    commissioned = true;
    Intent data = new Intent();
    data.putExtra("deviceName", "Matter Device");
    callback.deliver(Activity.RESULT_OK, data);
    return true;
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      return "home devices=" + devices.size() + " thread=" + threadNetworkName + " commissioned=" + commissioned;
    }
    return switch (a[1]) {
      case "add-device" -> {
        if (a.length < 5) yield "error: usage: home add-device ID NAME TYPE";
        devices.put(a[2], new SmartDevice(a[2], a[3], a[4].toUpperCase(), false));
        yield "ok device " + a[2];
      }
      case "toggle" -> {
        if (a.length < 3 || !devices.containsKey(a[2])) yield "error: unknown device";
        SmartDevice d = devices.get(a[2]);
        devices.put(a[2], new SmartDevice(d.id(), d.name(), d.type(), !d.on()));
        yield "ok " + d.id() + "=" + (!d.on() ? "on" : "off");
      }
      case "thread" -> {
        if (a.length >= 3) threadNetworkName = a[2];
        yield "thread " + threadNetworkName;
      }
      default -> "error: usage: home status|add-device ID NAME TYPE|toggle ID|thread [NAME]";
    };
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
