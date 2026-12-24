package dev.apksim;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteCursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteProgram;
import android.database.sqlite.SQLiteStatement;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The `db`, `prefs` and `datastore` commands: what the running app keeps in SQLite, SharedPreferences and Preferences
 * DataStore, read and changed as Android Studio's Database Inspector does it. The answers are JSON on one line.
 *
 * <p>A database that the app has open is asked through the app's own SQLiteDatabase, so rows still in its WAL and databases
 * in memory are there; another is opened from its file, for the one statement. Preferences go through the app's own
 * SharedPreferences, so its listeners hear of a change. DataStore keeps its own copy in memory and has no way to be told,
 * so its files are only read.
 */
final class AppData {
  private static final String DB_USAGE = "error: usage: db [NAME [write] [limit=N] [args=BASE64_OF_A_JSON_ARRAY] SQL|sql=BASE64]";
  private static final String PREFS_USAGE =
      "error: usage: prefs [get NAME|set NAME KEY boolean|int|long|float|string|set VALUE|remove NAME KEY|clear NAME] (%20 for a space in a name, a key or a value)";
  private static final int LIMIT = 200;
  private static final String MEMORY = ":memory:";
  private static final String[] BESIDE = {"-journal", "-wal", "-shm", "-mj", ".lck"};

  private AppData() {}

  /** Runs `db` on a thread of its own: a transaction of the app's may hold the database, and wait for the main thread. */
  static void db(Application app, Control.Pending p) {
    Thread t = new Thread(() -> {
      try {
        p.finish(db(app, p.args));
      } catch (Usage e) {
        p.fail(e.getMessage());
      } catch (Throwable e) {
        p.fail("error: db: " + oneLine(e));
      }
    }, "apksim-db");
    t.setDaemon(true);
    t.start();
  }

  /** What was asked is wrong; the message is the answer. */
  private static final class Usage extends RuntimeException {
    Usage(String answer) {
      super(answer);
    }
  }

  private static String oneLine(Throwable e) {
    return String.valueOf(e.getMessage() == null ? e : e.getMessage()).replaceAll("\\s*\\R\\s*", " ");
  }

  // ---------------------------------------------------------------------------------------------- SQLite

  /** A database that the app has open (`live`) or has a file of, or both. */
  private record Database(String name, File file, SQLiteDatabase live) {}

  private static String db(Context app, String[] a) throws JSONException {
    if (a.length == 1) {
      JSONArray all = new JSONArray();
      for (Database d : databases(app).values()) all.put(describe(d));
      return new JSONObject().put("databases", all).toString();
    }
    Database d = find(app, plain(a[1]));
    boolean write = false;
    int limit = LIMIT;
    Object[] args = {};
    String sql = null;
    for (int i = 2; i < a.length && sql == null; i++) {
      if (a[i].equals("write")) write = true;
      else if (a[i].startsWith("limit=")) limit = number(a[i].substring("limit=".length()));
      else if (a[i].startsWith("args=")) args = args(text64(a[i].substring("args=".length())));
      else if (a[i].startsWith("sql=")) sql = text64(a[i].substring("sql=".length()));
      else sql = String.join(" ", Arrays.copyOfRange(a, i, a.length));
    }
    if (sql == null) {
      if (a.length > 2) throw new Usage(DB_USAGE);
      return describe(d).toString();
    }
    return run(d, sql, args, limit, write).toString();
  }

  private static int number(String s) {
    if (!s.matches("\\d{1,9}")) throw new Usage(DB_USAGE);
    return Integer.parseInt(s);
  }

  private static String text64(String s) {
    try {
      return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      throw new Usage(DB_USAGE);
    }
  }

  /** By number, so that a name stays one database's while others come and go. */
  private static final Map<SQLiteDatabase, Integer> IN_MEMORY = new java.util.WeakHashMap<>();
  private static int inMemory;

  private static synchronized String inMemory(SQLiteDatabase db) {
    int number = IN_MEMORY.computeIfAbsent(db, k -> inMemory++);
    return MEMORY + (number == 0 ? "" : number);
  }

  /** The open ones first, then the files that nobody has open. */
  private static Map<String, Database> databases(Context app) {
    Map<String, Database> all = new LinkedHashMap<>();
    File dir = app.getDatabasePath("x").getParentFile();
    java.nio.file.Path device = SlotDevice.currentDir();
    for (SQLiteDatabase db : open()) {
      String path = db.getPath();
      if (path == null || path.isEmpty() || path.equals(MEMORY)) {
        String name = inMemory(db);
        all.put(name, new Database(name, null, db));
        continue;
      }
      File file = new File(path);
      if (device != null && file.toPath().startsWith(device)) continue;  // MediaStore's, which on a device is another process's
      String name = dir.equals(file.getParentFile()) ? file.getName() : path;
      all.putIfAbsent(name, new Database(name, file, db));
    }
    File[] files = dir.listFiles(f -> f.isFile() && Arrays.stream(BESIDE).noneMatch(f.getName()::endsWith));
    if (files == null) return all;
    Arrays.sort(files);
    for (File f : files) all.putIfAbsent(f.getName(), new Database(f.getName(), f, null));
    return all;
  }

  /** What `dumpsys dbinfo` goes by. */
  @SuppressWarnings("unchecked")
  private static List<SQLiteDatabase> open() {
    try {
      java.lang.reflect.Method m = SQLiteDatabase.class.getDeclaredMethod("getActiveDatabases");
      m.setAccessible(true);
      List<SQLiteDatabase> open = new ArrayList<>((List<SQLiteDatabase>) m.invoke(null));
      open.removeIf(db -> !db.isOpen());
      return open;
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Database find(Context app, String name) {
    Map<String, Database> all = databases(app);
    Database d = all.get(name);
    // As adb names it (databases/x.db, /data/data/PKG/databases/x.db), or by its file's name where there is one of that.
    if (d == null) {
      String file = new File(name).getName();
      List<Database> of = all.values().stream().filter(o -> o.file != null && o.file.getName().equals(file)).toList();
      if (of.size() == 1) d = of.get(0);
    }
    if (d == null) throw new Usage("error: no database " + name + (all.isEmpty() ? " (the app has none)" : " (there are " + String.join(", ", all.keySet()) + ")"));
    return d;
  }

  private interface Work<R> {
    R on(SQLiteDatabase db) throws JSONException;
  }

  private static <R> R with(Database d, boolean write, Work<R> work) throws JSONException {
    if (d.live != null) return work.on(d.live);
    int mode = write ? SQLiteDatabase.OPEN_READWRITE : SQLiteDatabase.OPEN_READONLY;
    if (write && wal(d.file)) mode |= SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING;
    // Its own corruption handler: the default one deletes the file.
    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(d.file.getPath(), null, mode | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        broken -> { })) {
      return work.on(db);
    }
  }

  private static boolean beside(File file, String ending) {
    return new File(file.getPath() + ending).exists();
  }

  /** Whether the file says WAL, by its header: opened without the flag, it would be changed to another journal. */
  private static boolean wal(File file) {
    byte[] header = new byte[19];
    try (java.io.InputStream in = Files.newInputStream(file.toPath())) {
      return in.readNBytes(header, 0, header.length) == header.length && header[18] == 2;
    } catch (IOException e) {
      return false;
    }
  }

  private static JSONObject describe(Database d) throws JSONException {
    JSONObject o = new JSONObject().put("name", d.name).put("open", d.live != null);
    if (d.file == null) o.put("inMemory", true);
    else o.put("path", d.file.getPath()).put("size", d.file.length());
    try {
      return with(d, false, db -> {
        o.put("version", db.getVersion());
        JSONArray tables = new JSONArray();
        try (Cursor c = db.rawQuery("SELECT type, name, sql FROM sqlite_master WHERE type IN ('table', 'view') ORDER BY name", null)) {
          while (c.moveToNext()) {
            String name = c.getString(1);
            if (name.equals("room_master_table")) o.put("room", true);
            tables.put(new JSONObject().put("name", name).put("type", c.getString(0)).put("sql", c.getString(2)).put("columns", columns(db, name)));
          }
        }
        return o.put("tables", tables);
      });
    } catch (RuntimeException e) {  // encrypted, or not a database: the others are still told
      return o.put("error", oneLine(e));
    }
  }

  private static JSONArray columns(SQLiteDatabase db, String table) throws JSONException {
    JSONArray all = new JSONArray();
    // cid, name, type, notnull, dflt_value, pk
    try (Cursor c = db.rawQuery("PRAGMA table_info(" + DatabaseUtils.sqlEscapeString(table) + ")", null)) {
      while (c.moveToNext()) {
        JSONObject column = new JSONObject().put("name", c.getString(1)).put("type", c.getString(2)).put("notNull", c.getInt(3) != 0);
        if (!c.isNull(4)) column.put("default", c.getString(4));
        if (c.getInt(5) > 0) column.put("primaryKey", c.getInt(5));
        all.put(column);
      }
    } catch (RuntimeException e) {  // a view of a table that is gone, or of a function that the app adds
      return all;
    }
    return all;
  }

  private static JSONObject run(Database d, String sql, Object[] args, int limit, boolean write) throws JSONException {
    boolean reads = Sql.reads(sql);
    if (!reads && !write) throw new Usage("error: this may change the database: `db NAME write SQL` runs it");
    if (Sql.first(sql).matches("BEGIN|COMMIT|END|ROLLBACK|SAVEPOINT|RELEASE|ATTACH|DETACH")) {
      // It would hold the app's connection when this command is long over.
      throw new Usage("error: each command is a transaction of its own: no BEGIN, COMMIT, SAVEPOINT or ATTACH");
    }
    if (!reads && d.live == null && (beside(d.file, "-wal") || beside(d.file, "-shm"))) {
      // Another SQLite in this process (Room's bundled driver, SQLCipher) does not see this one's locks, nor this one its.
      throw new Usage("error: " + d.name + " has a -wal file and is not open through android.database.sqlite: the app may have it open with an SQLite of its own, so it is only read");
    }
    JSONObject o = new JSONObject().put("name", d.name).put("live", d.live != null);
    return with(d, !reads, db -> {
      int type = DatabaseUtils.getSqlStatementType(sql);
      if (reads || type == DatabaseUtils.STATEMENT_PRAGMA) {  // one that sets something answers with a row too
        // rawQuery would bind each argument as text.
        SQLiteDatabase.CursorFactory bound = (at, driver, table, query) -> {
          bind(query, args);
          return new SQLiteCursor(driver, table, query);
        };
        try (Cursor c = db.rawQueryWithFactory(bound, sql, null, null)) {
          return rows(c, limit, o);
        }
      }
      if (type != DatabaseUtils.STATEMENT_UPDATE) {
        try (SQLiteStatement s = db.compileStatement(sql)) {
          bind(s, args);
          s.execute();
        }
        return o;
      }
      // In a transaction, so that last_insert_rowid() is asked on the connection that did it.
      db.beginTransactionNonExclusive();
      try (SQLiteStatement s = db.compileStatement(sql)) {
        bind(s, args);
        int changes = s.executeUpdateDelete();
        o.put("changes", changes);
        if (changes > 0 && Sql.first(sql).matches("INSERT|REPLACE")) o.put("lastInsertRowId", DatabaseUtils.longForQuery(db, "SELECT last_insert_rowid()", null));
        db.setTransactionSuccessful();
      } finally {
        db.endTransaction();
      }
      return o;
    });
  }

  private static JSONObject rows(Cursor c, int limit, JSONObject o) throws JSONException {
    JSONArray rows = new JSONArray();
    while (rows.length() < limit && c.moveToNext()) {
      JSONArray row = new JSONArray();
      for (int i = 0; i < c.getColumnCount(); i++) {
        row.put(switch (c.getType(i)) {
          case Cursor.FIELD_TYPE_NULL -> JSONObject.NULL;
          case Cursor.FIELD_TYPE_INTEGER -> c.getLong(i);
          case Cursor.FIELD_TYPE_FLOAT -> Double.isFinite(c.getDouble(i)) ? (Object) c.getDouble(i) : String.valueOf(c.getDouble(i));
          case Cursor.FIELD_TYPE_BLOB -> new JSONObject().put("base64", Base64.getEncoder().encodeToString(c.getBlob(i)));
          default -> c.getString(i);
        });
      }
      rows.put(row);
    }
    boolean more = rows.length() == limit && c.moveToNext();
    o.put("columns", new JSONArray(Arrays.asList(c.getColumnNames()))).put("rows", rows);
    return more ? o.put("truncated", true) : o;
  }

  /** What a statement is, by its words. Android's classes are not needed here, so ControlCheck asks it on a plain JVM. */
  static final class Sql {
    /** Without comments, and without the empty statements that SQLite skips at the start. */
    static String bare(String sql) {
      return sql.replaceAll("(?s)--[^\\n]*|/\\*.*?(\\*/|$)", " ").replaceFirst("^[\\s;]+", "").trim();
    }

    static String first(String sql) {
      return bare(sql).replaceFirst("(?s)\\W.*", "").toUpperCase(Locale.ROOT);
    }

    /** Whether a statement changes nothing for certain. A WITH may end in an UPDATE, and a PRAGMA may set what it names. */
    static boolean reads(String sql) {
      String s = bare(sql).toUpperCase(Locale.ROOT);
      return switch (first(sql)) {
        case "SELECT", "VALUES" -> true;
        // Not a PRAGMA's: SQLite sets a flag while it compiles the statement.
        case "EXPLAIN" -> s.matches("(?s)EXPLAIN\\s+(QUERY\\s+PLAN\\s+)?(SELECT|VALUES|WITH|INSERT|REPLACE|UPDATE|DELETE)\\b.*");
        // The whole text: what looks like a comment may be in a literal, and hide the rest.
        case "WITH" -> !sql.toUpperCase(Locale.ROOT).matches("(?s).*\\b(INSERT|UPDATE|DELETE|REPLACE)\\b.*");
        case "PRAGMA" -> s.matches("(?s)PRAGMA\\s+(\\w+\\.)?("
            + "(TABLE_INFO|TABLE_XINFO|INDEX_INFO|INDEX_XINFO|INDEX_LIST|FOREIGN_KEY_LIST|FOREIGN_KEY_CHECK|INTEGRITY_CHECK|QUICK_CHECK)\\s*(\\([^()]*\\))?"
            + "|TABLE_LIST|DATABASE_LIST|USER_VERSION|SCHEMA_VERSION|JOURNAL_MODE|FOREIGN_KEYS|PAGE_COUNT|PAGE_SIZE|ENCODING|COMPILE_OPTIONS)\\s*;?");
        default -> false;
      };
    }
  }

  /** A number stays a number, `{"base64":...}` is a blob, true and false are 1 and 0. */
  private static Object[] args(String json) {
    try {
      JSONArray given = new JSONArray(json);
      Object[] args = new Object[given.length()];
      for (int i = 0; i < args.length; i++) {
        Object v = given.get(i);
        args[i] = v == JSONObject.NULL ? null : v instanceof Boolean b ? (Object) (b ? 1L : 0L) : v instanceof Integer n ? (Object) n.longValue()
            : v instanceof JSONObject o ? Base64.getDecoder().decode(o.getString("base64")) : v;
      }
      return args;
    } catch (JSONException | IllegalArgumentException e) {
      throw new Usage(DB_USAGE);
    }
  }

  private static void bind(SQLiteProgram to, Object[] args) {
    for (int i = 0; i < args.length; i++) DatabaseUtils.bindObjectToProgram(to, i + 1, args[i]);
  }

  // ---------------------------------------------------------------------------------------------- SharedPreferences

  /** Main thread, where the app's listeners expect to be called. */
  static String prefs(Context app, String[] a) throws JSONException {
    String op = a.length > 1 ? a[1] : "";
    boolean right = switch (op) {
      case "" -> true;
      case "get", "clear" -> a.length == 3;
      case "remove" -> a.length == 4;
      case "set" -> a.length >= 5;
      default -> false;
    };
    if (!right) return Answers.failed(PREFS_USAGE);
    Set<String> names = names(new File(app.getDataDir(), "shared_prefs"), ".xml");
    if (op.isEmpty()) {
      JSONObject all = new JSONObject();
      for (String name : names) all.put(name, entries(app.getSharedPreferences(name, Context.MODE_PRIVATE).getAll()));
      return all.toString();
    }
    String name = plain(a[2]);
    if (name.indexOf('/') >= 0) return Answers.failed("error: a preferences name has no /: " + name);
    if (!op.equals("set") && !names.contains(name)) {
      return Answers.failed("error: no preferences " + name + (names.isEmpty() ? " (the app has none)" : " (there are " + String.join(", ", names) + ")"));
    }
    SharedPreferences prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE);
    if (op.equals("get")) return entries(prefs.getAll()).toString();
    SharedPreferences.Editor to = prefs.edit();
    switch (op) {
      case "clear" -> to.clear();
      case "remove" -> to.remove(plain(a[3]));
      default -> {
        String key = plain(a[3]), value = plain(String.join(" ", Arrays.copyOfRange(a, 5, a.length)));
        try {
          switch (a[4]) {
            case "boolean" -> {
              if (!value.matches("true|false")) return Answers.failed("error: a boolean is true or false, not " + value);
              to.putBoolean(key, value.equals("true"));
            }
            case "int" -> to.putInt(key, Integer.parseInt(value));
            case "long" -> to.putLong(key, Long.parseLong(value));
            case "float" -> to.putFloat(key, Float.parseFloat(value));
            case "string" -> to.putString(key, value);
            case "set" -> {
              JSONArray given = new JSONArray(value);
              Set<String> strings = new LinkedHashSet<>();
              for (int i = 0; i < given.length(); i++) strings.add(given.getString(i));
              to.putStringSet(key, strings);
            }
            default -> {
              return Answers.failed(PREFS_USAGE);
            }
          }
        } catch (NumberFormatException | JSONException e) {
          return Answers.failed("error: " + value + " is no " + (a[4].equals("set") ? "JSON array of strings" : a[4]));
        }
      }
    }
    boolean[] written = new boolean[1];
    Crashes.app(() -> { written[0] = to.commit(); });  // calls the app's listeners: what one throws is the app's crash
    return written[0] ? "ok" : Answers.failed("error: the preferences could not be written");
  }

  /** The files of a folder with that ending, without it. */
  private static Set<String> names(File dir, String ending) {
    Set<String> names = new TreeSet<>();
    String[] files = dir.list();
    if (files != null) for (String f : files) if (f.endsWith(ending)) names.add(f.substring(0, f.length() - ending.length()));
    return names;
  }

  /** `%20` for a space, which ends a word of a command; a `%` with no two digits of hex after it is itself. */
  static String plain(String word) {
    if (word.indexOf('%') < 0) return word;
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    byte[] b = word.getBytes(StandardCharsets.UTF_8);
    for (int i = 0; i < b.length; i++) {
      int high = i + 2 < b.length && b[i] == '%' ? Character.digit(b[i + 1], 16) : -1, low = high < 0 ? -1 : Character.digit(b[i + 2], 16);
      if (low < 0) {
        out.write(b[i]);
      } else {
        out.write(high << 4 | low);
        i += 2;
      }
    }
    return out.toString(StandardCharsets.UTF_8);
  }

  /** SharedPreferences takes null for a key and in a set. */
  private static List<Object> sorted(Set<?> of) {
    List<Object> all = new ArrayList<>(of);
    all.sort(java.util.Comparator.comparing(String::valueOf));
    return all;
  }

  private static JSONObject entries(Map<String, ?> all) throws JSONException {
    JSONObject o = new JSONObject();
    for (Object each : sorted(all.keySet())) {
      String key = (String) each;
      Object v = all.get(key);
      String type = v instanceof Set ? "set" : v == null ? "string" : v instanceof byte[] ? "bytes" : v.getClass().getSimpleName().toLowerCase(Locale.ROOT).replace("integer", "int");
      Object value = v instanceof Set<?> s ? new JSONArray(sorted(s)) : v instanceof byte[] b ? Base64.getEncoder().encodeToString(b)
          : v instanceof Number n && !Double.isFinite(n.doubleValue()) ? v.toString()
          : v instanceof Float f ? Double.valueOf(f.toString()) : v == null ? JSONObject.NULL : v;  // 0.1f is 0.1 to who reads it
      o.put(String.valueOf(key), new JSONObject().put("type", type).put("value", value));
    }
    return o;
  }

  // ---------------------------------------------------------------------------------------------- DataStore

  static String datastore(Context app, String[] a) throws JSONException, IOException {
    File dir = new File(app.getFilesDir(), "datastore");
    String ending = ".preferences_pb";
    Set<String> names = names(dir, ending);
    JSONObject all = new JSONObject();
    if (a.length > 2) return Answers.failed("error: usage: datastore [NAME]");
    if (a.length == 2) {
      String name = plain(a[1]);
      if (name.endsWith(ending)) name = name.substring(0, name.length() - ending.length());
      if (!names.contains(name)) return Answers.failed("error: no DataStore " + name + (names.isEmpty() ? " (the app has none)" : " (there are " + String.join(", ", names) + ")"));
      return entries(preferences(new File(dir, name + ending))).toString();
    }
    for (String name : names) {
      try {
        all.put(name, entries(preferences(new File(dir, name + ending))));
      } catch (IOException e) {
        all.put(name, new JSONObject().put("error", oneLine(e)));
      }
    }
    return all.toString();
  }

  /** A field of a protobuf message: a number, or bytes. */
  private record Field(int number, long value, ByteBuffer bytes) {}

  /** androidx.datastore's preferences.proto: PreferenceMap { map&lt;string, Value&gt; preferences = 1 }. */
  private static Map<String, Object> preferences(File file) throws IOException {
    Map<String, Object> all = new LinkedHashMap<>();
    try {
      for (Field entry : fields(ByteBuffer.wrap(Files.readAllBytes(file.toPath())))) {
        if (entry.number != 1) continue;
        String key = "";
        Object value = null;
        for (Field f : fields(entry.bytes)) {
          if (f.number == 1) key = string(f.bytes);
          else if (f.number == 2) for (Field v : fields(f.bytes)) value = value(v);
        }
        all.put(key, value);
      }
    } catch (RuntimeException e) {
      throw new IOException(file.getName() + " is not a Preferences DataStore's", e);
    }
    return all;
  }

  private static Object value(Field v) {
    return switch (v.number) {
      case 1 -> v.value != 0;
      case 2 -> Float.intBitsToFloat((int) v.value);
      case 3 -> (int) v.value;
      case 4 -> v.value;
      case 5 -> string(v.bytes);
      case 6 -> {
        Set<String> strings = new LinkedHashSet<>();
        for (Field s : fields(v.bytes)) strings.add(string(s.bytes));
        yield strings;
      }
      case 7 -> Double.longBitsToDouble(v.value);
      case 8 -> {
        byte[] b = new byte[v.bytes.remaining()];
        v.bytes.duplicate().get(b);
        yield b;
      }
      default -> null;
    };
  }

  private static String string(ByteBuffer b) {
    return StandardCharsets.UTF_8.decode(b.duplicate()).toString();
  }

  private static List<Field> fields(ByteBuffer in) {
    List<Field> all = new ArrayList<>();
    in = in.duplicate().order(ByteOrder.LITTLE_ENDIAN);
    while (in.hasRemaining()) {
      long tag = varint(in);
      int number = (int) (tag >>> 3);
      switch ((int) tag & 7) {
        case 0 -> all.add(new Field(number, varint(in), null));
        case 1 -> all.add(new Field(number, in.getLong(), null));
        case 5 -> all.add(new Field(number, in.getInt(), null));
        case 2 -> {
          int length = Math.toIntExact(varint(in));
          all.add(new Field(number, 0, in.slice(in.position(), length)));
          in.position(in.position() + length);
        }
        default -> throw new IllegalArgumentException("wire type " + (tag & 7));
      }
    }
    return all;
  }

  private static long varint(ByteBuffer in) {
    long v = 0;
    for (int shift = 0; shift < 64; shift += 7) {
      byte b = in.get();
      v |= (long) (b & 0x7f) << shift;
      if (b >= 0) return v;
    }
    throw new IllegalArgumentException("a varint of over 64 bits");
  }
}
