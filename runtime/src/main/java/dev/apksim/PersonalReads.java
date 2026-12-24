package dev.apksim;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.robolectric.internal.bytecode.InvokeDynamicSupport;

/**
 * Which code in the app reads personal data: device and SIM ids, accounts, contacts, calendar, call log, messages,
 * location, the clipboard, the list of installed apps. The `reads` command lists the reads by API and place in the app,
 * with the stack that tells a library's from the app's own, and when the first and the last were, so that a reader can
 * say what came before a consent. `--reads` has it on before the app's providers and Application.onCreate.
 *
 * <p>The framework methods in {@link #WATCHED} get a note in front of their call sites (as {@link ServiceReport} does),
 * which passes arguments and answer through unchanged. Off, the sites are bound plainly and nothing is paid.
 */
public final class PersonalReads {
  static final String USAGE = "error: usage: reads [on | off | clear]";

  /** The most places kept, and the stack frames of each. */
  private static final int MAX_KEPT = 500, MAX_FRAMES = 24;

  /** By class, then method: what it reads. A `?` is for {@link #data} to say from the arguments. */
  private static final Map<String, Map<String, String>> WATCHED = Map.of(
      "android.telephony.TelephonyManager", Map.ofEntries(
          Map.entry("getLine1Number", "phone number"), Map.entry("getDeviceId", "device id"), Map.entry("getImei", "device id"),
          Map.entry("getMeid", "device id"), Map.entry("getSubscriberId", "SIM id"), Map.entry("getSimSerialNumber", "SIM id"),
          Map.entry("getAllCellInfo", "location"), Map.entry("requestCellInfoUpdate", "location"), Map.entry("getCellLocation", "location")),
      "android.telephony.SubscriptionManager", Map.of("getPhoneNumber", "phone number"),
      "android.accounts.AccountManager", Map.of("getAccounts", "accounts", "getAccountsByType", "accounts",
          "getAccountsByTypeForPackage", "accounts", "getAccountsByTypeAndFeatures", "accounts"),
      "android.content.ClipboardManager", Map.of("getPrimaryClip", "clipboard", "getText", "clipboard"),
      "android.location.LocationManager", Map.of("getLastKnownLocation", "location", "getLastLocation", "location",
          "getCurrentLocation", "location", "requestLocationUpdates", "location", "requestSingleUpdate", "location"),
      "android.app.ApplicationPackageManager", Map.of("getInstalledPackages", "installed apps", "getInstalledPackagesAsUser", "installed apps",
          "getInstalledApplications", "installed apps", "getInstalledApplicationsAsUser", "installed apps"),
      "android.provider.Settings$Secure", Map.of("getString", "?"),
      "android.content.ContentResolver", Map.of("query", "?"));

  private static volatile boolean on;
  private static final Map<String, Kept> KEPT = new LinkedHashMap<>();

  private PersonalReads() {}

  private static final class Kept {
    final String api, data, detail, thread;
    final List<String> stack;
    final long first = System.currentTimeMillis();
    long last;
    int count;

    Kept(String api, String data, String detail, String thread, List<String> stack) {
      this.api = api;
      this.data = data;
      this.detail = detail;
      this.thread = thread;
      this.stack = stack;
    }
  }

  /** Whether the call sites of a class named [n] must stay ones that can be bound again. */
  public static boolean watches(String n) {
    return WATCHED.containsKey(n);
  }

  static void setOn(boolean value) {
    if (on == value) return;
    on = value;
    InvokeDynamicSupport.rebindWhere(PersonalReads::watches);
  }

  /** [mh], a call site's target, with a note of the call in front; itself when off or the method reads nothing. */
  public static MethodHandle wrap(Class<?> owner, String name, MethodType type, boolean isStatic, MethodHandle mh) {
    if (!on) return mh;
    Map<String, String> methods = WATCHED.get(owner.getName());
    String data = methods == null ? null : methods.get(name);
    if (data == null) return mh;
    try {
      MethodHandle note = MethodHandles.lookup().findStatic(PersonalReads.class, "note",
          MethodType.methodType(void.class, String.class, String.class, Object.class, Object.class));
      note = MethodHandles.insertArguments(note, 0, owner.getSimpleName() + "." + name, data);
      // The first two arguments after the receiver say which provider or setting; a method with fewer has nulls.
      int from = isStatic ? 0 : 1, has = Math.min(2, type.parameterCount() - from);
      for (int i = 2; i > has; i--) note = MethodHandles.insertArguments(note, i - 1, (Object) null);
      if (!isStatic) note = MethodHandles.dropArguments(note, 0, Object.class);
      note = note.asType(MethodType.methodType(void.class, type.parameterList().subList(0, from + has)));
      return MethodHandles.foldArguments(mh.asType(type), note);
    } catch (ReflectiveOperationException | RuntimeException e) {
      return mh;
    }
  }

  @SuppressWarnings("unused")
  private static void note(String api, String data, Object a, Object b) {
    if (!on) return;
    try {
      String detail = null;
      if (data.equals("?")) {
        if (api.startsWith("Secure.")) {
          if (!"android_id".equals(b)) return;
          data = "device id";
          detail = "android_id";
        } else {
          if (!(a instanceof android.net.Uri uri) || (data = data(uri)) == null) return;
          detail = "content://" + uri.getAuthority() + (uri.getPath() == null ? "" : path(uri));
        }
      } else if (a instanceof String s && data.equals("accounts")) {
        detail = s;
      }
      keep(api, data, detail);
    } catch (RuntimeException | LinkageError e) {
      // The app's call goes on whatever becomes of the note.
    }
  }

  private static String data(android.net.Uri uri) {
    String authority = uri.getAuthority();
    if (authority == null) return null;
    return switch (authority) {
      case "com.android.contacts", "contacts" -> "contacts";
      case "com.android.calendar" -> "calendar";
      case "call_log" -> "call log";
      case "sms", "mms", "mms-sms" -> "messages";
      default -> null;
    };
  }

  /** The path without what the app looks up: a number, a name or an address is itself personal. */
  private static String path(android.net.Uri uri) {
    StringBuilder out = new StringBuilder();
    for (String s : uri.getPathSegments()) {
      out.append('/').append(s);
      if (s.equals("filter") || s.equals("lookup") || s.equals("phone_lookup")) {
        if (!s.equals(uri.getLastPathSegment())) out.append("/…");
        break;
      }
    }
    return out.toString();
  }

  private static void keep(String api, String data, String detail) {
    AppStack at = AppStack.of(new Throwable().getStackTrace(), PersonalReads.class.getName()::equals);
    if (at == null) return;
    // One of these that is made of another (getAccounts, of getAccountsByType) is one read, by the name the app calls.
    String called = api;
    for (int i = at.app - 1; i >= 0; i--) {
      String frame = at.stack.get(i);
      int end = frame.indexOf('('), dot = frame.lastIndexOf('.', end);
      Map<String, String> methods = WATCHED.get(frame.substring(0, dot));
      if (methods == null || !methods.containsKey(frame.substring(dot + 1, end))) continue;
      called = frame.substring(frame.lastIndexOf('.', dot - 1) + 1, end).replace("Settings$", "");
      break;
    }
    if (!called.equals(api)) return;
    String key = api + "\n" + detail + "\n" + at.place();
    synchronized (KEPT) {
      Kept k = KEPT.get(key);
      if (k == null) {
        if (KEPT.size() >= MAX_KEPT) return;
        KEPT.put(key, k = new Kept(api, data, detail, Thread.currentThread().getName(), at.first(MAX_FRAMES)));
      }
      k.count++;
      k.last = System.currentTimeMillis();
    }
  }

  static String command(String[] a) {
    if (a.length > 2) return Answers.failed(USAGE);
    switch (a.length == 1 ? "" : a[1]) {
      case "" -> {}
      case "on" -> setOn(true);
      case "off" -> setOn(false);
      case "clear" -> {
        synchronized (KEPT) {
          KEPT.clear();
        }
      }
      default -> {
        return Answers.failed(USAGE);
      }
    }
    try {
      JSONArray reads = new JSONArray();
      synchronized (KEPT) {
        for (Kept k : KEPT.values()) {
          JSONObject o = new JSONObject().put("api", k.api).put("data", k.data);
          if (k.detail != null) o.put("detail", k.detail);
          reads.put(o.put("count", k.count).put("firstMs", k.first).put("lastMs", k.last).put("thread", k.thread)
              .put("stack", new JSONArray(k.stack)));
        }
      }
      return new JSONObject().put("on", on).put("reads", reads).toString();
    } catch (org.json.JSONException e) {
      throw new IllegalStateException(e);
    }
  }
}
