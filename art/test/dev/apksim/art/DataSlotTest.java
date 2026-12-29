package dev.apksim.art;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Every VM here has its own in-memory filesystem. Only an ART slot can move bytes between them. */
public final class DataSlotTest {
  private static final String ROOT = "/data/user/0/check.client/", PREFS = "Landroid/content/SharedPreferences;";
  private static final String DB = "Landroid/database/sqlite/SQLiteDatabase";

  private static void expect(Object got, Object want) {
    if (!Objects.deepEquals(got, want)) throw new AssertionError(got + " != " + want);
  }

  private static Vm guest() {
    Vm vm = new Vm(List.of(), "check.client");
    vm.network = false;
    return vm;
  }

  private static Object prefs(Vm vm) {
    return vm.call(vm.allocate("Landroid/content/Context;"), "getSharedPreferences", "(Ljava/lang/String;I)" + PREFS, "settings", 0);
  }

  private static Object database(Vm vm) {
    return vm.call(vm.allocate("Landroid/content/Context;"), "openOrCreateDatabase",
        "(Ljava/lang/String;I" + DB + "$CursorFactory;)" + DB + ";", "data.db", 0, null);
  }

  private static void write(boolean sql) throws Exception {
    Vm vm = guest();
    try (var db = vm.framework.database; var slot = DataSlot.open(vm, "test", false); var threads = vm.threads) {
      DataSlot.seed(vm, List.of("files/folder/config=text:message", "files/blob=AAEC",
          "shared_prefs/settings.xml=text:<map><int name=\"count\" value=\"42\"/></map>"),
          List.of("/sdcard/Download/config=text:hello"));
      expect(vm.call(prefs(vm), "getInt", "(Ljava/lang/String;I)I", "count", 0), 42);
      String editor = "Landroid/content/SharedPreferences$Editor;";
      Object edit = vm.call(prefs(vm), "edit", "()" + editor);
      vm.call(edit, "putString", "(Ljava/lang/String;Ljava/lang/String;)" + editor, "text", "a & <b>");
      vm.call(edit, "putLong", "(Ljava/lang/String;J)" + editor, "time", 123456789012345L);
      expect(vm.call(edit, "commit", "()Z"), 1);
      if (sql) {
        Object database = database(vm);
        vm.call(database, "enableWriteAheadLogging", "()Z");
        for (String statement : List.of("create table sample (value int)", "insert into sample values (23)"))
          vm.call(database, "execSQL", "(Ljava/lang/String;)V", statement);
        vm.call(database, "beginTransaction", "()V");
        vm.call(database, "execSQL", "(Ljava/lang/String;)V", "insert into sample values (99)");
        // Leave the transaction open. Only the committed row may reach the next VM.
      }
      try (var out = vm.storage.create(ROOT + "files/big")) {
        out.write(new byte[1 << 20]);
        out.write(47);
      }
      vm.storage.mode(ROOT + "files/blob", 0400);
      Vm second = guest();
      try (var other = DataSlot.open(second, "test", true)) {
        expect(second.storage.present(ROOT + "files/blob"), false);
        DataSlot.seed(second, List.of("files/other=text:next slot"), List.of());
      }
    }
  }

  private static void read(boolean sql) throws Exception {
    Vm vm = guest();
    try (var db = vm.framework.database; var slot = DataSlot.open(vm, "test", false); var threads = vm.threads) {
      expect(vm.storage.present(ROOT + "files/other"), false);
      expect(vm.storage.read(ROOT + "files/blob"), new byte[]{0, 1, 2});
      expect(vm.storage.info(ROOT + "files/blob").mode(), 0400);
      expect(vm.storage.read(ROOT + "files/big")[1 << 20], (byte) 47);
      expect(new String(vm.storage.read("/sdcard/Download/config")), "hello");
      expect(vm.call(prefs(vm), "getString", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", "text", null), "a & <b>");
      expect(vm.call(prefs(vm), "getLong", "(Ljava/lang/String;J)J", "time", 0L), 123456789012345L);
      if (sql) {
        Object statement = vm.call(database(vm), "compileStatement", "(Ljava/lang/String;)Landroid/database/sqlite/SQLiteStatement;",
            "select sum(value) from sample");
        expect(vm.call(statement, "simpleQueryForLong", "()J"), 23L);
        vm.call(statement, "close", "()V");
      }
    }
  }

  private static void reject(Vm vm, String slots) throws IOException {
    try (var slot = DataSlot.open(vm, slots, false)) { throw new AssertionError("accepted " + slots); }
    catch (IOException | IllegalArgumentException expected) {}
  }

  public static void main(String[] args) throws Exception {
    Path tmp = Files.createTempDirectory("art-slot-test");
    String old = System.setProperty("apksim.state", tmp.toString());
    try {
      boolean sql = DataSlotTest.class.getResource("Sqlite.class") != null;
      write(sql);
      read(sql);
      Vm vm = guest();
      try (var slot = DataSlot.open(vm, "test", true)) {
        expect(vm.storage.present(ROOT + "files/blob"), false);
        expect(vm.storage.present("/storage/emulated/0/Download/config"), false);
        expect(vm.call(prefs(vm), "contains", "(Ljava/lang/String;)Z", "count"), 0);
      }
      reject(guest(), "instance");
      reject(guest(), "../bad");
      Path folder = tmp.resolve("cache/art-data/pkg-check.client");
      Files.write(folder.resolve("test-0.bin"), new byte[]{1, 2});
      reject(guest(), "test");
      if (!System.getProperty("os.name").startsWith("Windows")) {
        Path untouched = Files.writeString(tmp.resolve("untouched"), "original");
        Files.createSymbolicLink(folder.resolve("linked-0.bin"), untouched);
        Files.createSymbolicLink(folder.resolve("marker-0.lock"), untouched);
        reject(guest(), "linked");
        reject(guest(), "marker");
        expect(Files.readString(untouched), "original");
      }
      System.out.println("DataSlotTest: passed (SQLite " + sql + ")");
    } finally {
      if (old == null) System.clearProperty("apksim.state"); else System.setProperty("apksim.state", old);
      try (var paths = Files.walk(tmp)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
      }
    }
  }
}
