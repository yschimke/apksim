package dev.apksim;

import android.app.Application;
import android.app.PendingIntent;
import android.credentials.ClearCredentialStateRequest;
import android.credentials.CreateCredentialException;
import android.credentials.CreateCredentialRequest;
import android.credentials.CreateCredentialResponse;
import android.credentials.Credential;
import android.credentials.CredentialOption;
import android.credentials.GetCredentialException;
import android.credentials.GetCredentialRequest;
import android.credentials.GetCredentialResponse;
import android.credentials.IClearCredentialStateCallback;
import android.credentials.ICreateCredentialCallback;
import android.credentials.ICredentialManager;
import android.credentials.IGetCredentialCallback;
import android.credentials.IPrepareGetCredentialCallback;
import android.credentials.PrepareGetCredentialResponseInternal;
import android.os.Bundle;
import android.os.ICancellationSignal;
import android.os.RemoteException;
import dev.apksim.GoogleAccounts.Account;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.robolectric.shadows.ShadowServiceManager;

/**
 * Android's credential service with Google as the one provider: what AndroidX's CredentialManager asks since Android 14.
 * It offers the device's Google accounts and the passwords saved here. No passkeys.
 */
final class CredentialService extends ICredentialManager.Default {
  private static final String GOOGLE = "com.google.android.libraries.identity.googleid.";
  private static final String GOOGLE_ID_TOKEN = GOOGLE + "TYPE_GOOGLE_ID_TOKEN_CREDENTIAL";
  // AndroidX's names of a password's parts
  private static final String USER = "androidx.credentials.BUNDLE_KEY_ID";
  private static final String PASSWORD = "androidx.credentials.BUNDLE_KEY_PASSWORD";

  private final Application app;

  private CredentialService(Application app) {
    this.app = app;
  }

  static void install(Application app) {
    ShadowServiceManager.addBinderService("credential", ICredentialManager.class, new CredentialService(app));
  }

  @Override
  public boolean isServiceEnabled() {
    return true;
  }

  @Override
  public ICancellationSignal executeGetCredential(GetCredentialRequest request, IGetCredentialCallback callback, String pkg)
      throws RemoteException {
    PendingIntent chooser = chooser(request, callback);
    if (chooser == null) callback.onError(GetCredentialException.TYPE_NO_CREDENTIAL, "No credentials available");
    else callback.onPendingIntent(chooser);
    return null;
  }

  /** Whether there is something to offer; the app shows the chooser later, and {@code callback} has its answer. */
  @Override
  public ICancellationSignal executePrepareGetCredential(GetCredentialRequest request, IPrepareGetCredentialCallback prepared,
      IGetCredentialCallback callback, String pkg) throws RemoteException {
    PendingIntent chooser = chooser(request, callback);
    Set<String> types = new HashSet<>();
    for (CredentialOption option : request.getCredentialOptions()) {
      if (chooser != null) types.add(option.getType());
    }
    prepared.onResponse(new PrepareGetCredentialResponseInternal(false, types, false, false, chooser));
    return null;
  }

  /** The screen that offers what the request asks for, null when there is nothing. */
  private PendingIntent chooser(GetCredentialRequest request, IGetCredentialCallback callback) {
    List<Account> offered = new ArrayList<>();
    String client = null;
    String nonce = null;
    for (CredentialOption option : request.getCredentialOptions()) {
      Bundle data = option.getCredentialRetrievalData();
      if (option.getType().equals(Credential.TYPE_PASSWORD_CREDENTIAL)) {
        offered.addAll(GoogleAccounts.passwords(app));
      } else if (option.getType().equals(GOOGLE_ID_TOKEN)) {
        // The option of the "Sign in with Google" button has the same type and other names.
        boolean button = data.containsKey(GOOGLE + "siwg.BUNDLE_KEY_SERVER_CLIENT_ID");
        String names = GOOGLE + (button ? "siwg." : "");
        client = data.getString(names + "BUNDLE_KEY_SERVER_CLIENT_ID");
        nonce = data.getString(names + "BUNDLE_KEY_NONCE");
        boolean known = !button && data.getBoolean(names + "BUNDLE_KEY_FILTER_BY_AUTHORIZED_ACCOUNTS", true);
        offered.addAll(known ? GoogleAccounts.authorized(app) : GoogleAccounts.onDevice());
      } else {
        System.err.println("[apksim] Credential Manager stand-in: nothing to offer for " + option.getType());
      }
    }
    if (offered.isEmpty()) return null;
    String audience = client;
    String asked = nonce;
    return SignInPilot.screen((over, answer) -> AccountChooser.choose(over, app, offered, account -> {
      try {
        if (account == null) callback.onError(GetCredentialException.TYPE_USER_CANCELED, "User cancelled the selector");
        else callback.onResponse(new GetCredentialResponse(credential(account, audience, asked)));
      } catch (RemoteException gone) {
        // Nobody waits for it any more.
      }
    }));
  }

  private Credential credential(Account account, String client, String nonce) {
    Bundle data = new Bundle();
    if (!account.google()) {
      data.putString(USER, account.email());
      data.putString(PASSWORD, account.password());
      return new Credential(Credential.TYPE_PASSWORD_CREDENTIAL, data);
    }
    GoogleAccounts.authorize(app, account);
    data.putString(GOOGLE + "BUNDLE_KEY_ID", account.email());
    data.putString(GOOGLE + "BUNDLE_KEY_ID_TOKEN", GoogleAccounts.idToken(account, client, nonce));
    data.putString(GOOGLE + "BUNDLE_KEY_DISPLAY_NAME", account.name());
    data.putString(GOOGLE + "BUNDLE_KEY_GIVEN_NAME", account.givenName());
    data.putString(GOOGLE + "BUNDLE_KEY_FAMILY_NAME", account.familyName());
    return new Credential(GOOGLE_ID_TOKEN, data);
  }

  @Override
  public ICancellationSignal executeCreateCredential(CreateCredentialRequest request, ICreateCredentialCallback callback,
      String pkg) throws RemoteException {
    Bundle data = request.getCredentialData();
    if (request.getType().equals(Credential.TYPE_PASSWORD_CREDENTIAL) && data.getString(USER) != null) {
      GoogleAccounts.savePassword(app, data.getString(USER), data.getString(PASSWORD));
      callback.onResponse(new CreateCredentialResponse(new Bundle()));
    } else {
      callback.onError(CreateCredentialException.TYPE_NO_CREATE_OPTIONS, "No create options available.");
    }
    return null;
  }

  @Override
  public ICancellationSignal clearCredentialState(ClearCredentialStateRequest request, IClearCredentialStateCallback callback,
      String pkg) throws RemoteException {
    GoogleAccounts.signOut(app);
    callback.onSuccess();
    return null;
  }
}
