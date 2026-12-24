package dev.apksim;

import static dev.apksim.SafeParcels.beginSafeParcel;
import static dev.apksim.SafeParcels.finishSafeParcel;
import static dev.apksim.SafeParcels.writeIntField;
import static dev.apksim.SafeParcels.writeParcelableField;
import static dev.apksim.SafeParcels.writeStringField;

import android.app.Activity;
import android.app.Application;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Opt-in pilot of Google Pay and Google Wallet for unmodified clients ({@code --experimental-gms-wallet}), built into
 * {@code work/experimental/gms-wallet.jar}: {@code PaymentsClient}, its button and its callbacks, and
 * {@code PayClient}'s passes. The card and every token are made up: nothing is charged, and nothing goes to the network.
 */
public final class WalletPilot {
  private static final String USAGE = "usage: pay | pay ready on|off | pay sheet ask|ok|cancel|error [CODE] | pay card NETWORK [LAST4]"
      + " | pay token TEXT|default | pay passes on|off|ask|ok|cancel|error";
  private static final int INTERNAL_ERROR = 8;

  /** How a screen goes: a question to the user, or its end without one. */
  record How(String name, int error) {
    static final How OK = new How("ok", 0);
    static final How CANCEL = new How("cancel", 0);

    boolean ask() {
      return name.equals("ask");
    }

    boolean canceled() {
      return name.equals("cancel");
    }

    @Override
    public String toString() {
      return error == 0 ? name : name + " " + error;
    }
  }

  private static volatile Application app;
  private static volatile boolean ready;
  private static volatile boolean passesAvailable;
  private static volatile How sheet;  // null until the command says
  private static volatile How passes;
  private static volatile String network;
  private static volatile String last4;
  private static volatile String token;  // null for the usual one
  private static volatile int paid;
  private static final List<String> saved = new ArrayList<>();

  private WalletPilot() {}

  public static void install(Application app) {
    WalletPilot.app = app;
    ready = true;
    passesAvailable = true;
    sheet = null;
    passes = null;
    network = "VISA";
    last4 = "1111";
    token = null;
    paid = 0;
    synchronized (saved) {
      saved.clear();
    }
    service(app, "com.google.android.gms.wallet.service.BIND", "com.google.android.gms.wallet.service.WalletService", () -> new WalletService(app));
    service(app, "com.google.android.gms.pay.service.THIRD_PARTY", "com.google.android.gms.pay.service.ThirdPartyPayService", WalletPasses::new);
    // By which PayClient.getProductName says Google Wallet.
    GmsPackages.installActivity(app, "com.google.android.gms.pay.WalletBrand", "com.google.android.gms.pay.brand.WALLET");
    ModuleLoader.offer(app, "com.google.android.gms.wallet_dynamite");
    ExternalBinders.registerCommand("pay", WalletPilot::command);
    ExternalBinders.registerActivities(Screens::start);
  }

  public static void reset() {
    Screens.reset();
  }

  private static void service(Application app, String action, String name, Supplier<Binder> binder) {
    ComponentName component = new ComponentName(GmsPackages.GMS, name);
    GmsPackages.install(app, component, action);
    ExternalBinders.registerLasting(component, i -> i != null && action.equals(i.getAction()), i -> binder.get());
  }

  static PendingIntent screen(Screens.Screen screen) {
    return Screens.pending(app, screen);
  }

  /** Play services on a watch refuses every isReadyToPay. */
  static boolean onWatch(Application app) {
    return app.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH);
  }

  static boolean ready() {
    return ready;
  }

  static boolean passesAvailable() {
    return passesAvailable;
  }

  static How sheet() {
    return set(sheet);
  }

  static How passes() {
    return set(passes);
  }

  private static How set(How how) {
    return how != null ? how : TestActivities.testRun() ? How.OK : new How("ask", 0);
  }

  static String network() {
    return network;
  }

  static String last4() {
    return last4;
  }

  static String token() {
    return token;
  }

  static synchronized void paid() {
    paid++;
  }

  static void saved(List<String> passes) {
    synchronized (saved) {
      saved.addAll(passes);
    }
  }

  /** The screen of getPaymentCardRecognitionIntent, whose camera sees the number every test card list begins with. */
  static void scanCard(Activity over, ExternalBinders.Answer answer) {
    How how = sheet();
    if (how.ask()) {
      Sheet.<How>show(over, (s, done) -> s.setTitle("Scan a card (made up)").setMessage("4111 1111 1111 1111, 12/2030")
          .setPositiveButton("Use this card", (d, w) -> done.accept(How.OK))
          .setNegativeButton("Cancel", (d, w) -> done.accept(null)),
          chosen -> scanned(chosen, answer));
    } else {
      scanned(how, answer);
    }
  }

  private static void scanned(How how, ExternalBinders.Answer answer) {
    if (how == null || how.canceled() || how.error() != 0) {
      answer.result(Activity.RESULT_CANCELED, new Intent());
      return;
    }
    answer.result(Activity.RESULT_OK, new Intent().putExtra("com.google.android.gms.wallet.PaymentCardRecognitionResult", SafeParcels.bytes(p -> {
      int o = beginSafeParcel(p);
      writeStringField(p, 1, "4111111111111111");
      writeParcelableField(p, 2, out -> {
        int date = beginSafeParcel(out);
        writeIntField(out, 1, 12);
        writeIntField(out, 2, 2030);
        finishSafeParcel(out, date);
      });
      finishSafeParcel(p, o);
    })));
  }

  private static String command(String[] a) {
    if (a.length == 1) {
      synchronized (saved) {
        return "ready=" + (ready ? "on" : "off") + " sheet=" + sheet() + " card=" + network + " " + last4 + " token="
            + (token == null ? "default" : token) + " paid=" + paid + " passes=" + (passesAvailable ? passes() : "off") + " saved=" + saved;
      }
    }
    if (a.length < 3) return Answers.failed(USAGE);
    String value = a[2];
    switch (a[1]) {
      case "ready" -> {
        if (a.length > 3 || !value.equals("on") && !value.equals("off")) return Answers.failed(USAGE);
        ready = value.equals("on");
      }
      case "sheet" -> {
        How how = how(value, a.length == 4 ? a[3] : null);
        if (how == null || a.length > 4) return Answers.failed(USAGE);
        sheet = how;
      }
      case "passes" -> {
        if (a.length > 3) return Answers.failed(USAGE);
        if (!value.equals("on") && !value.equals("off")) {
          How how = how(value, null);
          if (how == null) return Answers.failed(USAGE);
          passes = how;
        }
        passesAvailable = !value.equals("off");
      }
      case "card" -> {
        if (a.length > 4 || a.length == 4 && !a[3].matches("[0-9]{4}")) return Answers.failed(USAGE);
        network = value.toUpperCase(Locale.ROOT);
        if (a.length == 4) last4 = a[3];
      }
      case "token" -> token = value.equals("default") && a.length == 3 ? null : String.join(" ", List.of(a).subList(2, a.length));
      default -> {
        return Answers.failed(USAGE);
      }
    }
    return "ok";
  }

  /** Null for one that is not known. */
  private static How how(String name, String code) {
    if (name.equals("error") && (code == null || code.matches("[1-9][0-9]{0,4}"))) {
      return new How(name, code == null ? INTERNAL_ERROR : Integer.parseInt(code));
    }
    return code == null && List.of("ask", "ok", "cancel").contains(name) ? new How(name, 0) : null;
  }
}
