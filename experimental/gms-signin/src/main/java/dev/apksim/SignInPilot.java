package dev.apksim;

import static dev.apksim.SafeParcels.*;

import android.app.Activity;
import android.app.Application;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Binder;
import android.os.Parcel;
import android.os.Parcelable;
import dev.apksim.GoogleAccounts.Account;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Opt-in pilot of signing in with Google for unmodified clients ({@code --experimental-gms-signin}), built into
 * {@code work/experimental/gms-signin.jar}: {@code GoogleSignIn}, {@code Identity} (One Tap, authorization, saved
 * passwords) and Credential Manager. The accounts and every token are made up ({@link GoogleAccounts}).
 */
public final class SignInPilot {
  private static final String SIGN_IN = "com.google.android.gms.auth.GOOGLE_SIGN_IN";
  /** Our own, in PendingIntents given to the client: an entry of WAITING. */
  private static final String CONTINUE = "dev.apksim.google.CONTINUE";
  private static final String TICKET = "ticket";
  private static final int ERROR_CANCELED = 13;

  /** What an activity of Play services does once the app starts it. */
  interface Screen {
    void show(Activity over, ExternalBinders.Answer answer);
  }

  private static final Map<Integer, Screen> WAITING = new HashMap<>();
  private static int tickets;
  private static volatile Application app;

  private SignInPilot() {}

  public static void install(Application app) {
    SignInPilot.app = app;
    service(app, "signin.service.", "SignInService", SignInServices.Legacy::new);
    service(app, "identity.service.signin.", "IdentitySignInService", SignInServices.OneTap::new);
    service(app, "identity.service.authorization.", "AuthorizationService", SignInServices.Authorization::new);
    service(app, "identity.service.credentialsaving.", "CredentialSavingService", SignInServices.Saving::new);
    CredentialService.install(app);
    ExternalBinders.registerCommand("google", args -> AccountChooser.command(app, args));
    ExternalBinders.registerActivities((from, intent, answer) -> start(app, from, intent, answer));
  }

  static Application app() {
    return app;
  }

  public static void reset() {
    synchronized (WAITING) {
      WAITING.clear();
    }
    GoogleAccounts.reset();
    AccountChooser.reset();
  }

  private static void service(Application app, String service, String name, Supplier<Binder> binder) {
    String action = "com.google.android.gms.auth.api." + service + "START";
    ComponentName component = new ComponentName(GmsPackages.GMS, "com.google.android.gms.auth.api." + name);
    GmsPackages.install(app, component, action);
    ExternalBinders.registerLasting(component, i -> i != null && action.equals(i.getAction()), i -> binder.get());
  }

  /** A PendingIntent that shows {@code screen} when the app starts it. */
  static PendingIntent screen(Screen screen) {
    int ticket;
    synchronized (WAITING) {
      ticket = ++tickets;
      WAITING.put(ticket, screen);
    }
    return PendingIntent.getActivity(app, ticket,
        new Intent(CONTINUE).setPackage(GmsPackages.GMS).putExtra(TICKET, ticket), PendingIntent.FLAG_IMMUTABLE);
  }

  private static boolean start(Application app, Activity from, Intent intent, ExternalBinders.Answer answer) {
    if (!GmsPackages.GMS.equals(intent.getPackage())) return false;
    if (CONTINUE.equals(intent.getAction())) {
      Screen screen;
      synchronized (WAITING) {
        screen = WAITING.get(intent.getIntExtra(TICKET, 0));
      }
      if (screen == null) return false;
      screen.show(from, answer);
      return true;
    }
    if (!SIGN_IN.equals(intent.getAction())) return false;
    Fields options = optionsOf(intent);
    AccountChooser.choose(from, app, GoogleAccounts.onDevice(), account -> {
      if (account == null) {
        answer.result(Activity.RESULT_CANCELED, new Intent().putExtra("errorCode", ERROR_CANCELED));
        return;
      }
      GoogleAccounts.authorize(app, account);
      answer.result(Activity.RESULT_OK, new Intent().putExtra("signInAccount",
          clientObject(app, "com.google.android.gms.auth.api.signin.SignInAccount", p -> {
            int o = beginSafeParcel(p);
            writeStringField(p, 4, account.email());  // these two are required, and nothing reads them
            writeParcelableField(p, 7, out -> writeAccount(out, account, options));
            writeStringField(p, 8, account.id());
            finishSafeParcel(p, o);
          })));
    });
    return true;
  }

  /** The GoogleSignInOptions in the SignInConfiguration the client starts Play services with, null for none. */
  private static Fields optionsOf(Intent intent) {
    Parcelable config = intent.getParcelableExtra("config", Parcelable.class);
    if (config == null) return null;
    Parcel p = Parcel.obtain();  // (not recycled: the fields are read from it later)
    config.writeToParcel(p, 0);
    p.setDataPosition(0);
    Fields read = read(p);
    return read == null ? null : read.object(5);
  }

  /** A GoogleSignInAccount for GoogleSignInOptions: tokens only when they ask for them. */
  static void writeAccount(Parcel p, Account account, Fields options) {
    List<String> scopes = new ArrayList<>();
    if (options != null) for (Fields scope : options.objects(2)) scopes.add(scope.string(2));
    String client = options == null ? null : options.string(7);
    boolean idToken = options != null && options.integer(4, 0) != 0;
    boolean code = options != null && options.integer(5, 0) != 0;
    GoogleAccounts.writeSignInAccount(p, account, scopes,
        idToken ? GoogleAccounts.idToken(account, client, null) : null, code ? GoogleAccounts.authorizationCode() : null);
  }

  /** An object of a Parcelable class in the app, whose name its library keeps, for an extra the app reads as one. */
  private static Parcelable clientObject(Application app, String name, Consumer<Parcel> writer) {
    Parcel p = Parcel.obtain();
    try {
      writer.accept(p);
      p.setDataPosition(0);
      Object creator = app.getClassLoader().loadClass(name).getField("CREATOR").get(null);
      return (Parcelable) ((Parcelable.Creator<?>) creator).createFromParcel(p);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("the app has no " + name, e);
    } finally {
      p.recycle();
    }
  }

  /** The bytes of an object, as the client reads it from an extra. */
  static byte[] bytes(Consumer<Parcel> writer) {
    Parcel p = Parcel.obtain();
    try {
      writer.accept(p);
      return p.marshall();
    } finally {
      p.recycle();
    }
  }
}
