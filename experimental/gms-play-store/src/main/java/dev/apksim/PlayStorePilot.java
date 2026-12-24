package dev.apksim;

import android.app.Application;
import android.content.ComponentName;
import java.util.function.Supplier;

/**
 * Opt-in pilot of the Play Store for unmodified clients ({@code --experimental-play-store}), built into
 * {@code work/experimental/gms-play-store.jar}: Play Billing, in-app updates, in-app reviews and Play Integrity. Products,
 * purchases, prices, updates and verdicts are made up here.
 */
public final class PlayStorePilot {
  private static volatile Billing billing;
  private static volatile AppUpdates updates;
  private static volatile Reviews reviews;
  private static volatile Integrity integrity;

  private PlayStorePilot() {}

  public static void install(Application app) {
    billing = new Billing(app);
    updates = new AppUpdates(app);
    reviews = new Reviews(app);
    integrity = new Integrity(app);
    service(app, "com.google.android.finsky.billing.iab.InAppBillingService",
        "com.android.vending.billing.InAppBillingService.BIND", BillingService::new);
    service(app, "com.google.android.finsky.installservice.DevTriggeredUpdateService",
        "com.google.android.play.core.install.BIND_UPDATE_SERVICE", AppUpdates.Service::new);
    service(app, "com.google.android.finsky.inappreviewservice.InAppReviewService",
        "com.google.android.finsky.BIND_IN_APP_REVIEW_SERVICE", Reviews.Service::new);
    service(app, "com.google.android.finsky.integrityservice.IntegrityService",
        "com.google.android.play.core.integrityservice.BIND_INTEGRITY_SERVICE", Integrity.Classic::new);
    service(app, "com.google.android.finsky.expressintegrityservice.ExpressIntegrityService",
        "com.google.android.play.core.expressintegrityservice.BIND_EXPRESS_INTEGRITY_SERVICE", Integrity.Standard::new);
    ExternalBinders.registerActivities((from, intent, answer) -> billing.start(from, intent, answer)
        || updates.start(from, intent, answer) || reviews.start(from, intent, answer)
        || integrity.start(from, intent, answer));
    ExternalBinders.registerCommand("billing", args -> billing.command(args));
    ExternalBinders.registerCommand("update", args -> updates.command(args));
    ExternalBinders.registerCommand("review", args -> reviews.command(args));
    ExternalBinders.registerCommand("integrity", args -> integrity.command(args));
  }

  private static void service(Application app, String name, String action, Supplier<GmsBinder> answers) {
    ComponentName service = new ComponentName(GmsPackages.PLAY_STORE, name);
    GmsPackages.install(app, service, action);
    ExternalBinders.registerLasting(service, i -> i != null && action.equals(i.getAction()), i -> answers.get());
  }

  // Of the app as it is: a client keeps its binder from one test to the next.

  static Billing billing() {
    return billing;
  }

  static AppUpdates updates() {
    return updates;
  }

  static Reviews reviews() {
    return reviews;
  }

  static Integrity integrity() {
    return integrity;
  }
}
