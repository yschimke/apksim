package dev.apksim.plugins.scanner;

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
import java.util.List;

/**
 * Opt-in GMS Code Scanner &amp; Document Scanner plugin ({@code --plugin gms-scanner}).
 *
 * <p>Handles {@code ModuleInstallClient} / ML Kit barcode service binding, barcode/document scan
 * {@link ActivityResultHandler} resolution, and {@code scanner} control commands.
 */
public final class GmsScannerPlugin implements ApksimPlugin {
  public static final String GMS_PACKAGE = "com.google.android.gms";
  public static final String ACTION_MODULE_INSTALL = "com.google.android.gms.common.moduleinstall.START";
  public static final String ACTION_SCAN_BARCODE = "com.google.android.gms.mlkit.ACTION_SCAN_BARCODE";
  public static final String ACTION_SCAN_DOC = "com.google.android.gms.mlkit.ACTION_SCAN_DOCUMENT";
  private static final String GMS_BROKER_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsServiceBroker";
  private static final String GMS_CALLBACKS_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsCallbacks";
  private static final int TX_GMS_GET_SERVICE = 46;

  private volatile String nextBarcode = "https://apksim.dev";
  private volatile String barcodeFormat = "QR_CODE";
  private volatile int nextDocPages = 1;
  private volatile boolean nextCancel;
  private volatile int scans;

  @Override
  public String id() {
    return "gms-scanner";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    this.nextBarcode = ctx.options().getOrDefault("barcode", nextBarcode);
    this.barcodeFormat = ctx.options().getOrDefault("format", barcodeFormat);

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

    ComponentName modCn = new ComponentName(GMS_PACKAGE, "com.google.android.gms.common.moduleinstall.service.ModuleInstallService");
    ResolveInfo ri = new ResolveInfo();
    ServiceInfo si = new ServiceInfo();
    si.packageName = GMS_PACKAGE;
    si.name = modCn.getClassName();
    si.exported = true;
    si.enabled = true;
    ri.serviceInfo = si;
    ri.filter = new IntentFilter(ACTION_MODULE_INSTALL);
    ctx.addPackage(pkg, List.of(), List.of(ri));

    ctx.addBoundService(
        modCn,
        i -> i != null && (ACTION_MODULE_INSTALL.equals(i.getAction()) || modCn.equals(i.getComponent())),
        i -> new ModuleInstallBinder());
    ctx.addActivityResultHandler(this::handleScanActivity);
    ctx.addCommand("scanner", this::handleCommand);
  }

  @Override
  public void onReset() {
    nextCancel = false;
    scans = 0;
  }

  private boolean handleScanActivity(
      Activity requester, Intent intent, ActivityResultHandler.ResultCallback callback) {
    if (intent == null) return false;
    String action = intent.getAction();
    if (!ACTION_SCAN_BARCODE.equals(action) && !ACTION_SCAN_DOC.equals(action)) return false;
    if (nextCancel) {
      callback.deliver(Activity.RESULT_CANCELED, new Intent());
      return true;
    }
    scans++;
    Intent out = new Intent();
    if (ACTION_SCAN_BARCODE.equals(action)) {
      out.putExtra("rawValue", nextBarcode);
      out.putExtra("format", barcodeFormat);
    } else {
      out.putExtra("pageCount", nextDocPages);
    }
    callback.deliver(Activity.RESULT_OK, out);
    return true;
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      return "scanner barcode=" + nextBarcode + " format=" + barcodeFormat
          + " docPages=" + nextDocPages + " cancel=" + nextCancel + " scans=" + scans;
    }
    return switch (a[1]) {
      case "barcode" -> {
        if (a.length < 3) yield "error: usage: scanner barcode VALUE [FORMAT]";
        nextBarcode = a[2];
        if (a.length >= 4) barcodeFormat = a[3].toUpperCase();
        yield "ok barcode=" + nextBarcode + " format=" + barcodeFormat;
      }
      case "doc" -> {
        if (a.length < 3) yield "error: usage: scanner doc PAGES";
        nextDocPages = Integer.parseInt(a[2]);
        yield "ok docPages=" + nextDocPages;
      }
      case "cancel" -> {
        nextCancel = a.length < 3 || "on".equalsIgnoreCase(a[2]);
        yield "ok cancel=" + nextCancel;
      }
      default -> "error: usage: scanner status|barcode VALUE [FORMAT]|doc PAGES|cancel on|off";
    };
  }

  private static final class ModuleInstallBinder extends Binder {
    private static final String DESC = "com.google.android.gms.common.moduleinstall.internal.IModuleInstallService";

    ModuleInstallBinder() {
      attachInterface(null, DESC);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(DESC);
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
