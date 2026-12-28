package dev.apksim.art;

import dev.apksim.dex.DexFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Language semantics against what a JVM answered for the same source (testapks/vm-fixture). */
public final class VmTest {
  private static final String OWNER = "Lfixture/Semantics;";

  static Vm vm() throws Exception { return vm("vm"); }

  static Vm vm(String dex) throws Exception {
    return new Vm(List.of(new DexFile(ByteBuffer.wrap(Files.readAllBytes(Path.of("testapks/vm-fixture/" + dex + ".dex"))))), "fixture");
  }

  static void expect(String expected, Object actual, String what) {
    if (expected.equals(actual)) return;
    String[] want = expected.split(" "), got = String.valueOf(actual).split(" ");
    for (int i = 0; i < Math.max(want.length, got.length); i++) {
      String a = i < want.length ? want[i] : "nothing", b = i < got.length ? got[i] : "nothing";
      if (!a.equals(b)) throw new AssertionError(what + ", word " + i + ": expected " + a + ", got " + b);
    }
  }

  private static void check(Vm vm, List<String> lines, int rounds) throws Exception {
    try (var threads = vm.threads) {
      expect(lines.get(0), vm.callStatic(OWNER, "once", "()Ljava/lang/String;"), "once");
      for (int i = 1; i <= rounds; i++)
        expect(lines.get(1), vm.callStatic(OWNER, "run", "()Ljava/lang/String;"), "round " + i);
      for (int i = 0; i < 5; i++)
        expect(lines.get(2), vm.callStatic(OWNER, "threads", "()Ljava/lang/String;"), "threads");
      if (vm.instructions() < 100_000L * rounds / 40) throw new AssertionError("lost instruction counts");
    }
  }

  public static void main(String[] args) throws Exception {
    List<String> lines = Files.readAllLines(Path.of("testapks/vm-fixture/expected.txt"));
    int rounds = args.length > 0 ? Integer.parseInt(args[0]) : 60;
    check(vm("vm"), lines, rounds);
    check(vm("dynamic"), lines, rounds); // lambdas and string templates as call sites
    System.out.println("ART language semantics passed");
  }
}
