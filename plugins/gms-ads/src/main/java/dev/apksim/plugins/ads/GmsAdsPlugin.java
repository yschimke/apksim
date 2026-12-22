package dev.apksim.plugins.ads;

import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Parcel;
import android.os.RemoteException;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.PluginContext;
import java.util.List;
import java.util.UUID;

/**
 * Opt-in GMS Ads plugin ({@code --plugin gms-ads}).
 *
 * <p>Provides {@code IAdvertisingIdService} Binder ({@code com.google.android.gms.ads.identifier.service.START})
 * plus simulated ad fill/no-fill, rewarded ad grant, and UMP consent state via {@code ads} commands.
 */
public final class GmsAdsPlugin implements ApksimPlugin {
  public static final String GMS_PACKAGE = "com.google.android.gms";
  public static final String ACTION_AD_ID = "com.google.android.gms.ads.identifier.service.START";
  public static final String AD_ID_DESCRIPTOR =
      "com.google.android.gms.ads.identifier.internal.IAdvertisingIdService";
  public static final ComponentName AD_ID_COMPONENT =
      new ComponentName(GMS_PACKAGE, "com.google.android.gms.ads.identifier.service.AdvertisingIdService");

  private volatile String advertisingId = "00000000-0000-0000-0000-" + UUID.randomUUID().toString().substring(24);
  private volatile boolean limitAdTracking;
  private volatile boolean fillEnabled = true;
  private volatile String consentStatus = "OBTAINED"; // UNKNOWN | REQUIRED | NOT_REQUIRED | OBTAINED
  private volatile String rewardType = "coins";
  private volatile int rewardAmount = 10;
  private volatile int impressions;
  private volatile int clicks;

  @Override
  public String id() {
    return "gms-ads";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    this.advertisingId = ctx.options().getOrDefault("adId", advertisingId);
    this.limitAdTracking = Boolean.parseBoolean(ctx.options().getOrDefault("limitAdTracking", "false"));
    this.consentStatus = ctx.options().getOrDefault("consent", consentStatus);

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
    si.name = AD_ID_COMPONENT.getClassName();
    si.exported = true;
    si.enabled = true;
    ri.serviceInfo = si;
    ri.filter = new IntentFilter(ACTION_AD_ID);
    ctx.addPackage(pkg, List.of(), List.of(ri));

    ctx.addBoundService(
        AD_ID_COMPONENT,
        i -> i != null && (ACTION_AD_ID.equals(i.getAction()) || AD_ID_COMPONENT.equals(i.getComponent())),
        i -> new AdvertisingIdBinder());
    ctx.addCommand("ads", this::handleCommand);
  }

  @Override
  public void onReset() {
    fillEnabled = true;
    impressions = 0;
    clicks = 0;
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      return "ads adId=" + advertisingId + " lat=" + limitAdTracking
          + " fill=" + fillEnabled + " consent=" + consentStatus
          + " reward=" + rewardAmount + ":" + rewardType
          + " impressions=" + impressions + " clicks=" + clicks;
    }
    return switch (a[1]) {
      case "fill" -> {
        fillEnabled = a.length < 3 || "on".equalsIgnoreCase(a[2]) || "true".equalsIgnoreCase(a[2]);
        yield "ok fill=" + fillEnabled;
      }
      case "lat" -> {
        limitAdTracking = a.length < 3 || "on".equalsIgnoreCase(a[2]) || "true".equalsIgnoreCase(a[2]);
        yield "ok lat=" + limitAdTracking;
      }
      case "consent" -> {
        if (a.length < 3) yield "error: usage: ads consent UNKNOWN|REQUIRED|NOT_REQUIRED|OBTAINED";
        consentStatus = a[2].toUpperCase();
        yield "ok consent=" + consentStatus;
      }
      case "reward" -> {
        if (a.length >= 3) rewardAmount = Integer.parseInt(a[2]);
        if (a.length >= 4) rewardType = a[3];
        yield "ok reward=" + rewardAmount + ":" + rewardType;
      }
      case "impression" -> {
        impressions++;
        yield "ok impressions=" + impressions;
      }
      case "click" -> {
        clicks++;
        yield "ok clicks=" + clicks;
      }
      default -> "error: usage: ads status|fill on|off|lat on|off|consent STATUS|reward AMT [TYPE]|impression|click";
    };
  }

  private final class AdvertisingIdBinder extends Binder {
    AdvertisingIdBinder() {
      attachInterface(null, AD_ID_DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(AD_ID_DESCRIPTOR);
        return true;
      }
      data.enforceInterface(AD_ID_DESCRIPTOR);
      return switch (code) {
        case 1 -> { // getId()
          reply.writeNoException();
          reply.writeString(limitAdTracking ? "00000000-0000-0000-0000-000000000000" : advertisingId);
          yield true;
        }
        case 2 -> { // isLimitAdTrackingEnabled(boolean)
          data.readInt();
          reply.writeNoException();
          reply.writeInt(limitAdTracking ? 1 : 0);
          yield true;
        }
        default -> super.onTransact(code, data, reply, flags);
      };
    }
  }
}
