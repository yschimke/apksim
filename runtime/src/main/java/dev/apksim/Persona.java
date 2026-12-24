package dev.apksim;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAccountManager;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowTelephonyManager;

/**
 * Whose device it is: a Google account, a phone number, ids, a clipboard and contacts, from a JSON file that `--persona
 * FILE` has in place before the app's providers and Application.onCreate, and `persona load FILE` later:
 *
 * <pre>{"name": "Ada", "account": "ada@example.com", "phone": "+15550100", "imei": "…", "subscriberId": "…",
 * "androidId": "…", "clipboard": "…", "contacts": [{"name": "Bob", "phone": "+15550101", "email": "bob@example.com"}]}</pre>
 *
 * Every key may be left out; without the option the device is nobody's, as before (no account, no number, and no
 * contacts provider). What a device guards with a permission is guarded here too. The account is one that the app may
 * see, as after the account picker: a device hides those of others.
 */
final class Persona {
  static final String USAGE = "error: usage: persona [load FILE | clear]";
  private static final Set<String> KEYS =
      Set.of("name", "account", "phone", "imei", "subscriberId", "androidId", "clipboard", "contacts");
  private static final Set<String> CONTACT_KEYS = Set.of("name", "phone", "email");

  private static JSONObject current;
  /** The persona's android_id, or null, and the install's own meanwhile. */
  private static volatile String androidId, installId;
  /** The clip the persona came with, or null. */
  private static ClipData clip;

  private Persona() {}

  /** `--persona`, whose file the launcher has looked for. One that is not right is said in the log, and the launch goes on without it. */
  static void atLaunch(Application app, String file) {
    try {
      load(app, file);
    } catch (IOException | JSONException | IllegalArgumentException e) {
      System.err.println("[apksim] --persona " + file + ": " + e.getMessage());
    }
  }

  static String command(Application app, String[] a) {
    try {
      if (a.length > 2 && a[1].equals("load")) {
        load(app, Storage.absolute(String.join(" ", Arrays.asList(a).subList(2, a.length))).toString());
      } else if (a.length == 2 && a[1].equals("clear")) {
        put(app, new JSONObject());
        current = null;
      } else if (a.length != 1) {
        return Answers.failed(USAGE);
      }
      return current == null ? "{}" : current.toString();
    } catch (IOException e) {
      return Answers.failed("error: cannot read " + e.getMessage());
    } catch (JSONException | IllegalArgumentException e) {
      return Answers.failed("error: " + e.getMessage());
    }
  }

  private static void load(Application app, String file) throws IOException, JSONException {
    JSONObject persona = new JSONObject(Files.readString(Path.of(file)));
    known(persona, KEYS, "a persona");
    JSONArray contacts = persona.optJSONArray("contacts");
    if (contacts == null && persona.has("contacts")) throw new IllegalArgumentException("contacts is a list");
    for (int i = 0; contacts != null && i < contacts.length(); i++) {
      known(contacts.getJSONObject(i), CONTACT_KEYS, "a contact");
      if (contacts.getJSONObject(i).optString("name").isEmpty()) throw new IllegalArgumentException("a contact needs a name");
    }
    put(app, persona);
    current = persona;
  }

  private static void known(JSONObject o, Set<String> keys, String what) {
    for (Iterator<String> it = o.keys(); it.hasNext(); ) {
      String key = it.next();
      if (!keys.contains(key)) throw new IllegalArgumentException(what + " has no " + key + " (" + String.join(", ", new java.util.TreeSet<>(keys)) + ")");
    }
  }

  /** All of [persona] in place of the one before; a key it lacks is as on a device of nobody's. */
  private static void put(Application app, JSONObject persona) {
    ShadowAccountManager accounts = Shadow.extract(app.getSystemService(AccountManager.class));
    if (current != null && current.has("account")) app.getSystemService(AccountManager.class).removeAccountExplicitly(google(current));
    if (persona.has("account")) accounts.addAccount(google(persona));

    ShadowTelephonyManager phone = Shadow.extract(app.getSystemService(TelephonyManager.class));
    phone.setLine1Number(text(persona, "phone"));
    phone.setImei(text(persona, "imei"));
    phone.setDeviceId(text(persona, "imei"));
    phone.setSubscriberId(text(persona, "subscriberId"));

    String id = Settings.Secure.getString(app.getContentResolver(), Settings.Secure.ANDROID_ID);
    String own = installId(id);
    if (own == null) own = InstallState.slotAndroidId();  // at launch, which gives the install its id a little later
    if (persona.has("androidId")) {
      installId = own;
      androidId = text(persona, "androidId");
      Settings.Secure.putString(app.getContentResolver(), Settings.Secure.ANDROID_ID, androidId);
    } else if (androidId != null) {
      Settings.Secure.putString(app.getContentResolver(), Settings.Secure.ANDROID_ID, own);
      androidId = null;
    }

    ClipboardManager clipboard = app.getSystemService(ClipboardManager.class);
    if (persona.has("clipboard")) {
      clip = ClipData.newPlainText("text", text(persona, "clipboard"));
      clipboard.setPrimaryClip(clip);
    } else if (clip != null) {
      ClipData now = clipboard.getPrimaryClip();  // the app or a person may have copied something since
      if (now != null && now.getItemCount() == 1 && clip.getItemAt(0).getText().equals(now.getItemAt(0).getText())) clipboard.clearPrimaryClip();
      clip = null;
    }
    PersonaContacts contacts = persona.has("contacts") || persona.has("name") ? new PersonaContacts(persona) : null;
    for (String authority : PersonaContacts.AUTHORITIES) {
      if (contacts != null) ShadowContentResolver.registerProviderInternal(authority, contacts);
      else if (current != null) ShadowContentResolver.registerProviderInternal(authority, null);
    }
  }

  /** The install's own android_id where it is the persona's now: what the data slot keeps (SlotDevice). */
  static String installId(String now) {
    String persona = androidId;
    return persona != null && persona.equals(now) ? installId : now;
  }

  private static Account google(JSONObject persona) {
    return new Account(text(persona, "account"), "com.google");
  }

  static String text(JSONObject o, String key) {
    return o.has(key) && !o.isNull(key) ? o.optString(key) : null;
  }
}
