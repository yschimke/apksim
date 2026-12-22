package dev.apksim.plugins.pay;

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
 * Opt-in Google Pay &amp; TapAndPay plugin ({@code --plugin gms-pay}).
 *
 * <p>Registers {@code android.hardware.nfc.hce} feature, synthetic Wallet &amp; TapAndPay GMS
 * Binder services, {@link ActivityResultHandler} payment sheet resolution, and {@code pay} commands.
 */
public final class GmsPayPlugin implements ApksimPlugin {
  public static final String GMS_PACKAGE = "com.google.android.gms";
  public static final String ACTION_WALLET = "com.google.android.gms.wallet.service.BIND";
  public static final String ACTION_TAPANDPAY = "com.google.android.gms.tapandpay.service.BIND";
  public static final String ACTION_PAY_SHEET = "dev.apksim.plugins.pay.PAYMENT_SHEET";
  private static final String GMS_BROKER_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsServiceBroker";
  private static final String GMS_CALLBACKS_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsCallbacks";
  private static final int TX_GMS_GET_SERVICE = 46;

  private volatile boolean readyToPay = true;
  private volatile String cardNetwork = "VISA";
  private volatile String cardLast4 = "4242";
  private volatile String nextOutcome = "ok"; // ok | cancel | error
  private volatile int transactions;

  @Override
  public String id() {
    return "gms-pay";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    this.cardNetwork = ctx.options().getOrDefault("network", cardNetwork);
    this.cardLast4 = ctx.options().getOrDefault("last4", cardLast4);
    ctx.addSystemFeature("android.hardware.nfc", 0);
    ctx.addSystemFeature("android.hardware.nfc.hce", 0);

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

    ComponentName walletCn = new ComponentName(GMS_PACKAGE, "com.google.android.gms.wallet.service.WalletService");
    ComponentName tapCn = new ComponentName(GMS_PACKAGE, "com.google.android.gms.tapandpay.service.TapAndPayService");
    ctx.addPackage(pkg, List.of(), List.of(resolve(walletCn, ACTION_WALLET), resolve(tapCn, ACTION_TAPANDPAY)));
    ctx.addBoundService(walletCn, i -> matches(i, ACTION_WALLET, walletCn), i -> new GmsBrokerBinder("com.google.android.gms.wallet.internal.IWalletService"));
    ctx.addBoundService(tapCn, i -> matches(i, ACTION_TAPANDPAY, tapCn), i -> new GmsBrokerBinder("com.google.android.gms.tapandpay.internal.ITapAndPayService"));
    ctx.addActivityResultHandler(this::handlePaySheet);
    ctx.addCommand("pay", this::handleCommand);
  }

  @Override
  public void onReset() {
    readyToPay = true;
    nextOutcome = "ok";
    transactions = 0;
  }

  private boolean handlePaySheet(
      Activity requester, Intent intent, ActivityResultHandler.ResultCallback callback) {
    if (intent == null || !ACTION_PAY_SHEET.equals(intent.getAction())) return false;
    if (!"ok".equals(nextOutcome)) {
      callback.deliver(Activity.RESULT_CANCELED, new Intent());
      return true;
    }
    transactions++;
    Intent out = new Intent();
    out.putExtra(
        "paymentDataJson",
        "{\"apiVersion\":2,\"paymentMethodData\":{\"type\":\"CARD\",\"info\":{\"cardNetwork\":\""
            + cardNetwork + "\",\"cardDetails\":\"" + cardLast4
            + "\"},\"tokenizationData\":{\"type\":\"PAYMENT_GATEWAY\",\"token\":\"sim-pay-token-"
            + transactions + "\"}}}");
    callback.deliver(Activity.RESULT_OK, out);
    return true;
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      return "pay ready=" + readyToPay + " card=" + cardNetwork + "-" + cardLast4
          + " outcome=" + nextOutcome + " tx=" + transactions;
    }
    return switch (a[1]) {
      case "ready" -> {
        readyToPay = a.length < 3 || "on".equalsIgnoreCase(a[2]) || "true".equalsIgnoreCase(a[2]);
        yield "ok ready=" + readyToPay;
      }
      case "card" -> {
        if (a.length < 4) yield "error: usage: pay card NETWORK LAST4";
        cardNetwork = a[2].toUpperCase();
        cardLast4 = a[3];
        yield "ok card=" + cardNetwork + "-" + cardLast4;
      }
      case "next-result" -> {
        if (a.length < 3) yield "error: usage: pay next-result ok|cancel|error";
        nextOutcome = a[2];
        yield "ok outcome=" + nextOutcome;
      }
      default -> "error: usage: pay status|ready on|off|card NETWORK LAST4|next-result ok|cancel|error";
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
