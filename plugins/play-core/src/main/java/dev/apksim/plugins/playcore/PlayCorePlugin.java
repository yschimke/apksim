package dev.apksim.plugins.playcore;

import android.app.Activity;
import android.app.Application;
import android.app.PendingIntent;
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
 * Opt-in Play Core plugin ({@code --plugin play-core}).
 *
 * <p>Registers synthetic {@code com.android.vending} and handles real Play Store AIDL bound
 * services for:
 * <ul>
 *   <li>In-App Updates ({@code com.google.android.play.core.install.BIND_UPDATE_SERVICE})</li>
 *   <li>In-App Reviews ({@code com.google.android.finsky.BIND_IN_APP_REVIEW_SERVICE})</li>
 *   <li>Install Referrer ({@code com.google.android.finsky.BIND_GET_INSTALL_REFERRER_SERVICE})</li>
 * </ul>
 */
public final class PlayCorePlugin implements ApksimPlugin {
  public static final String VENDING_PACKAGE = "com.android.vending";

  public static final String ACTION_UPDATE = "com.google.android.play.core.install.BIND_UPDATE_SERVICE";
  public static final String ACTION_REVIEW = "com.google.android.finsky.BIND_IN_APP_REVIEW_SERVICE";
  public static final String ACTION_REFERRER = "com.google.android.finsky.BIND_GET_INSTALL_REFERRER_SERVICE";

  public static final ComponentName UPDATE_COMPONENT =
      new ComponentName(VENDING_PACKAGE, "com.google.android.finsky.appupdate.AppUpdateService");
  public static final ComponentName REVIEW_COMPONENT =
      new ComponentName(VENDING_PACKAGE, "com.google.android.finsky.inappreviewservice.InAppReviewService");
  public static final ComponentName REFERRER_COMPONENT =
      new ComponentName(VENDING_PACKAGE, "com.google.android.finsky.externalreferrer.GetInstallReferrerService");

  private static final String UPDATE_DESCRIPTOR =
      "com.google.android.play.core.appupdate.protocol.IAppUpdateService";
  private static final String UPDATE_CALLBACK_DESCRIPTOR =
      "com.google.android.play.core.appupdate.protocol.IAppUpdateServiceCallback";
  private static final String REVIEW_DESCRIPTOR =
      "com.google.android.play.core.inappreview.protocol.IInAppReviewService";
  private static final String REVIEW_CALLBACK_DESCRIPTOR =
      "com.google.android.play.core.inappreview.protocol.IInAppReviewServiceCallback";
  private static final String REFERRER_DESCRIPTOR =
      "com.google.android.finsky.externalreferrer.IGetInstallReferrerService";

  private static final String ACTION_UPDATE_FLOW = "dev.apksim.plugins.playcore.UPDATE_FLOW";
  private static final String ACTION_REVIEW_FLOW = "dev.apksim.plugins.playcore.REVIEW_FLOW";

  // UpdateAvailability constants (Play Core AppUpdateManager)
  private static final int UPDATE_NOT_AVAILABLE = 1;
  private static final int UPDATE_AVAILABLE = 2;
  // InstallStatus constants
  private static final int INSTALL_STATUS_UNKNOWN = 0;
  private static final int INSTALL_STATUS_DOWNLOADED = 11;

  private PluginContext ctx;
  private volatile int updateAvailability = UPDATE_NOT_AVAILABLE;
  private volatile int availableVersionCode = 1;
  private volatile int installStatus = INSTALL_STATUS_UNKNOWN;
  private volatile boolean reviewCancel;
  private volatile int reviewRequests;
  private volatile int updateRequests;
  private volatile int referrerRequests;
  private volatile String installReferrer = "utm_source=google-play&utm_medium=organic";
  private volatile String installVersion = "1.0";
  private volatile long clickTimestampSec;
  private volatile long beginTimestampSec;

  @Override
  public String id() {
    return "play-core";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    this.ctx = ctx;
    long nowSec = ctx.currentTimeMillis() / 1000L;
    this.clickTimestampSec = nowSec - 60;
    this.beginTimestampSec = nowSec - 30;
    this.installReferrer = ctx.options().getOrDefault("referrer", installReferrer);
    String availVer = ctx.options().get("availableVersion");
    if (availVer != null && !availVer.isEmpty()) {
      this.availableVersionCode = Integer.parseInt(availVer);
      this.updateAvailability = UPDATE_AVAILABLE;
    }

    registerSyntheticVending(ctx);
    ctx.addBoundService(UPDATE_COMPONENT, i -> matches(i, ACTION_UPDATE, UPDATE_COMPONENT), i -> new AppUpdateBinder());
    ctx.addBoundService(REVIEW_COMPONENT, i -> matches(i, ACTION_REVIEW, REVIEW_COMPONENT), i -> new InAppReviewBinder());
    ctx.addBoundService(REFERRER_COMPONENT, i -> matches(i, ACTION_REFERRER, REFERRER_COMPONENT), i -> new InstallReferrerBinder());
    ctx.addActivityResultHandler(this::handleFlowResult);
    ctx.addCommand("playcore", this::handleCommand);
  }

  @Override
  public void onReset() {
    updateAvailability = UPDATE_NOT_AVAILABLE;
    installStatus = INSTALL_STATUS_UNKNOWN;
    reviewCancel = false;
    reviewRequests = 0;
    updateRequests = 0;
    referrerRequests = 0;
  }

  private void registerSyntheticVending(PluginContext ctx) {
    PackageInfo pkg = new PackageInfo();
    pkg.packageName = VENDING_PACKAGE;
    pkg.versionName = "44.0.19-34";
    pkg.setLongVersionCode(844_019_00L);
    ApplicationInfo ai = new ApplicationInfo();
    ai.packageName = VENDING_PACKAGE;
    ai.name = VENDING_PACKAGE;
    ai.enabled = true;
    ai.flags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_INSTALLED;
    pkg.applicationInfo = ai;

    ctx.addPackage(
        pkg,
        List.of(),
        List.of(
            serviceResolve(UPDATE_COMPONENT, ACTION_UPDATE),
            serviceResolve(REVIEW_COMPONENT, ACTION_REVIEW),
            serviceResolve(REFERRER_COMPONENT, ACTION_REFERRER)));
  }

  private static ResolveInfo serviceResolve(ComponentName cn, String action) {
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
    if (intent == null) return false;
    if (action.equals(intent.getAction())) return true;
    return cn.equals(intent.getComponent());
  }

  private boolean handleFlowResult(
      Activity requester, Intent intent, ActivityResultHandler.ResultCallback callback) {
    if (intent == null) return false;
    if (ACTION_UPDATE_FLOW.equals(intent.getAction())) {
      installStatus = INSTALL_STATUS_DOWNLOADED;
      callback.deliver(Activity.RESULT_OK, new Intent());
      return true;
    }
    if (ACTION_REVIEW_FLOW.equals(intent.getAction())) {
      callback.deliver(reviewCancel ? Activity.RESULT_CANCELED : Activity.RESULT_OK, new Intent());
      return true;
    }
    return false;
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      return "playcore update=" + (updateAvailability == UPDATE_AVAILABLE ? "available:" + availableVersionCode : "none")
          + " installStatus=" + installStatus
          + " review=" + (reviewCancel ? "cancel" : "ok")
          + " referrer=" + installReferrer
          + " calls=" + updateRequests + "/" + reviewRequests + "/" + referrerRequests;
    }
    return switch (a[1]) {
      case "update" -> {
        if (a.length < 3) yield "error: usage: playcore update available [VERSION]|none|downloaded";
        yield switch (a[2]) {
          case "available" -> {
            updateAvailability = UPDATE_AVAILABLE;
            if (a.length >= 4) availableVersionCode = Integer.parseInt(a[3]);
            yield "ok update available version=" + availableVersionCode;
          }
          case "none" -> {
            updateAvailability = UPDATE_NOT_AVAILABLE;
            installStatus = INSTALL_STATUS_UNKNOWN;
            yield "ok update none";
          }
          case "downloaded" -> {
            updateAvailability = UPDATE_AVAILABLE;
            installStatus = INSTALL_STATUS_DOWNLOADED;
            yield "ok update downloaded";
          }
          default -> "error: usage: playcore update available [VERSION]|none|downloaded";
        };
      }
      case "review" -> {
        if (a.length < 3) yield "error: usage: playcore review ok|cancel";
        reviewCancel = "cancel".equalsIgnoreCase(a[2]);
        yield "ok review=" + (reviewCancel ? "cancel" : "ok");
      }
      case "referrer" -> {
        if (a.length >= 3) installReferrer = a[2];
        yield "referrer " + installReferrer;
      }
      default -> "error: usage: playcore status|update available [VER]|none|downloaded|review ok|cancel|referrer VALUE";
    };
  }

  private final class AppUpdateBinder extends Binder {
    AppUpdateBinder() {
      attachInterface(null, UPDATE_DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(UPDATE_DESCRIPTOR);
        return true;
      }
      data.enforceInterface(UPDATE_DESCRIPTOR);
      if (code == 2) { // requestInfo(String pkg, Bundle args, IAppUpdateServiceCallback cb)
        data.readString();
        if (data.readInt() != 0) Bundle.CREATOR.createFromParcel(data);
        IBinder cb = data.readStrongBinder();
        updateRequests++;
        if (cb != null) {
          Bundle out = new Bundle();
          out.putInt("error.code", 0);
          out.putInt("version.code", availableVersionCode);
          out.putInt("update.availability", updateAvailability);
          out.putInt("install.status", installStatus);
          Application app = ctx != null ? ctx.application() : null;
          if (app != null && updateAvailability == UPDATE_AVAILABLE) {
            PendingIntent pi = PendingIntent.getActivity(
                app, 0, new Intent(ACTION_UPDATE_FLOW), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            out.putParcelable("blocking.intent", pi);
            out.putParcelable("nonblocking.intent", pi);
          }
          sendCallbackBundle(cb, UPDATE_CALLBACK_DESCRIPTOR, 2, out);
        }
        return true;
      }
      if (code == 3) { // completeUpdate(String pkg, Bundle args, IAppUpdateServiceCallback cb)
        data.readString();
        if (data.readInt() != 0) Bundle.CREATOR.createFromParcel(data);
        IBinder cb = data.readStrongBinder();
        if (cb != null) {
          Bundle out = new Bundle();
          out.putInt("error.code", 0);
          sendCallbackBundle(cb, UPDATE_CALLBACK_DESCRIPTOR, 3, out);
        }
        return true;
      }
      return super.onTransact(code, data, reply, flags);
    }
  }

  private final class InAppReviewBinder extends Binder {
    InAppReviewBinder() {
      attachInterface(null, REVIEW_DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(REVIEW_DESCRIPTOR);
        return true;
      }
      data.enforceInterface(REVIEW_DESCRIPTOR);
      if (code == 2) { // getLaunchReviewFlowInfo(String pkg, Bundle args, IInAppReviewServiceCallback cb)
        data.readString();
        if (data.readInt() != 0) Bundle.CREATOR.createFromParcel(data);
        IBinder cb = data.readStrongBinder();
        reviewRequests++;
        if (cb != null) {
          Bundle out = new Bundle();
          Application app = ctx != null ? ctx.application() : null;
          if (app != null) {
            PendingIntent pi = PendingIntent.getActivity(
                app, 0, new Intent(ACTION_REVIEW_FLOW), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            out.putParcelable("confirmation_intent", pi);
          }
          out.putBoolean("is_review_no_op", false);
          sendCallbackBundle(cb, REVIEW_CALLBACK_DESCRIPTOR, 2, out);
        }
        return true;
      }
      return super.onTransact(code, data, reply, flags);
    }
  }

  private final class InstallReferrerBinder extends Binder {
    InstallReferrerBinder() {
      attachInterface(null, REFERRER_DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(REFERRER_DESCRIPTOR);
        return true;
      }
      data.enforceInterface(REFERRER_DESCRIPTOR);
      if (code == FIRST_CALL_TRANSACTION) { // c(Bundle req) -> Bundle
        if (data.readInt() != 0) Bundle.CREATOR.createFromParcel(data);
        referrerRequests++;
        Bundle out = new Bundle();
        out.putString("install_referrer", installReferrer);
        out.putLong("referrer_click_timestamp_seconds", clickTimestampSec);
        out.putLong("install_begin_timestamp_seconds", beginTimestampSec);
        out.putString("install_version", installVersion);
        out.putBoolean("google_play_instant", false);
        reply.writeNoException();
        reply.writeInt(1);
        out.writeToParcel(reply, 0);
        return true;
      }
      return super.onTransact(code, data, reply, flags);
    }
  }

  private static void sendCallbackBundle(IBinder cb, String descriptor, int txCode, Bundle bundle) {
    Parcel p = Parcel.obtain();
    try {
      p.writeInterfaceToken(descriptor);
      p.writeInt(1);
      bundle.writeToParcel(p, 0);
      cb.transact(txCode, p, null, IBinder.FLAG_ONEWAY);
    } catch (RemoteException ignored) {
    } finally {
      p.recycle();
    }
  }
}
