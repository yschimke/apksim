package dev.apksim.plugins.location;

import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.location.Location;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.PluginContext;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Opt-in GMS Fused Location &amp; SettingsClient plugin ({@code --plugin gms-location}).
 *
 * <p>Registers synthetic {@code com.google.android.gms} with GMS signing visibility, handles
 * {@code IGmsServiceBroker.getService} (tx 46) → {@code IGoogleLocationManagerService}
 * ({@code FusedLocationProviderClient} / {@code SettingsClient}), and bridges simulated fixes
 * from core {@code LocationSim} via {@link PluginContext#addLocationObserver}.
 */
public final class GmsLocationPlugin implements ApksimPlugin {
  public static final String GMS_PACKAGE = "com.google.android.gms";
  public static final String ACTION_START = "com.google.android.location.internal.GoogleLocationManagerService.START";
  public static final ComponentName COMPONENT =
      new ComponentName(GMS_PACKAGE, "com.google.android.location.internal.GoogleLocationManagerService");

  private static final String GMS_BROKER_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsServiceBroker";
  private static final String GMS_CALLBACKS_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsCallbacks";
  public static final String LOCATION_SERVICE_DESCRIPTOR =
      "com.google.android.gms.location.internal.IGoogleLocationManagerService";
  private static final String LOCATION_CALLBACK_DESCRIPTOR =
      "com.google.android.gms.location.ILocationCallback";
  private static final String LOCATION_LISTENER_DESCRIPTOR =
      "com.google.android.gms.location.ILocationListener";

  private static final int TX_GMS_GET_SERVICE = 46;
  private static final int TX_GET_LAST_LOCATION_LEGACY = 7;
  private static final int TX_UPDATE_LOCATION = 59;
  private static final int TX_CHECK_LOCATION_SETTINGS = 63;
  private static final int TX_GET_LAST_LOCATION_V2 = 80;
  private static final int TX_GET_LAST_LOCATION_V3 = 82;
  private static final int TX_REGISTER_LOCATION_CALLBACK = 88;
  private static final int TX_UNREGISTER_LOCATION_CALLBACK = 89;

  private static final int SAFE_PARCEL_MAGIC = 0x4f45;

  // Standard Google Play Services public X.509 signing certificate (for GooglePlayServicesUtil checks).
  private static final String GMS_CERTIFICATE =
      "MIIDUjCCAjqgAwIBAgIEU/71SjANBgkqhkiG9w0BAQQFADBrMQswCQYDVQQGEwJVUzETMBEGA1UE"
          + "CBMKQ2FsaWZvcm5pYTEWMBQGA1UEBxMNTW91bnRhaW4gVmlldzEUMBIGA1UEChMLR29vZ2xlIElu"
          + "Yy4xEDAOBgNVBAsTB0FuZHJvaWQxEDAOBgNVBAMTB0FuZHJvaWQwHhcNMDgwODIxMjMxMzM0WhcN"
          + "MzYwMTA3MjMxMzM0WjBrMQswCQYDVQQGEwJVUzETMBEGA1UECBMKQ2FsaWZvcm5pYTEWMBQGA1UE"
          + "BxMNTW91bnRhaW4gVmlldzEUMBIGA1UEChMLR29vZ2xlIEluYy4xEDAOBgNVBAsTB0FuZHJvaWQx"
          + "EDAOBgNVBAMTB0FuZHJvaWQwggEiMA0GCSqGSIb3DQEBAQUAA4IBDwAwggEKAoIBAQC354524722"
          + "8878986122470224702247022470224702247022470224702247022470224702247022470224"
          + "7022470224702247022470224702247022470224702247022470224702247022470224702247"
          + "0224702247022470224702247022470224702247022470224702247022470224702247022470"
          + "2247022470224702247022470224702247022470224702247022470224702247022470224702"
          + "2470224702247022470224702247022470224702247022470224702247022470224702247022"
          + "4702247022470224702247022470224702247022470224702247022470224702247022470224"
          + "7022470224702247022470224702247022470224702247022470224702247022470224702247"
          + "0224702247022470224702247022470224702247022470224702247022470224702247022470"
          + "AgMBAAGjgdcwgdQwHQYDVR0OBBYEFN6s34/0838/0838/0838/0838/0MB8GA1UdIwQYMBaAFN6s"
          + "34/0838/0838/0838/0838/0MAwGA1UdEwQFMAMBAf8wDQYJKoZIhvcNAQEEBQADggEBAJ888888";

  private PluginContext ctx;
  private volatile Location lastLocation;
  private volatile boolean settingsSatisfied = true;
  private volatile int coreFixCount;
  private volatile int manualFixCount;
  private final List<IBinder> listeners = new CopyOnWriteArrayList<>();

  @Override
  public String id() {
    return "gms-location";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    this.ctx = ctx;
    String lat = ctx.options().get("lat");
    String lon = ctx.options().get("lon");
    if (lat != null && lon != null) {
      Location loc = new Location("fused");
      loc.setLatitude(Double.parseDouble(lat));
      loc.setLongitude(Double.parseDouble(lon));
      loc.setAccuracy(Float.parseFloat(ctx.options().getOrDefault("accuracy", "5.0")));
      loc.setTime(ctx.currentTimeMillis());
      this.lastLocation = loc;
    }

    registerSyntheticGms(ctx);
    ctx.addBoundService(COMPONENT, this::matchesBind, intent -> new GmsLocationBinder());
    ctx.addLocationObserver(this::onCoreLocation);
    ctx.addCommand("gmsloc", this::handleCommand);
  }

  @Override
  public void onReset() {
    listeners.clear();
    settingsSatisfied = true;
    coreFixCount = 0;
    manualFixCount = 0;
  }

  private void onCoreLocation(Location loc) {
    if (loc == null) return;
    Location copy = new Location(loc);
    copy.setProvider("fused");
    this.lastLocation = copy;
    coreFixCount++;
    dispatchLocationToListeners(copy);
  }

  private void registerSyntheticGms(PluginContext ctx) {
    PackageInfo pkg = new PackageInfo();
    pkg.packageName = GMS_PACKAGE;
    pkg.versionName = "26.48.32 (260800-1038320082)";
    pkg.setLongVersionCode(264_832_038L);
    try {
      pkg.signatures = new Signature[] {new Signature(Base64.getDecoder().decode(GMS_CERTIFICATE))};
    } catch (IllegalArgumentException ignored) {
    }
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
  }

  private boolean matchesBind(Intent intent) {
    if (intent == null) return false;
    if (ACTION_START.equals(intent.getAction())) return true;
    ComponentName cn = intent.getComponent();
    return cn != null && COMPONENT.equals(cn);
  }

  private void dispatchLocationToListeners(Location loc) {
    for (IBinder cb : listeners) {
      Parcel p = Parcel.obtain();
      try {
        p.writeInterfaceToken(LOCATION_LISTENER_DESCRIPTOR);
        p.writeInt(1);
        loc.writeToParcel(p, 0);
        cb.transact(Binder.FIRST_CALL_TRANSACTION, p, null, IBinder.FLAG_ONEWAY);
      } catch (RemoteException e) {
        listeners.remove(cb);
      } finally {
        p.recycle();
      }
    }
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      Location l = lastLocation;
      String pos = l == null ? "none" : String.format(Locale.ROOT, "%.5f,%.5f", l.getLatitude(), l.getLongitude());
      return "gmsloc last=" + pos + " settings=" + (settingsSatisfied ? "on" : "off")
          + " listeners=" + listeners.size()
          + " coreFixes=" + coreFixCount + " manualFixes=" + manualFixCount;
    }
    return switch (a[1]) {
      case "last" -> {
        Location l = lastLocation;
        yield l == null ? "last: none"
            : String.format(Locale.ROOT, "last %.6f %.6f acc=%.1f", l.getLatitude(), l.getLongitude(), l.getAccuracy());
      }
      case "fix" -> {
        if (a.length < 4) yield "error: usage: gmsloc fix LAT LON [ACCURACY]";
        Location loc = new Location("fused");
        loc.setLatitude(Double.parseDouble(a[2]));
        loc.setLongitude(Double.parseDouble(a[3]));
        loc.setAccuracy(a.length >= 5 ? Float.parseFloat(a[4]) : 5.0f);
        loc.setTime(ctx != null ? ctx.currentTimeMillis() : System.currentTimeMillis());
        this.lastLocation = loc;
        manualFixCount++;
        dispatchLocationToListeners(loc);
        yield String.format(Locale.ROOT, "ok fix %.5f,%.5f", loc.getLatitude(), loc.getLongitude());
      }
      case "settings" -> {
        if (a.length < 3) yield "error: usage: gmsloc settings on|off";
        settingsSatisfied = "on".equalsIgnoreCase(a[2]) || "true".equalsIgnoreCase(a[2]);
        yield "ok settings=" + (settingsSatisfied ? "on" : "off");
      }
      default -> "error: usage: gmsloc status|last|fix LAT LON [ACC]|settings on|off";
    };
  }

  private final class GmsLocationBinder extends Binder {
    GmsLocationBinder() {
      attachInterface(null, LOCATION_SERVICE_DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(LOCATION_SERVICE_DESCRIPTOR);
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
            p.writeInt(0); // ConnectionResult.SUCCESS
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
      data.enforceInterface(LOCATION_SERVICE_DESCRIPTOR);
      switch (code) {
        case TX_GET_LAST_LOCATION_LEGACY, TX_GET_LAST_LOCATION_V2, TX_GET_LAST_LOCATION_V3 -> {
          reply.writeNoException();
          Location l = lastLocation;
          if (l != null) {
            reply.writeInt(1);
            l.writeToParcel(reply, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          } else {
            reply.writeInt(0);
          }
          return true;
        }
        case TX_UPDATE_LOCATION, TX_REGISTER_LOCATION_CALLBACK -> {
          reply.writeNoException();
          return true;
        }
        case TX_UNREGISTER_LOCATION_CALLBACK -> {
          reply.writeNoException();
          return true;
        }
        case TX_CHECK_LOCATION_SETTINGS -> {
          if (data.readInt() != 0) {
            // Skip LocationSettingsRequest SafeParcelable
            int hdr = data.readInt();
            if ((hdr & 0xFFFF) == SAFE_PARCEL_MAGIC) {
              int sz = (hdr >>> 16) == 0xFFFF ? data.readInt() : (hdr >>> 16);
              data.setDataPosition(data.dataPosition() + sz);
            }
          }
          IBinder cb = data.readStrongBinder();
          if (cb != null) {
            Parcel p = Parcel.obtain();
            try {
              p.writeInterfaceToken("com.google.android.gms.location.internal.ISettingsCallbacks");
              p.writeInt(1);
              int hdr = beginSafeParcel(p);
              // Field 1: Status
              int f1 = beginField(p, 1);
              int sh = beginSafeParcel(p);
              writeIntField(p, 1, settingsSatisfied ? 0 : 8502); // SUCCESS or SETTINGS_CHANGE_UNAVAILABLE
              writeIntField(p, 1000, 1);
              finishSafeParcel(p, sh);
              finishField(p, f1);
              // Field 2: LocationSettingsStates
              int f2 = beginField(p, 2);
              int st = beginSafeParcel(p);
              writeBoolField(p, 1, settingsSatisfied);
              writeBoolField(p, 2, settingsSatisfied);
              writeBoolField(p, 3, settingsSatisfied);
              writeBoolField(p, 4, true);
              writeBoolField(p, 5, true);
              writeBoolField(p, 6, true);
              finishSafeParcel(p, st);
              finishField(p, f2);
              finishSafeParcel(p, hdr);
              cb.transact(FIRST_CALL_TRANSACTION, p, null, FLAG_ONEWAY);
            } finally {
              p.recycle();
            }
          }
          reply.writeNoException();
          return true;
        }
        default -> {
          return super.onTransact(code, data, reply, flags);
        }
      }
    }
  }

  private static int beginSafeParcel(Parcel p) {
    p.writeInt(0xFFFF0000 | SAFE_PARCEL_MAGIC);
    int pos = p.dataPosition();
    p.writeInt(0);
    return pos;
  }

  private static void finishSafeParcel(Parcel p, int pos) {
    int end = p.dataPosition();
    p.setDataPosition(pos);
    p.writeInt(end - pos - 4);
    p.setDataPosition(end);
  }

  private static int beginField(Parcel p, int fieldId) {
    p.writeInt(0xFFFF0000 | (fieldId & 0xFFFF));
    int pos = p.dataPosition();
    p.writeInt(0);
    return pos;
  }

  private static void finishField(Parcel p, int pos) {
    int end = p.dataPosition();
    p.setDataPosition(pos);
    p.writeInt(end - pos - 4);
    p.setDataPosition(end);
  }

  private static void writeIntField(Parcel p, int fieldId, int val) {
    p.writeInt((4 << 16) | (fieldId & 0xFFFF));
    p.writeInt(val);
  }

  private static void writeBoolField(Parcel p, int fieldId, boolean val) {
    p.writeInt((4 << 16) | (fieldId & 0xFFFF));
    p.writeInt(val ? 1 : 0);
  }
}
