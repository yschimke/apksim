package dev.apksim;

import android.app.Application;
import android.content.ComponentName;

/**
 * Opt-in pilot of the Play Store for unmodified clients ({@code --experimental-play-store}), built into
 * {@code work/experimental/gms-play-store.jar}: Play Billing. Products, purchases and prices are made up here.
 */
public final class PlayStorePilot {
  private static final String BILLING = "com.android.vending.billing.InAppBillingService.BIND";
  private static volatile Billing billing;

  private PlayStorePilot() {}

  public static void install(Application app) {
    billing = new Billing(app);
    ComponentName service = new ComponentName(GmsPackages.PLAY_STORE, "com.google.android.finsky.billing.iab.InAppBillingService");
    GmsPackages.install(app, service, BILLING);
    ExternalBinders.registerLasting(service, i -> i != null && BILLING.equals(i.getAction()), i -> new BillingService());
    ExternalBinders.registerActivities((from, intent, answer) -> billing.start(from, intent, answer));
    ExternalBinders.registerCommand("billing", args -> billing.command(args));
  }

  /** Of the app as it is: a client keeps its binder from one test to the next. */
  static Billing billing() {
    return billing;
  }
}
