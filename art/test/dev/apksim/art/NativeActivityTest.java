package dev.apksim.art;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

/** Run the no-DEX fixture only in the ARM64 interpreter, even on an ARM host. */
public final class NativeActivityTest {
  private static final Path APK = Path.of("testapks/nativeactivity-fixture/nativeactivity-fixture.apk");

  private static void run(boolean enabled) throws Exception {
    Apk archive = Apk.read(APK);
    Vm vm = new Vm(archive.files(), archive.manifest().packageName());
    vm.network = false;
    vm.resources.configure(APK, "en-US");
    vm.framework.manifest = archive.manifest();
    vm.framework.device("phone");
    if (enabled) vm.natives.enable(APK, true);
    try (var databases = vm.framework.database; var threads = vm.threads) {
      vm.framework.application(null);
      vm.framework.launch(archive.manifest().activity(null));
      for (int i = 0; i < 100 && !vm.framework.finished(); i++) vm.framework.tick();
      if (!vm.framework.finished()) throw new AssertionError("NativeActivity did not finish");
    }
  }

  public static void main(String[] args) throws Exception {
    try {
      run(false);
      throw new AssertionError("native code ran without opt-in");
    } catch (Vm.Thrown expected) {
      if (!(expected.value instanceof UnsatisfiedLinkError) || !expected.getMessage().contains("--allow-native")) throw expected;
    }
    ByteArrayOutputStream log = new ByteArrayOutputStream();
    PrintStream original = System.err;
    try (var capture = new PrintStream(log, true, StandardCharsets.UTF_8)) {
      System.setErr(capture);
      run(true);
    } finally { System.setErr(original); }
    String prefix = "[stderr] NATIVEACTIVITY ";
    List<String> events = log.toString(StandardCharsets.UTF_8).lines().filter(s -> s.startsWith(prefix))
        .map(s -> s.substring(prefix.length())).toList();
    String fields = " internal=1 env=1 clazz=1 assets=1";
    List<String> expected = List.of("create sdk=37 saved=0" + fields, "start", "resume", "low-memory", "configuration",
        "content-rect 0 0 822 1782", "focus 1", "focus 0", "pause", "stop", "save", "destroy",
        "create sdk=37 saved=3" + fields, "start", "resume", "pause", "stop", "destroy");
    if (!events.equals(expected)) throw new AssertionError(events.toString());
    System.out.println("NativeActivityTest: passed");
  }
}
