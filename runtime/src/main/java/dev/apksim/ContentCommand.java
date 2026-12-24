package dev.apksim;

import android.app.Application;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowContentResolver;

/**
 * Asks a content provider: the `content` control command, as the app itself and with JSON for an answer, and
 * `adb shell content`, as the shell user and in the words of a device's. Both run away from the main thread, as a
 * provider's calls from another process do (but for a test's executeShellCommand, which runs where the test does).
 */
final class ContentCommand {
  private static final String USAGE = "error: usage: content query|insert|update|delete URI [columns=A:B] [where=W] [args=BASE64_OF_A_JSON_ARRAY]"
      + " [sort=S] [limit=N] [values=BASE64_OF_A_JSON_OBJECT] (%20 for a space in the words after URI)";
  private static final int LIMIT = 200;

  private ContentCommand() {}

  // ---------------------------------------------------------------------------------------------- the control command

  static void answer(Application app, Control.Pending p) {
    Thread t = new Thread(() -> {
      try {
        p.finish(run(app.getContentResolver(), p.args).toString());
      } catch (Usage e) {
        p.fail(e.getMessage());
      } catch (Throwable e) {
        p.fail("error: content: " + AppData.oneLine(e));
      }
    }, "apksim-content");
    t.setDaemon(true);
    t.start();
  }

  private static final class Usage extends RuntimeException {
    Usage(String answer) {
      super(answer);
    }
  }

  private static JSONObject run(ContentResolver resolver, String[] a) throws JSONException {
    if (a.length < 3) throw new Usage(USAGE);
    String op = a[1];
    Uri uri = Uri.parse(a[2]);  // its own %20 stays one
    String[] columns = null;
    String where = null;
    String[] args = null;
    String sort = null;
    int limit = LIMIT;
    ContentValues values = null;
    for (int i = 3; i < a.length; i++) {
      int at = a[i].indexOf('=');
      String name = at < 0 ? "" : a[i].substring(0, at);
      String value = a[i].substring(at + 1);
      String of = switch (name) {
        case "columns", "sort", "limit" -> "query";
        case "where", "args" -> "query update delete";
        case "values" -> "insert update";
        default -> throw new Usage(USAGE);
      };
      if (!Arrays.asList(of.split(" ")).contains(op)) throw new Usage(USAGE);
      switch (name) {
        case "columns" -> columns = AppData.plain(value).split(":");
        case "where" -> where = AppData.plain(value);
        case "sort" -> sort = AppData.plain(value);
        case "limit" -> {
          if (!value.matches("\\d{1,9}")) throw new Usage(USAGE);
          limit = Integer.parseInt(value);
        }
        case "args" -> args = strings(json(value));
        default -> values = values(json(value));
      }
    }
    if (!op.matches("query|insert|update|delete")) throw new Usage(USAGE);
    if (!provided(uri)) throw new Usage("error: no provider answers " + uri);
    switch (op) {
      case "query" -> {
        try (Cursor c = resolver.query(uri, columns, where, args, sort)) {
          if (c == null) throw new Usage("error: the provider answered " + uri + " with no cursor");
          return AppData.rows(c, limit, new JSONObject().put("count", c.getCount()));
        }
      }
      case "insert" -> {
        if (values == null) throw new Usage(USAGE);
        Uri made = resolver.insert(uri, values);
        return new JSONObject().put("uri", made == null ? JSONObject.NULL : made.toString());
      }
      case "update" -> {
        if (values == null) throw new Usage(USAGE);
        return new JSONObject().put("updated", resolver.update(uri, values, where, args));
      }
      case "delete" -> {
        return new JSONObject().put("deleted", resolver.delete(uri, where, args));
      }
      default -> throw new Usage(USAGE);
    }
  }

  /**
   * Whether a provider answers this URI. Without one Robolectric's resolver makes up an answer (a new row's URI, one row
   * changed), and one with another scheme would be a file of the computer's.
   */
  private static boolean provided(Uri uri) {
    return ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()) && uri.getAuthority() != null && ShadowContentResolver.getProvider(uri) != null;
  }

  private static String json(String base64) {
    try {
      return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      throw new Usage(USAGE);
    }
  }

  private static String[] strings(String json) {
    try {
      JSONArray given = new JSONArray(json);
      String[] all = new String[given.length()];
      for (int i = 0; i < all.length; i++) all[i] = given.isNull(i) ? null : given.getString(i);
      return all;
    } catch (JSONException e) {
      throw new Usage(USAGE);
    }
  }

  /** A number, a string, true, false and null as they are; `{"base64":...}` is a blob. */
  private static ContentValues values(String json) {
    try {
      JSONObject given = new JSONObject(json);
      ContentValues values = new ContentValues();
      for (Iterator<String> names = given.keys(); names.hasNext(); ) {
        String name = names.next();
        Object v = given.get(name);
        if (v == JSONObject.NULL) values.putNull(name);
        else if (v instanceof Boolean b) values.put(name, b);
        else if (v instanceof Integer n) values.put(name, n);
        else if (v instanceof Long n) values.put(name, n);
        else if (v instanceof Number n) values.put(name, n.doubleValue());
        else if (v instanceof JSONObject o) values.put(name, Base64.getDecoder().decode(o.getString("base64")));
        else values.put(name, v.toString());
      }
      return values;
    } catch (JSONException | IllegalArgumentException e) {
      throw new Usage(USAGE);
    }
  }

  // ---------------------------------------------------------------------------------------------- adb shell content

  /** What `content` prints on a device, where it runs as the shell user: a provider that is not exported refuses it. */
  static int shell(Application app, List<String> a, OutputStream out) throws IOException {
    Shell command;
    try {
      command = new Shell(app, a, out);
    } catch (IllegalArgumentException e) {
      print(out, "[ERROR] " + e.getMessage() + "\n\n" + SHELL_USAGE);
      return 1;
    }
    // The provider sees who calls, as on a device.
    ShadowBinder.CallingIdentity before = ShadowBinder.setCallingIdentityForCurrentThread(ShadowBinder.CallingIdentity.newBuilder()
        .setUid(android.os.Process.SHELL_UID).setPid((int) ProcessHandle.current().pid()).setUserHandle(android.os.Process.myUserHandle()).build());
    try {
      command.run();
      return 0;
    } catch (RuntimeException | FileNotFoundException e) {
      print(out, "Error while accessing provider:" + authority(a) + "\n" + e + "\n");
      return 1;
    } finally {
      ShadowBinder.setCallingIdentityForCurrentThread(before);
    }
  }

  private static final String SHELL_USAGE = """
      usage: content [subcommand] [options]

      usage: content insert --uri <URI> --bind <BINDING> [--bind <BINDING>...]
      usage: content update --uri <URI> [--where <WHERE>] --bind <BINDING> [--bind <BINDING>...]
      usage: content delete --uri <URI> [--where <WHERE>]
      usage: content query --uri <URI> [--projection <PROJECTION>] [--where <WHERE>] [--sort <SORT_ORDER>]
      usage: content call --uri <URI> --method <METHOD> [--arg <ARG>] [--extra <BINDING>...]
      usage: content read --uri <URI>
      usage: content gettype --uri <URI>
        <BINDING> is <COLUMN_NAME>:<TYPE>:<COLUMN_VALUE> with TYPE b, s, i, l, f, d or n
      """;

  private static void print(OutputStream out, String s) throws IOException {
    out.write(s.getBytes(StandardCharsets.UTF_8));
  }

  private static String authority(List<String> a) {
    int at = a.indexOf("--uri");
    String uri = at < 0 || at + 1 == a.size() ? null : a.get(at + 1);
    return uri == null ? null : Uri.parse(uri).getAuthority();
  }

  private static final class Shell {
    private final Application app;
    private final OutputStream out;
    private final String op;
    private Uri uri;
    private String where;
    private String sort;
    private String[] projection;
    private String method;
    private String arg;
    private final List<String[]> binds = new ArrayList<>();
    private final List<String[]> extras = new ArrayList<>();

    Shell(Application app, List<String> a, OutputStream out) {
      this.app = app;
      this.out = out;
      op = a.isEmpty() ? "" : a.get(0);
      String takes = switch (op) {
        case "insert" -> "--bind";
        case "update" -> "--where --bind";
        case "delete" -> "--where";
        case "query" -> "--projection --where --sort";
        case "call" -> "--method --arg --extra";
        case "read", "gettype" -> "";
        default -> throw new IllegalArgumentException("Unsupported operation: " + op);
      };
      for (int i = 1; i < a.size(); i++) {
        String o = a.get(i);
        if (!o.equals("--uri") && !o.equals("--user") && !Arrays.asList(takes.split(" ")).contains(o)) {
          throw new IllegalArgumentException("Unsupported argument: " + o);
        }
        if (++i == a.size()) throw new IllegalArgumentException("No value for argument: " + o);
        String v = a.get(i);
        switch (o) {
          case "--uri" -> uri = Uri.parse(v);
          case "--where" -> where = v;
          case "--sort" -> sort = v;
          case "--projection" -> projection = v.split("[:]+");
          case "--method" -> method = v;
          case "--arg" -> arg = v;
          case "--bind" -> binds.add(binding(v));
          case "--extra" -> extras.add(binding(v));
          default -> { }  // --user: there is one
        }
      }
      if (uri == null) throw new IllegalArgumentException("Content provider URI not specified. Did you specify --uri argument?");
      if (takes.contains("--bind") && binds.isEmpty()) throw new IllegalArgumentException("Bindings not specified. Did you specify --bind argument(s)?");
      if (op.equals("call") && method == null) throw new IllegalArgumentException("Content provider method not specified.");
    }

    /** NAME:TYPE:VALUE; the value may have colons, and `n` has none. */
    private static String[] binding(String s) {
      String[] parts = s.split(":", 3);
      if (parts.length < 2 || parts[0].isEmpty() || !parts[1].matches("[bsilfdn]") || parts.length < 3 && !parts[1].equals("n")) {
        throw new IllegalArgumentException("Binding not well formed: " + s);
      }
      return parts;
    }

    void run() throws IOException {
      reachable();
      ContentResolver resolver = app.getContentResolver();
      switch (op) {
        case "insert" -> resolver.insert(uri, values());
        case "update" -> resolver.update(uri, values(), where, null);
        case "delete" -> resolver.delete(uri, where, null);
        case "query" -> {
          try (Cursor c = resolver.query(uri, projection, where, null, sort)) {
            rows(c);
          }
        }
        case "gettype" -> print(out, "Result: " + resolver.getType(uri) + "\n");
        case "read" -> {
          try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) throw new FileNotFoundException("the provider opened nothing for " + uri);
            in.transferTo(out);
          }
        }
        default -> {
          Bundle result = resolver.call(uri, method, arg, extras());
          if (result != null) result.size();  // unparcels it, so that it prints its entries
          print(out, "Result: " + result + "\n");
        }
      }
    }

    private void reachable() {
      if (!provided(uri)) throw new IllegalStateException("Could not find provider: " + uri.getAuthority());
      ProviderInfo info = app.getPackageManager().resolveContentProvider(uri.getAuthority(), 0);
      if (info == null || info.exported) return;  // one of apksim's own is in no manifest
      throw new SecurityException("Permission Denial: opening provider " + info.name + " from (null) (pid=" + ProcessHandle.current().pid()
          + ", uid=2000) that is not exported from UID " + info.applicationInfo.uid);
    }

    private void rows(Cursor c) throws IOException {
      if (c == null || !c.moveToFirst()) {
        print(out, "No result found.\n");
        return;
      }
      int row = 0;
      do {
        StringBuilder line = new StringBuilder("Row: ").append(row++).append(' ');
        for (int i = 0; i < c.getColumnCount(); i++) {
          if (i > 0) line.append(", ");
          line.append(c.getColumnName(i)).append('=').append(switch (c.getType(i)) {
            case Cursor.FIELD_TYPE_NULL -> "NULL";
            case Cursor.FIELD_TYPE_BLOB -> "BLOB";
            case Cursor.FIELD_TYPE_FLOAT -> String.valueOf(c.getFloat(i));
            case Cursor.FIELD_TYPE_INTEGER -> String.valueOf(c.getLong(i));
            default -> c.getString(i);
          });
        }
        print(out, line.append('\n').toString());
      } while (c.moveToNext());
    }

    private ContentValues values() {
      ContentValues values = new ContentValues();
      for (String[] b : binds) {
        switch (b[1]) {
          case "b" -> values.put(b[0], Boolean.parseBoolean(b[2]));
          case "i", "l" -> values.put(b[0], Long.parseLong(b[2]));
          case "f", "d" -> values.put(b[0], Double.parseDouble(b[2]));
          case "n" -> values.putNull(b[0]);
          default -> values.put(b[0], b[2]);
        }
      }
      return values;
    }

    private Bundle extras() {
      if (extras.isEmpty()) return null;
      Bundle bundle = new Bundle();
      for (String[] b : extras) {
        switch (b[1]) {
          case "b" -> bundle.putBoolean(b[0], Boolean.parseBoolean(b[2]));
          case "i" -> bundle.putInt(b[0], Integer.parseInt(b[2]));
          case "l" -> bundle.putLong(b[0], Long.parseLong(b[2]));
          case "f" -> bundle.putFloat(b[0], Float.parseFloat(b[2]));
          case "d" -> bundle.putDouble(b[0], Double.parseDouble(b[2]));
          case "n" -> bundle.putString(b[0], null);
          default -> bundle.putString(b[0], b[2]);
        }
      }
      return bundle;
    }
  }
}
