package dev.apksim.plugins.auth;

import android.app.Activity;
import android.app.Application;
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
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * Opt-in GMS Auth plugin ({@code --plugin gms-auth}).
 *
 * <p>Covers Google Sign-In, One Tap / Identity, AuthorizationClient, App Set ID, and SMS Retriever
 * over GMS Binder IPC and {@link ActivityResultHandler} sign-in resolution flows.
 */
public final class GmsAuthPlugin implements ApksimPlugin {
  public static final String GMS_PACKAGE = "com.google.android.gms";
  public static final String ACTION_SIGN_IN = "com.google.android.gms.auth.api.signin.service.START";
  public static final String ACTION_IDENTITY = "com.google.android.gms.auth.api.identity.service.signin.START";
  public static final String ACTION_AUTHORIZATION = "com.google.android.gms.auth.api.identity.service.authorization.START";
  public static final String ACTION_APPSET = "com.google.android.gms.appset.service.START";
  public static final String ACTION_SMS_RETRIEVER = "com.google.android.gms.auth.api.phone.service.SmsRetrieverApiService.START";
  public static final String ACTION_SMS_RETRIEVED = "com.google.android.gms.auth.api.phone.SMS_RETRIEVED";
  public static final String ACTION_SIGN_IN_ACTIVITY = "com.google.android.gms.auth.GOOGLE_SIGN_IN";

  private static final String GMS_BROKER_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsServiceBroker";
  private static final String GMS_CALLBACKS_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsCallbacks";
  private static final int TX_GMS_GET_SERVICE = 46;

  private PluginContext ctx;
  private volatile String email = "user@example.com";
  private volatile String displayName = "Test User";
  private volatile String accountId = "sim-google-1001";
  private volatile String appSetId = "sim-appset-" + UUID.randomUUID().toString().substring(0, 8);
  private volatile boolean signedIn;
  private volatile boolean nextCancel;
  private volatile int smsDelivered;

  @Override
  public String id() {
    return "gms-auth";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    this.ctx = ctx;
    this.email = ctx.options().getOrDefault("email", email);
    this.displayName = ctx.options().getOrDefault("name", displayName);
    this.signedIn = Boolean.parseBoolean(ctx.options().getOrDefault("signedIn", "false"));

    registerGmsServices(ctx);
    ctx.addActivityResultHandler(this::handleSignInActivity);
    ctx.addCommand("auth", this::handleCommand);
  }

  @Override
  public void onReset() {
    signedIn = false;
    nextCancel = false;
    smsDelivered = 0;
  }

  private void registerGmsServices(PluginContext ctx) {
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

    ComponentName signInCn = new ComponentName(GMS_PACKAGE, "com.google.android.gms.auth.api.signin.service.SignInService");
    ComponentName idCn = new ComponentName(GMS_PACKAGE, "com.google.android.gms.auth.api.identity.service.SignInService");
    ComponentName authzCn = new ComponentName(GMS_PACKAGE, "com.google.android.gms.auth.api.identity.service.AuthorizationService");
    ComponentName appSetCn = new ComponentName(GMS_PACKAGE, "com.google.android.gms.appset.service.AppSetService");
    ComponentName smsCn = new ComponentName(GMS_PACKAGE, "com.google.android.gms.auth.api.phone.service.SmsRetrieverService");

    ctx.addPackage(pkg, List.of(), List.of(
        resolve(signInCn, ACTION_SIGN_IN),
        resolve(idCn, ACTION_IDENTITY),
        resolve(authzCn, ACTION_AUTHORIZATION),
        resolve(appSetCn, ACTION_APPSET),
        resolve(smsCn, ACTION_SMS_RETRIEVER)));

    ctx.addBoundService(signInCn, i -> matches(i, ACTION_SIGN_IN, signInCn), i -> new GmsBrokerBinder("com.google.android.gms.auth.api.signin.internal.ISignInService"));
    ctx.addBoundService(idCn, i -> matches(i, ACTION_IDENTITY, idCn), i -> new GmsBrokerBinder("com.google.android.gms.auth.api.identity.internal.ISignInService"));
    ctx.addBoundService(authzCn, i -> matches(i, ACTION_AUTHORIZATION, authzCn), i -> new GmsBrokerBinder("com.google.android.gms.auth.api.identity.internal.IAuthorizationService"));
    ctx.addBoundService(appSetCn, i -> matches(i, ACTION_APPSET, appSetCn), i -> new GmsBrokerBinder("com.google.android.gms.appset.internal.IAppSetService"));
    ctx.addBoundService(smsCn, i -> matches(i, ACTION_SMS_RETRIEVER, smsCn), i -> new GmsBrokerBinder("com.google.android.gms.auth.api.phone.internal.ISmsRetrieverApiService"));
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

  private boolean handleSignInActivity(
      Activity requester, Intent intent, ActivityResultHandler.ResultCallback callback) {
    if (intent == null || !ACTION_SIGN_IN_ACTIVITY.equals(intent.getAction())) return false;
    if (nextCancel) {
      callback.deliver(Activity.RESULT_CANCELED, new Intent());
      return true;
    }
    signedIn = true;
    Intent data = new Intent();
    data.putExtra("email", email);
    data.putExtra("displayName", displayName);
    data.putExtra("idToken", buildIdToken());
    callback.deliver(Activity.RESULT_OK, data);
    return true;
  }

  private String buildIdToken() {
    String h = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
    String p = Base64.getUrlEncoder().withoutPadding().encodeToString(
        ("{\"sub\":\"" + accountId + "\",\"email\":\"" + email + "\",\"name\":\"" + displayName + "\"}")
            .getBytes(StandardCharsets.UTF_8));
    return h + "." + p + ".";
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      return "auth signedIn=" + signedIn + " email=" + email + " name=" + displayName
          + " appSetId=" + appSetId + " cancel=" + nextCancel + " sms=" + smsDelivered;
    }
    return switch (a[1]) {
      case "sign-in" -> {
        if (a.length >= 3) email = a[2];
        if (a.length >= 4) displayName = a[3];
        signedIn = true;
        yield "ok signed-in " + email;
      }
      case "sign-out" -> {
        signedIn = false;
        yield "ok signed-out";
      }
      case "cancel" -> {
        nextCancel = a.length < 3 || "on".equalsIgnoreCase(a[2]) || "true".equalsIgnoreCase(a[2]);
        yield "ok cancel=" + nextCancel;
      }
      case "sms" -> {
        if (a.length < 3) yield "error: usage: auth sms CODE_OR_MESSAGE";
        String body = String.join(" ", java.util.Arrays.copyOfRange(a, 2, a.length));
        Application app = ctx != null ? ctx.application() : null;
        if (app != null) {
          Intent sms = new Intent(ACTION_SMS_RETRIEVED).setPackage(app.getPackageName());
          sms.putExtra("com.google.android.gms.auth.api.phone.EXTRA_SMS_MESSAGE", body);
          app.sendBroadcast(sms);
        }
        smsDelivered++;
        yield "ok sms delivered";
      }
      default -> "error: usage: auth status|sign-in [EMAIL] [NAME]|sign-out|cancel on|off|sms MESSAGE";
    };
  }

  private static final class GmsBrokerBinder extends Binder {
    private final String serviceDescriptor;

    GmsBrokerBinder(String serviceDescriptor) {
      this.serviceDescriptor = serviceDescriptor;
      attachInterface(null, serviceDescriptor);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(serviceDescriptor);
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
