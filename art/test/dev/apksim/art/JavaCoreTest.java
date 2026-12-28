package dev.apksim.art;

import dev.apksim.dex.DexFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** java.*, javax.* and SQLite as an app sees them (testapks/java-core-fixture, which asserts for itself). */
public final class JavaCoreTest {
  public static void main(String[] args) throws Exception {
    Vm vm = new Vm(List.of(new DexFile(ByteBuffer.wrap(Files.readAllBytes(Path.of("testapks/java-core-fixture/java-core.dex"))))), "fixture");
    int failed = 0;
    try (var databases = vm.framework.database; var threads = vm.threads) {
      Vm.Obj context = vm.allocate("Landroid/content/Context;");
      for (String part : args.length > 0 ? args : new String[]{"Sql", "Host", "More", "Icu", "Units", "Rest", "Sys", "Markup", "Rows", "Net"}) {
        try { vm.callStatic("Lfixture/" + part + ";", "run", "(Landroid/content/Context;)V", context); }
        catch (Vm.Thrown e) {
          failed++;
          if (Boolean.getBoolean("apksim.art.trace")) e.printStackTrace();
          System.out.println(part + ": " + vm.framework.stackTrace(e.value));
        }
      }
    }
    if (failed > 0) throw new AssertionError(failed + " parts failed");
    System.out.println("Java core and SQLite checks passed");
  }
}
