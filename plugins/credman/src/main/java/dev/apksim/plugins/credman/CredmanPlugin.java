package dev.apksim.plugins.credman;

import android.content.ComponentName;
import android.credentials.ClearCredentialStateRequest;
import android.credentials.CreateCredentialRequest;
import android.credentials.CreateCredentialResponse;
import android.credentials.Credential;
import android.credentials.CredentialOption;
import android.credentials.CredentialProviderInfo;
import android.credentials.GetCredentialRequest;
import android.credentials.GetCredentialResponse;
import android.credentials.IClearCredentialStateCallback;
import android.credentials.ICreateCredentialCallback;
import android.credentials.ICredentialManager;
import android.credentials.IGetCandidateCredentialsCallback;
import android.credentials.IGetCredentialCallback;
import android.credentials.IPrepareGetCredentialCallback;
import android.credentials.ISetEnabledProvidersCallback;
import android.credentials.PrepareGetCredentialResponseInternal;
import android.credentials.RegisterCredentialDescriptionRequest;
import android.credentials.UnregisterCredentialDescriptionRequest;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ICancellationSignal;
import android.os.RemoteException;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.PluginContext;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Opt-in Credential Manager plugin ({@code --plugin credman}).
 *
 * <p>Registers an {@link ICredentialManager} Binder on {@code Context.CREDENTIAL_SERVICE} ("credential")
 * supporting passwords, Passkeys/WebAuthn, Sign in with Google, and Restore Credentials without
 * adding dependencies or shadows to core {@code apksim}.
 */
public final class CredmanPlugin implements ApksimPlugin {
  public static final String TYPE_PASSWORD = "android.credentials.TYPE_PASSWORD_CREDENTIAL";
  public static final String TYPE_PUBLIC_KEY = "androidx.credentials.TYPE_PUBLIC_KEY_CREDENTIAL";
  public static final String TYPE_GOOGLE_ID = "com.google.android.libraries.identity.googleid.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL";
  public static final String TYPE_RESTORE = "androidx.credentials.TYPE_RESTORE_CREDENTIAL";

  private record StoredCredential(String type, String label, Bundle data) {}

  private final List<StoredCredential> store = new CopyOnWriteArrayList<>();
  private volatile String nextOutcome = "ok"; // ok | cancel | error
  private volatile int getCalls;
  private volatile int createCalls;
  private volatile int clearCalls;
  private volatile boolean signedIn;

  @Override
  public String id() {
    return "credman";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    // Optional pre-seeding via --plugin-opt credman.email=... / password=...
    String seedUser = ctx.options().get("user");
    String seedPass = ctx.options().get("password");
    if (seedUser != null && seedPass != null) {
      addPassword(seedUser, seedPass);
    }
    String seedGoogle = ctx.options().get("googleEmail");
    if (seedGoogle != null && !seedGoogle.isEmpty()) {
      addGoogleId(seedGoogle, ctx.options().getOrDefault("googleName", "Test User"));
    }

    ctx.addSystemService("credential", CredentialManagerBinder::new);
    ctx.addCommand("cred", this::handleCommand);
  }

  @Override
  public void onReset() {
    store.clear();
    nextOutcome = "ok";
    getCalls = 0;
    createCalls = 0;
    clearCalls = 0;
    signedIn = false;
  }

  private void addPassword(String id, String password) {
    Bundle b = new Bundle();
    b.putString("androidx.credentials.BUNDLE_KEY_ID", id);
    b.putString("androidx.credentials.BUNDLE_KEY_PASSWORD", password);
    store.add(new StoredCredential(TYPE_PASSWORD, "password:" + id, b));
  }

  private void addPasskey(String rpId, String user) {
    String credId = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(("pk-" + rpId + "-" + user).getBytes(StandardCharsets.UTF_8));
    String authJson = "{\"id\":\"" + credId + "\",\"rawId\":\"" + credId
        + "\",\"type\":\"public-key\",\"response\":{\"clientDataJSON\":\"e30\",\"authenticatorData\":\"e30\",\"signature\":\"e30\"}}";
    Bundle b = new Bundle();
    b.putString("androidx.credentials.BUNDLE_KEY_AUTHENTICATION_RESPONSE_JSON", authJson);
    store.add(new StoredCredential(TYPE_PUBLIC_KEY, "passkey:" + user + "@" + rpId, b));
  }

  private void addGoogleId(String email, String displayName) {
    String header = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
    String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
        ("{\"email\":\"" + email + "\",\"name\":\"" + displayName + "\",\"sub\":\"sim-" + email.hashCode() + "\"}")
            .getBytes(StandardCharsets.UTF_8));
    Bundle b = new Bundle();
    b.putString("com.google.android.libraries.identity.googleid.BUNDLE_KEY_ID", email);
    b.putString("com.google.android.libraries.identity.googleid.BUNDLE_KEY_ID_TOKEN", header + "." + payload + ".");
    b.putString("com.google.android.libraries.identity.googleid.BUNDLE_KEY_DISPLAY_NAME", displayName);
    store.add(new StoredCredential(TYPE_GOOGLE_ID, "google:" + email, b));
  }

  private void addRestore(String json) {
    Bundle b = new Bundle();
    b.putString("androidx.credentials.BUNDLE_KEY_GET_RESTORE_CREDENTIAL_RESPONSE", json);
    store.add(new StoredCredential(TYPE_RESTORE, "restore", b));
  }

  private StoredCredential matchCredential(GetCredentialRequest request) {
    List<CredentialOption> options = request != null ? request.getCredentialOptions() : List.of();
    for (CredentialOption opt : options) {
      String wanted = opt.getType();
      for (StoredCredential c : store) {
        if (c.type().equals(wanted)) return c;
      }
    }
    return store.isEmpty() ? null : store.get(0);
  }

  private String handleCommand(String[] a) {
    if (a.length < 2 || "status".equals(a[1])) {
      return "cred count=" + store.size() + " signedIn=" + signedIn
          + " outcome=" + nextOutcome
          + " gets=" + getCalls + " creates=" + createCalls + " clears=" + clearCalls;
    }
    return switch (a[1]) {
      case "add-password" -> {
        if (a.length < 4) yield "error: usage: cred add-password USER PASSWORD";
        addPassword(a[2], a[3]);
        yield "ok password " + a[2];
      }
      case "add-passkey" -> {
        if (a.length < 4) yield "error: usage: cred add-passkey RPID USER";
        addPasskey(a[2], a[3]);
        yield "ok passkey " + a[3] + "@" + a[2];
      }
      case "add-google" -> {
        if (a.length < 3) yield "error: usage: cred add-google EMAIL [NAME]";
        addGoogleId(a[2], a.length >= 4 ? a[3] : "Test User");
        yield "ok google " + a[2];
      }
      case "add-restore" -> {
        if (a.length < 3) yield "error: usage: cred add-restore JSON";
        addRestore(a[2]);
        yield "ok restore";
      }
      case "list" -> {
        if (store.isEmpty()) yield "cred: empty";
        List<String> labels = new ArrayList<>();
        for (StoredCredential c : store) labels.add(c.label());
        yield "cred: " + String.join(" ", labels);
      }
      case "clear" -> {
        store.clear();
        signedIn = false;
        yield "ok cleared";
      }
      case "next-result" -> {
        if (a.length < 3) yield "error: usage: cred next-result ok|cancel|error";
        nextOutcome = a[2];
        yield "ok outcome=" + nextOutcome;
      }
      default -> "error: usage: cred status|add-password|add-passkey|add-google|add-restore|list|clear|next-result";
    };
  }

  private final class CredentialManagerBinder extends android.os.Binder {
    private static final int TX_EXECUTE_GET_CREDENTIAL = FIRST_CALL_TRANSACTION;
    private static final int TX_EXECUTE_PREPARE_GET_CREDENTIAL = FIRST_CALL_TRANSACTION + 1;
    private static final int TX_EXECUTE_CREATE_CREDENTIAL = FIRST_CALL_TRANSACTION + 2;
    private static final int TX_GET_CANDIDATE_CREDENTIALS = FIRST_CALL_TRANSACTION + 3;
    private static final int TX_CLEAR_CREDENTIAL_STATE = FIRST_CALL_TRANSACTION + 4;
    private static final int TX_SET_ENABLED_PROVIDERS = FIRST_CALL_TRANSACTION + 5;
    private static final int TX_REGISTER_CREDENTIAL_DESCRIPTION = FIRST_CALL_TRANSACTION + 6;
    private static final int TX_UNREGISTER_CREDENTIAL_DESCRIPTION = FIRST_CALL_TRANSACTION + 7;
    private static final int TX_IS_ENABLED_CREDENTIAL_PROVIDER_SERVICE = FIRST_CALL_TRANSACTION + 8;
    private static final int TX_GET_CREDENTIAL_PROVIDER_SERVICES = FIRST_CALL_TRANSACTION + 9;
    private static final int TX_GET_CREDENTIAL_PROVIDER_SERVICES_FOR_TESTING = FIRST_CALL_TRANSACTION + 10;
    private static final int TX_IS_SERVICE_ENABLED = FIRST_CALL_TRANSACTION + 11;

    CredentialManagerBinder() {
      attachInterface(null, ICredentialManager.DESCRIPTOR);
    }

    @Override
    protected boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags)
        throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(ICredentialManager.DESCRIPTOR);
        return true;
      }
      data.enforceInterface(ICredentialManager.DESCRIPTOR);
      switch (code) {
        case TX_EXECUTE_GET_CREDENTIAL -> {
          GetCredentialRequest req = data.readTypedObject(GetCredentialRequest.CREATOR);
          IGetCredentialCallback cb = IGetCredentialCallback.Stub.asInterface(data.readStrongBinder());
          getCalls++;
          if (cb != null) {
            String outcome = nextOutcome;
            if ("cancel".equals(outcome)) {
              cb.onError("android.credentials.GetCredentialException.TYPE_USER_CANCELED", "User canceled");
            } else if ("error".equals(outcome)) {
              cb.onError("android.credentials.GetCredentialException.TYPE_UNKNOWN", "Simulated error");
            } else {
              StoredCredential match = matchCredential(req);
              if (match == null) {
                cb.onError("android.credentials.GetCredentialException.TYPE_NO_CREDENTIAL", "No credentials available");
              } else {
                signedIn = true;
                cb.onResponse(new GetCredentialResponse(new Credential(match.type(), new Bundle(match.data()))));
              }
            }
          }
          reply.writeNoException();
          reply.writeStrongBinder(null);
          return true;
        }
        case TX_EXECUTE_PREPARE_GET_CREDENTIAL -> {
          GetCredentialRequest req = data.readTypedObject(GetCredentialRequest.CREATOR);
          IPrepareGetCredentialCallback prepCb = IPrepareGetCredentialCallback.Stub.asInterface(data.readStrongBinder());
          if (prepCb != null) {
            StoredCredential match = matchCredential(req);
            Set<String> types = match != null ? Set.of(match.type()) : Collections.emptySet();
            prepCb.onResponse(new PrepareGetCredentialResponseInternal(false, types, false, false, null));
          }
          reply.writeNoException();
          reply.writeStrongBinder(null);
          return true;
        }
        case TX_EXECUTE_CREATE_CREDENTIAL -> {
          CreateCredentialRequest req = data.readTypedObject(CreateCredentialRequest.CREATOR);
          ICreateCredentialCallback cb = ICreateCredentialCallback.Stub.asInterface(data.readStrongBinder());
          String callingPkg = data.readString();
          createCalls++;
          if (cb != null) {
            String outcome = nextOutcome;
            if ("cancel".equals(outcome)) {
              cb.onError("android.credentials.CreateCredentialException.TYPE_USER_CANCELED", "User canceled");
            } else if ("error".equals(outcome)) {
              cb.onError("android.credentials.CreateCredentialException.TYPE_UNKNOWN", "Simulated error");
            } else {
              String type = req != null ? req.getType() : TYPE_PASSWORD;
              Bundle reqData = req != null ? req.getCredentialData() : new Bundle();
              Bundle resp = new Bundle();
              if (TYPE_PASSWORD.equals(type)) {
                addPassword(
                    reqData.getString("androidx.credentials.BUNDLE_KEY_ID", "user"),
                    reqData.getString("androidx.credentials.BUNDLE_KEY_PASSWORD", ""));
              } else if (TYPE_PUBLIC_KEY.equals(type)) {
                String regJson = "{\"id\":\"sim-passkey\",\"rawId\":\"sim-passkey\",\"type\":\"public-key\","
                    + "\"response\":{\"clientDataJSON\":\"e30\",\"attestationObject\":\"e30\"}}";
                resp.putString("androidx.credentials.BUNDLE_KEY_REGISTRATION_RESPONSE_JSON", regJson);
                addPasskey("example.com", callingPkg != null ? callingPkg : "user");
              } else if (TYPE_RESTORE.equals(type)) {
                resp.putString("androidx.credentials.BUNDLE_KEY_CREATE_RESTORE_CREDENTIAL_RESPONSE", "{\"restored\":true}");
                addRestore("{\"restored\":true}");
              } else {
                store.add(new StoredCredential(type, "custom:" + type, new Bundle(reqData)));
              }
              signedIn = true;
              cb.onResponse(new CreateCredentialResponse(resp));
            }
          }
          reply.writeNoException();
          reply.writeStrongBinder(null);
          return true;
        }
        case TX_GET_CANDIDATE_CREDENTIALS -> {
          reply.writeNoException();
          reply.writeStrongBinder(null);
          return true;
        }
        case TX_CLEAR_CREDENTIAL_STATE -> {
          data.readTypedObject(ClearCredentialStateRequest.CREATOR);
          IClearCredentialStateCallback cb = IClearCredentialStateCallback.Stub.asInterface(data.readStrongBinder());
          clearCalls++;
          signedIn = false;
          if (cb != null) cb.onSuccess();
          reply.writeNoException();
          reply.writeStrongBinder(null);
          return true;
        }
        case TX_SET_ENABLED_PROVIDERS -> {
          data.createStringArrayList();
          data.createStringArrayList();
          data.readInt();
          ISetEnabledProvidersCallback cb = ISetEnabledProvidersCallback.Stub.asInterface(data.readStrongBinder());
          if (cb != null) cb.onResponse();
          reply.writeNoException();
          return true;
        }
        case TX_REGISTER_CREDENTIAL_DESCRIPTION, TX_UNREGISTER_CREDENTIAL_DESCRIPTION -> {
          reply.writeNoException();
          return true;
        }
        case TX_IS_ENABLED_CREDENTIAL_PROVIDER_SERVICE, TX_IS_SERVICE_ENABLED -> {
          reply.writeNoException();
          reply.writeBoolean(true);
          return true;
        }
        case TX_GET_CREDENTIAL_PROVIDER_SERVICES, TX_GET_CREDENTIAL_PROVIDER_SERVICES_FOR_TESTING -> {
          reply.writeNoException();
          reply.writeTypedList(List.of());
          return true;
        }
        default -> {
          return super.onTransact(code, data, reply, flags);
        }
      }
    }
  }
}
