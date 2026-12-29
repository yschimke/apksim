package dev.apksim.art;

import dev.apksim.ArtManifest;
import dev.apksim.art.GuestReflection.Annotation;
import dev.apksim.dex.DexFile;
import java.io.*;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.*;

/** Headless JUnit 4 test bodies executed in the guest. Discovery reads metadata only, even for -e log true. */
final class InstrumentationRun {
  private static final String JUNIT = "Lorg/junit/", TEST = JUNIT + "Test;", IGNORE = JUNIT + "Ignore;";
  private static final String BEFORE = JUNIT + "Before;", AFTER = JUNIT + "After;";
  private static final String BEFORE_CLASS = JUNIT + "BeforeClass;", AFTER_CLASS = JUNIT + "AfterClass;";
  private static final Set<String> HOOKS = Set.of(BEFORE, AFTER, BEFORE_CLASS, AFTER_CLASS);
  private static final Set<String> RUNNERS = Set.of("Landroidx/test/ext/junit/runners/AndroidJUnit4;",
      "Landroidx/test/internal/runner/junit4/AndroidJUnit4ClassRunner;", "Landroidx/test/runner/AndroidJUnit4;", "Lorg/junit/runners/JUnit4;", "Lorg/junit/runners/BlockJUnit4ClassRunner;");

  private record Method(String owner, String name, Map<String, Annotation> annotations, String reportClass) {
    Method(String owner, String name, Map<String, Annotation> annotations) { this(owner, name, annotations, null); }
    String reported(Suite suite) { return reportClass == null ? suite.name : reportClass; }
    void run(Vm vm, Object instance) {
      if (instance == null) vm.callStatic(owner, name, "()V");
      else vm.call(instance, name, "()V");
    }
  }

  private static final class Suite {
    final String type, name;
    final List<Method> methods = new ArrayList<>();
    final Set<String> annotations = new HashSet<>();
    final Map<String, List<Method>> hooks = new HashMap<>();
    String error, custom;
    boolean rules, classRule;
    DexFile.FieldRef resource;
    Object activeResource;

    Suite(String type, String name) { this.type = type; this.name = name; }

    boolean shared() { return custom == null && (classRule || hooks.containsKey(BEFORE_CLASS) || hooks.containsKey(AFTER_CLASS)); }

    void expand(Vm vm) {
      // JUnit's IgnoredClassRunner reports one class description with a null method name.
      if (annotations.contains(IGNORE) && (!methods.isEmpty() || custom != null)) {
        methods.clear();
        methods.add(new Method(type, "null", Map.of()));
        return;
      }
      if (classRule && custom == null && vm.definition(GuestJUnit.BLOCK) != null) custom = GuestJUnit.BLOCK;
      if (custom == null) return;
      Map<String, Method> byName = new HashMap<>();
      for (Method method : methods) byName.put(method.name, method);
      methods.clear();
      for (GuestJUnit.Test test : new GuestJUnit(vm, custom, type).tests()) {
        Method method = byName.get(baseName(test.name()));
        methods.add(new Method(type, test.name(), method == null ? Map.of() : method.annotations, test.owner()));
      }
    }

    void inspect(Vm vm, DexFile file, int index, Set<String> seen) {
      int offset = file.classDefOffset(index), directory = file.i32(offset + 20);
      if (directory != 0) {
        var tags = vm.reflection.annotations(file, file.i32(directory), 1, null);
        annotations.addAll(tags.keySet());
        Annotation runWith = tags.get("Lorg/junit/runner/RunWith;");
        if (runWith != null && runWith.values().get("value") instanceof Vm.Type runner && !RUNNERS.contains(runner.descriptor()))
          custom = runner.descriptor();
        int fields = file.i32(directory + 4), count = fields + file.i32(directory + 8);
        for (int i = 0; i < count; i++) {
          int entry = directory + 16 + 8 * i;
          var marks = vm.reflection.annotations(file, file.i32(entry + 4), 1, null);
          if (marks.containsKey(JUNIT + "Rule;")) rules = true;
          if (marks.containsKey(JUNIT + "ClassRule;")) {
            // Without a bundled JUnit we can wrap the class in one ExternalResource field.
            // Leave rule ordering, factory methods and arbitrary TestRules to the guest runner.
            if (!classRule && i < fields) {
              var ref = file.field(file.i32(entry));
              if (ref.type().equals(InstrumentationApi.RESOURCE)) {
                var field = vm.definition(ref.owner()).field(ref.name(), ref.type(), true);
                if (field != null && Modifier.isPublic(field.access())) resource = ref;
              }
            } else resource = null;
            classRule = true;
          }
          if (i < fields || !marks.containsKey(TEST) && Collections.disjoint(marks.keySet(), HOOKS)) continue;
          var ref = file.method(file.i32(entry));
          if (!seen.add(ref.name() + ref.descriptor())) continue;
          Method method = new Method(ref.owner(), ref.name(), marks);
          int access = file.methodAccess(index, ref.name(), ref.descriptor());
          boolean classHook = marks.containsKey(BEFORE_CLASS) || marks.containsKey(AFTER_CLASS);
          if (!Modifier.isPublic(access) || Modifier.isStatic(access) != classHook || !ref.descriptor().equals("()V"))
            error = "invalid JUnit method " + ref.name() + ref.descriptor();
          if (marks.containsKey(TEST)) methods.add(method);
          for (String mark : marks.keySet()) if (HOOKS.contains(mark)) {
            var list = hooks.computeIfAbsent(mark, k -> new ArrayList<>());
            if (mark.equals(BEFORE) || mark.equals(BEFORE_CLASS)) list.add(0, method);
            else list.add(method);
          }
        }
      }
      int parent = file.i32(offset + 8);
      if (parent == -1) return;
      String base = file.type(parent);
      DexFile next = vm.declaringDex(base);
      if (next != null) inspect(vm, next, next.classDefIndex(base.substring(1, base.length() - 1)), seen);
    }

    void startClass(Vm vm) {
      if (classRule) {
        if (resource == null) throw new UnsupportedOperationException("this @ClassRule needs JUnit 4 in the test APK");
        Object value = Objects.requireNonNull(vm.callField(resource.owner(), resource.name(), resource.type()), "null @ClassRule");
        vm.call(value, "before", "()V");
        activeResource = value;
      }
    }

    void finishClass(Vm vm) {
      try { after(vm, null); }
      catch (RuntimeException | AssertionError failure) {
        try { if (activeResource != null) vm.call(activeResource, "after", "()V"); }
        catch (RuntimeException | AssertionError cleanup) { failure.addSuppressed(cleanup); }
        throw failure;
      }
      if (activeResource != null) vm.call(activeResource, "after", "()V");
    }

    void before(Vm vm, Object instance) {
      if (custom != null) return;
      for (Method hook : hooks.getOrDefault(instance == null ? BEFORE_CLASS : BEFORE, List.of())) hook.run(vm, instance);
    }

    void after(Vm vm, Object instance) {
      if (custom != null) return;
      RuntimeException failure = null;
      for (Method hook : hooks.getOrDefault(instance == null ? AFTER_CLASS : AFTER, List.of())) {
        try { hook.run(vm, instance); }
        catch (RuntimeException e) {
          if (failure == null) failure = e;
          else failure.addSuppressed(e);
        }
      }
      if (failure != null) throw failure;
    }

    private void guestJUnit(Vm vm, String runner, String name) {
      Object block = vm.construct(runner, "(Ljava/lang/Class;)V", vm.classObject(type));
      List<?> tests = (List<?>) vm.bridge.toHost(vm.call(block, "computeTestMethods", "()Ljava/util/List;"), List.class);
      for (Object test : tests) {
        if (!name.equals(vm.call(test, "getName", "()Ljava/lang/String;"))) continue;
        Object statement = vm.call(block, "methodBlock", "(Lorg/junit/runners/model/FrameworkMethod;)Lorg/junit/runners/model/Statement;", test);
        vm.call(statement, "evaluate", "()V");
        return;
      }
      throw new IllegalArgumentException("no JUnit test " + name);
    }

    void test(Vm vm, Method m) {
      // An Android test APK normally has JUnit in its own DEX. Its own runner applies @Rules, test fixtures,
      // timeouts and expected exceptions. Keep discovery and reporting on the host for APKs without JUnit too.
      if (custom != null) {
        new GuestJUnit(vm, custom, type).run(m.reported(this), m.name);
        vm.threads.checkFailure();
        return;
      }
      String runner = GuestJUnit.BLOCK;
      if (vm.definition(runner) != null) {
        guestJUnit(vm, runner, m.name);
        vm.threads.checkFailure();
        return;
      }
      if (rules) throw new UnsupportedOperationException("@Rule needs JUnit 4 in the test APK");
      Object instance = vm.construct(type);
      try {
        before(vm, instance);
        var attrs = m.annotations.get(TEST).values();
        Vm.Type expected = (Vm.Type) attrs.get("expected");
        if (expected != null && expected.descriptor().equals(JUNIT + "Test$None;")) expected = null;
        long start = System.nanoTime();
        try {
          m.run(vm, instance);
          if (expected != null) throw new AssertionError("Expected exception: " + expected.getTypeName());
        } catch (Vm.Thrown e) {
          if (expected == null || !vm.isInstance(e.value, expected.descriptor())) throw e;
        }
        if (attrs.get("timeout") instanceof Number timeout && timeout.longValue() > 0 &&
            (System.nanoTime() - start) / 1_000_000 >= timeout.longValue())
          throw new AssertionError("test timed out after " + timeout + " milliseconds");
      } finally {
        after(vm, instance);
      }
      vm.threads.checkFailure();
    }
  }

  private static String baseName(String method) {
    int at = method.indexOf('[');
    return at < 0 ? method : method.substring(0, at);
  }

  private static List<String> selectors(String arg) {
    if (arg == null) return List.of();
    List<String> result = new ArrayList<>();
    StringBuilder part = new StringBuilder();
    for (int i = 0; i < arg.length(); i++) {
      char ch = arg.charAt(i);
      if (ch == '\\' && i + 1 < arg.length() && (arg.charAt(i + 1) == ',' || arg.charAt(i + 1) == '\\')) part.append(arg.charAt(++i));
      else if (ch != ',') part.append(ch);
      else {
        if (!part.toString().isBlank()) result.add(part.toString().trim());
        part.setLength(0);
      }
    }
    if (!part.toString().isBlank()) result.add(part.toString().trim());
    return result;
  }

  private static boolean in(String name, List<String> packages) {
    return packages.stream().anyMatch(p -> name.startsWith(p + "."));
  }

  private static boolean annotated(Suite suite, Method method, String name) {
    String type = "L" + name.replace('.', '/') + ";";
    return suite.annotations.contains(type) || method.annotations.containsKey(type);
  }

  private static List<Suite> discover(Vm vm, Apk tests, Map<String, String> args) {
    int shards = Integer.parseInt(args.getOrDefault("numShards", "1").trim());
    int shard = Integer.parseInt(args.getOrDefault("shardIndex", "0").trim());
    if (shards < 1 || shard < 0 || shard >= shards) throw new IllegalArgumentException("invalid numShards/shardIndex");
    var only = selectors(args.get("class"));
    var exclude = selectors(args.get("notClass"));
    var packages = selectors(args.get("package"));
    var skip = selectors(args.get("notPackage"));
    var includeTags = selectors(args.get("annotation"));
    var excludeTags = selectors(args.get("notAnnotation"));
    Set<String> missing = new LinkedHashSet<>(only);
    var suites = new ArrayList<Suite>();
    int selected = 0;
    for (DexFile file : tests.files()) for (int i = 0; i < file.classDefsSize; i++) {
      int flags = file.classAccess(i);
      if (!Modifier.isPublic(flags) || Modifier.isAbstract(flags)) continue;
      String type = file.className(i), name = vm.binaryName(type);
      if (!only.isEmpty() ? only.stream().noneMatch(c -> c.equals(name) || c.startsWith(name + "#"))
          : name.contains("$") || in(name, List.of("android", "androidx", "kotlin", "kotlinx", "org.junit", "org.hamcrest", "junit"))) continue;
      if (exclude.contains(name) || !packages.isEmpty() && !in(name, packages) || in(name, skip)) continue;
      Suite suite = new Suite(type, name);
      suite.inspect(vm, file, i, new HashSet<>());
      suite.expand(vm);
      if (!suite.methods.isEmpty() && vm.declaringDex(type) != file)
        throw new IllegalArgumentException("test class shadowed by the app: " + name);
      suite.methods.removeIf(method -> {
        String selector = name + "#" + method.name;
        String group = name + "#" + baseName(method.name);
        missing.remove(name);
        missing.remove(selector);
        missing.remove(group);
        return !only.isEmpty() && !only.contains(name) && !only.contains(selector) && !only.contains(group)
            || exclude.contains(selector) || exclude.contains(group) || exclude.contains(method.reported(suite))
            || !includeTags.stream().allMatch(t -> annotated(suite, method, t))
            || excludeTags.stream().anyMatch(t -> annotated(suite, method, t));
      });
      selected += suite.methods.size();
      suite.methods.removeIf(m -> Math.abs((m.name + "(" + m.reported(suite) + ")").hashCode() % shards) != shard);
      // JUnit 4's default MethodSorters.DEFAULT orders by the signed name hash, with the name for collisions.
      if (suite.custom == null) suite.methods.sort(Comparator.comparingInt((Method m) -> m.name.hashCode()).thenComparing(Method::name));
      if (!suite.methods.isEmpty()) suites.add(suite);
    }
    if (!missing.isEmpty()) throw new IllegalArgumentException("no matching test: " + missing);
    if (selected == 0) throw new IllegalArgumentException("no tests matched");
    suites.sort(Comparator.comparing(s -> s.name));
    return suites;
  }

  private final String id;
  private final int total;
  private int current, failures, executed;
  private String last;

  private InstrumentationRun(String runner, List<Suite> suites) {
    id = runner.substring(runner.lastIndexOf('.') + 1);
    total = suites.stream().mapToInt(s -> s.methods.size()).sum();
  }

  private void status(Suite suite, Method method, int code, String trace) {
    String className = method.reported(suite);
    String heading = code == 1 ? className.equals(last) ? "" : "\n" + className + ":" : ".";
    last = className;
    synchronized (System.out) {
      System.out.println("INSTRUMENTATION_STATUS: class=" + className);
      System.out.println("INSTRUMENTATION_STATUS: current=" + current);
      System.out.println("INSTRUMENTATION_STATUS: id=" + id);
      System.out.println("INSTRUMENTATION_STATUS: numtests=" + total);
      if (trace != null) System.out.println("INSTRUMENTATION_STATUS: stack=" + trace);
      System.out.println("INSTRUMENTATION_STATUS: stream=" + (code == -2 ? "\nError in " + method.name + "(" + className + "):\n" + trace : heading));
      System.out.println("INSTRUMENTATION_STATUS: test=" + method.name);
      System.out.println("INSTRUMENTATION_STATUS_CODE: " + code);
    }
  }

  private static String trace(Vm vm, Throwable failure) {
    StringWriter text = new StringWriter();
    PrintWriter out = new PrintWriter(text);
    if (failure instanceof Vm.Thrown e) {
      vm.stack.print(vm, e.value, out);
      // The VM wrapper owns suppressed hook failures, separate from the guest exception.
      for (Throwable other : e.getSuppressed()) {
        out.print("Suppressed: ");
        if (other instanceof Vm.Thrown hook) vm.stack.print(vm, hook.value, out);
        else other.printStackTrace(out);
      }
    } else failure.printStackTrace(out);
    return text.toString();
  }

  static int run(Path apk, Path testApk, Map<String, String> args, String locale, String device, String permissions,
      Connectivity.Profile profile, boolean allowNative, boolean translateArm, List<Path> plugins, Main.Environment environment) throws Exception {
    long start = System.nanoTime();
    Apk archive = Apk.read(apk), tests = Apk.read(testApk);
    ArtManifest manifest = archive.manifest();
    String runner = tests.manifest().instrumentation();
    if (runner == null) throw new IllegalArgumentException(testApk.getFileName() + " has no <instrumentation>");
    if (!manifest.packageName().equals(tests.manifest().instrumentationTarget()))
      throw new IllegalArgumentException(testApk.getFileName() + " targets " + tests.manifest().instrumentationTarget() + ", not " + manifest.packageName());
    var files = new ArrayList<>(archive.files());
    files.addAll(tests.files());
    Vm scanner = new Vm(files, manifest.packageName());
    List<Suite> suites;
    try (Database databases = scanner.framework.database; GuestThreads threads = scanner.threads) {
      environment.initialize(scanner, profile);
      scanner.framework.manifest = manifest;
      scanner.instrumentation = new InstrumentationApi(scanner, testApk, locale, tests.manifest(), args);
      suites = discover(scanner, tests, args);
    }
    InstrumentationRun report = new InstrumentationRun(runner, suites);
    boolean list = Boolean.parseBoolean(args.get("log"));
    boolean listIgnored = Boolean.parseBoolean(args.get("apksimListIgnored"));
    System.err.printf("[apksim] instrumentation %s: %d tests%n", runner, report.total);
    try (ServicePlugins manager = plugins.isEmpty() || list ? null : ServicePlugins.open(null, plugins)) {
      for (Suite suite : suites) {
        // Each method normally gets a fresh guest, including its app data. Class fixtures need shared static state.
        List<Method> runnable = suite.methods.stream().filter(m -> !suite.annotations.contains(IGNORE) && !m.annotations.containsKey(IGNORE)).toList();
        Vm vm = null;
        String setupFailure = null;
        for (Method method : suite.methods) {
          report.current++;
          report.status(suite, method, 1, null);
          if (list || !runnable.contains(method)) {
            report.status(suite, method, (!list || listIgnored) && !runnable.contains(method) ? -3 : 0, null);
            continue;
          }
          if (setupFailure != null) {
            report.failures++;
            report.status(suite, method, -2, setupFailure);
            continue;
          }
          report.executed++;
          boolean first = vm == null, last = !suite.shared() || runnable.get(runnable.size() - 1) == method;
          if (first) vm = new Vm(files, manifest.packageName());
          Vm guest = vm;
          int code = 0;
          boolean ready = !first, classStarted = !first;
          String trace = null;
          try {
            if (suite.error != null) throw new UnsupportedOperationException(suite.error);
            if (first) {
              environment.initialize(vm, profile);
              vm.instrumentation = new InstrumentationApi(vm, testApk, locale, tests.manifest(), args);
              vm.resources.configure(apk, locale);
              Locale.setDefault(vm.resources.locale());
              Framework app = vm.framework;
              app.manifest = manifest;
              Resources resources = vm.resources;
              manifest.resources = id -> {
                var value = resources.resolve(id, 0);
                return value == null ? 0 : value.data();
              };
              app.device(device);
              app.prompts.policy(permissions);
              environment.apply(vm);
              if (manager != null) manager.attach(vm);
              if (allowNative) vm.natives.enable(apk, translateArm);
              vm.instrumentation.start(vm, runner, manifest.application());
              InstrumentationApi.idle(vm);
              if (suite.shared()) {
                InstrumentationApi.test(guest, () -> suite.startClass(guest));
                classStarted = true;
                InstrumentationApi.test(guest, () -> suite.before(guest, null));
              }
              ready = true;
            }
            InstrumentationApi.test(guest, () -> suite.test(guest, method));
          } catch (GuestJUnit.Ignored ignored) {
            code = -3;
            report.executed--;
          } catch (RuntimeException | AssertionError e) {
            code = e instanceof InstrumentationApi.Assumption || e instanceof Vm.Thrown t &&
                vm.isInstance(t.value, "Lorg/junit/internal/AssumptionViolatedException;") ? -4 : -2;
            trace = trace(vm, e);
            if (!ready && suite.shared()) {
              setupFailure = trace;
              last = true;
            }
          } finally {
            if (last) {
              try (Database databases = vm.framework.database; GuestThreads threads = vm.threads) {
                if (classStarted) InstrumentationApi.test(guest, () -> suite.finishClass(guest));
                threads.checkFailure();
              } catch (RuntimeException | AssertionError e) {
                code = -2;
                trace = (trace == null ? "" : trace) + trace(vm, e);
              } finally {
                if (manager != null) manager.reset();
                vm = null;
              }
            }
          }
          String missed = HarReplay.takeUnmatched(guest);
          if (missed != null) {
            if (code == -3) report.executed++;
            code = -2;
            trace = (trace == null ? "" : trace + "\n") + missed;
          }
          if (code == -2) report.failures++;
          report.status(suite, method, code, trace);
        }
      }
    }
    System.out.println("INSTRUMENTATION_RESULT: stream=\n\nTime: " + (System.nanoTime() - start) / 1_000_000_000.0);
    if (report.failures == 0) System.out.println("\nOK (" + report.executed + (report.executed == 1 ? " test)" : " tests)"));
    else System.out.println("\nFAILURES!!!\nTests run: " + report.executed + ",  Failures: " + report.failures);
    System.out.println("INSTRUMENTATION_CODE: -1");
    return report.failures == 0 ? 0 : 1;
  }
}
