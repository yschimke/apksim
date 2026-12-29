package dev.apksim.art;

import dev.apksim.dex.DexFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Initializers that wait for threads, allocations that fail, absent parents and ended threads, against a JVM's answers. */
public final class FaultsTest {
  private static final String OWNER = "Lfaults/Faults;", TEXT = "Ljava/lang/String;",
      LOAD = "(Ljava/lang/String;)Ljava/lang/Class;";

  public static void main(String[] args) throws Exception {
    Path folder = Path.of("testapks/vm-fixture");
    List<String> lines = Files.readAllLines(folder.resolve("faults.txt"));
    Vm vm = new Vm(List.of(new DexFile(ByteBuffer.wrap(Files.readAllBytes(folder.resolve("faults.dex"))))), "fixture");
    int wrong = 0;
    try (var workers = vm.threads) {
      for (int i = 0; i < lines.size(); i++) {
        String got;
        try { got = (String) vm.callStatic(OWNER, "run", "(I)" + TEXT, i); }
        catch (Throwable t) { got = "ESCAPED " + t; }
        if (!got.equals(lines.get(i))) {
          System.err.println("part " + i + "\n  JVM    " + lines.get(i) + "\n  engine " + got);
          wrong++;
        }
      }
      workers.checkFailure();
      // A loader says that a class without its superclass is not found, and keeps the reason. The same holds for code
      // the app loads itself.
      Object child = vm.construct("Ldalvik/system/InMemoryDexClassLoader;", "(Ljava/nio/ByteBuffer;Ljava/lang/ClassLoader;)V",
          ByteBuffer.wrap(Files.readAllBytes(folder.resolve("faults.dex"))), vm.loaders.boot());
      for (Object loader : new Object[]{vm.loaders.app(), child}) {
        vm.call(loader, "loadClass", LOAD, "faults.Faults$Present");
        try {
          vm.call(loader, "loadClass", LOAD, "faults.Faults$Child");
          throw new AssertionError("loaded a class without its superclass");
        } catch (Vm.Thrown t) {
          if (!(t.value instanceof ClassNotFoundException e && e.getSuppressed().length == 1
              && e.getSuppressed()[0] instanceof NoClassDefFoundError why && why.getMessage().equals("faults.MissingLib"))) throw t;
        }
      }
    }
    if (wrong != 0) throw new AssertionError(wrong + " answers differ from the JVM's");
    System.out.println("ART faults passed");
  }
}
