#!/bin/bash
# Verifies opt-in plugin architecture isolation and end-to-end SPI behavior (issue #1051):
# 1. No plugin jars live in work/lib or work/runtime/lib.
# 2. A --plugin that is no file fails fast (exit 2) before JVM startup.
# 3. Ordinary launches without --plugin load zero dev.apksim.plugin.* classes.
# 4. Explicit --plugin + --plugin-opt activates a plugin in an isolated child URLClassLoader,
#    runs onInstall, dispatches control
#    commands (addCommand), registers lazy system/bound services, and forces a cold launch.
set -euo pipefail
#   plugin-check.sh [APK]                  this checkout
#   plugin-check.sh --image IMAGE APK      the Linux image: the plugin is compiled here, all else runs in the image
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-plugin-check.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT
IMAGE=""
if [[ "${1:-}" == --image ]]; then IMAGE="${2:?usage: plugin-check.sh --image IMAGE APK}"; shift 2; fi
APK="${1:-$ROOT/testapks/library-fixture/library-fixture.apk}"

if [[ -n "${PLUGIN_CHECK_JAR:-}" ]]; then
  JDK="${JAVA_HOME:-}"  # in the image: the jar is built, and the launcher finds its JRE
else
  CLASSPATH_ROOT="$ROOT"
  if [[ -n "$IMAGE" ]]; then
    # A GitHub runner's JAVA_HOME is older than the runtime's classes.
    export APKSIM_JDK="${APKSIM_JDK:-${JAVA_HOME_25_X64:-${JAVA_HOME_25_ARM64:-}}}"
    CLASSPATH_ROOT="$TMP/image"
    mkdir -p "$CLASSPATH_ROOT/work/runtime"
    CID="$(docker create "$IMAGE")"
    docker cp -q "$CID:/opt/apksim/work/apksim.jar" "$CLASSPATH_ROOT/work/"
    docker cp -q "$CID:/opt/apksim/work/runtime/lib" "$CLASSPATH_ROOT/work/runtime/"
    # The framework's classes are only in this one there.
    docker cp -q "$CID:/opt/apksim/work/runtime/android-all-flat.jar" "$CLASSPATH_ROOT/work/runtime/"
    docker rm "$CID" >/dev/null
  fi
  source "$ROOT/scripts/jdk.sh"
fi

JAR="${PLUGIN_CHECK_JAR:-$TMP/demo.jar}"
if [[ -z "${PLUGIN_CHECK_JAR:-}" ]]; then
echo "==> 0. Build a minimal test plugin jar"
mkdir -p "$TMP/src/testplugin" "$TMP/classes/META-INF"
cat > "$TMP/src/testplugin/DemoPlugin.java" <<'EOF'
package testplugin;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.CommandHandler;
import dev.apksim.plugin.PluginContext;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class DemoPlugin implements ApksimPlugin {
  private final StringBuffer places = new StringBuffer();
  private String greeting = "default";
  private boolean installed;
  private boolean kept;
  private boolean early;
  private String tooEarly;
  private final java.util.List<String> calls = new java.util.concurrent.CopyOnWriteArrayList<>();

  /** Told of what the descriptor's `calls` names. */
  @Override
  public void onCall(String className, String method, Object[] args) {
    if (method.equals("native_get")) { // the framework's own, from its start
      early |= !installed;
      return;
    }
    calls.add(method + java.util.Arrays.toString(args).replaceAll("@[0-9a-f]+", ""));
    if (method.equals("getString")) android.provider.Settings.Secure.getString((android.content.ContentResolver) args[0], "own");
    if (method.equals("getInstalledPackages")) DemoPlugin.<RuntimeException>raise(new java.io.IOException("must not reach the caller"));
  }

  /** As Kotlin does, without declaring it. */
  @SuppressWarnings("unchecked")
  private static <T extends Throwable> void raise(Throwable e) throws T {
    throw (T) e;
  }

  @Override
  public String id() {
    return "demo";
  }

  @Override
  public void onInstall(PluginContext ctx) {
    installed = true;
    greeting = ctx.options().getOrDefault("greeting", "default");
    ctx.addSystemService("demo_sys", () -> new Binder() {
      @Override
      protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        reply.writeNoException();
        reply.writeString("sys:" + greeting);
        return true;
      }
    });
    ctx.addBoundService(
        new ComponentName("com.example.demo", "com.example.demo.DemoService"),
        intent -> "com.example.demo.BIND".equals(intent.getAction()),
        intent -> new Binder());
    ctx.addCommand("demo", args -> {
      String resolved = ctx.application().getPackageManager()
          .resolveService(new Intent("com.example.demo.BIND"), 0) != null ? "yes" : "no";
      IBinder sys = android.os.ServiceManager.getService("demo_sys");
      return "ok greeting=" + greeting + " installed=" + installed + " resolved=" + resolved + " sys=" + (sys != null);
    });
    Binder demoBinder = new Binder();
    PackageInfo caller = new PackageInfo();
    caller.packageName = "com.example.demo";
    ctx.addPackage(caller, List.of(), List.of());
    // In place of the empty Binder that Robolectric has under this name.
    ctx.addSystemService("credential", () -> demoBinder);
    ctx.addLocationObserver(at -> places.append(at == null ? "none;" : at.getLatitude() + ";"));
    ctx.addCommand("demohooks", args -> {
      int own = Binder.getCallingUid();
      int[] as = new int[1];
      ctx.callAs("com.example.demo", () -> {
        as[0] = Binder.getCallingUid();
        ctx.callAs("com.example.other", () -> {});  // whose uid is another
      });
      boolean called = as[0] != own && Binder.getCallingUid() == own
          && List.of(ctx.application().getPackageManager().getPackagesForUid(as[0])).equals(List.of("com.example.demo"));
      Path file = Files.writeString(Files.createTempFile("shared", ".txt"), "shared text");
      String shared;
      try (var in = ctx.application().getContentResolver().openInputStream(ctx.share(file))) {
        shared = new String(in.readAllBytes());
      }
      return "ok callAs=" + called + " shared=" + shared.equals("shared text")
          + " connection=" + (ctx.openConnection(new URL("http://127.0.0.1:1/")) != null) + " testRun=" + ctx.testRun()
          + " credential=" + (android.os.ServiceManager.getService("credential") == demoBinder) + " places=" + places;
    });
    ctx.addCommand("demochange", new CommandHandler() {
      @Override
      public String run(String[] args) {
        return "ok";
      }

      @Override
      public boolean changesApp(String[] args) {
        return !args[1].equals("status");  // throws without an argument: the command must run all the same
      }
    });
    // An overload without arguments that matter, one that is static, and one the descriptor does not name.
    ctx.addCommand("democalls", args -> {
      calls.clear();
      android.content.ContentResolver resolver = ctx.application().getContentResolver();
      int packages = ctx.application().getPackageManager().getInstalledPackages(5).size();
      String id = android.provider.Settings.Secure.getString(resolver, "android_id");
      android.provider.Settings.Global.getString(resolver, "adb_enabled");
      return "heard " + calls + (packages > 0 && id != null ? " and answered" : " and lost an answer") + (early ? ", first before onInstall" : "");
    });
    try {
      ctx.command("size");
    } catch (Exception e) {
      tooEarly = e.getMessage();
    }
    // apksim's own commands and a plugin's, from the main thread alone.
    ctx.addCommand("democommand", args -> {
      String[] off = new String[1];
      Thread other = new Thread(() -> {
        try {
          off[0] = ctx.command("size");
        } catch (Exception e) {
          off[0] = e.getClass().getSimpleName();
        }
      });
      other.start();
      other.join();
      String failed = "none";
      try {
        ctx.command("no-such-command");
      } catch (IllegalStateException e) {
        failed = e.getMessage();
      }
      for (String[] wrong : new String[][] {{"tap", "x", "y"}, {"demoslow"}}) {
        try {
          failed += " / " + ctx.command(wrong);
        } catch (IllegalStateException e) {
          failed += " / " + e.getMessage();
        }
      }
      return "ran " + ctx.command("size") + ", " + ctx.command("demo").startsWith("ok greeting") + ", " + failed + ", " + off[0] + ", " + tooEarly;
    });
    // The Wear SDK answers with a plugin's manager, on a watch.
    ctx.addWearManager(DemoManager.class.getName(), context -> new DemoManager(context.getPackageName().isEmpty() ? "nobody" : "the app"));
    ctx.addCommand("demowear", args -> {
      Object manager = Class.forName("com.google.wear.Sdk").getMethod("getWearManager", android.content.Context.class, Class.class)
          .invoke(null, ctx.application(), DemoManager.class);
      return manager == null ? "no manager" : "a manager for " + ((DemoManager) manager).whose;
    });
    // Answers only once the main thread has run something: on it, it would wait for ever.
    ctx.addCommand("demoslow", new CommandHandler() {
      @Override
      public String run(String[] args) throws Exception {
        if (args.length > 1) return "error: demoslow takes nothing";
        java.util.concurrent.CountDownLatch ran = new java.util.concurrent.CountDownLatch(1);
        ctx.postOnMain(ran::countDown);
        return ran.await(10, java.util.concurrent.TimeUnit.SECONDS) ? "waited on " + Thread.currentThread().getName() : "error: the main thread stood still";
      }

      @Override
      public boolean background(String[] args) {
        return true;
      }
    });
    // apksim's own `size` comes first, whatever thread this one asks for.
    ctx.addCommand("size", new CommandHandler() {
      @Override
      public String run(String[] args) {
        return "the plugin's size";
      }

      @Override
      public boolean background(String[] args) {
        return true;
      }
    });
    // The app forbids what a plugin's answer needs: that is not the app's doing.
    ctx.addCommand("demostrict", args -> {
      android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
      if (args[1].equals("on")) {
        main.post(() -> android.os.StrictMode.setThreadPolicy(
            new android.os.StrictMode.ThreadPolicy.Builder().detectAll().penaltyDeath().build()));
        return "ok";
      }
      ctx.application().getSharedPreferences("demo-strict", 0).edit().putString("a", "b").commit();
      main.post(() -> {
        kept = !android.os.StrictMode.getThreadPolicy().toString().equals(android.os.StrictMode.ThreadPolicy.LAX.toString());
        android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.LAX);
      });
      return "ok kept=" + kept;
    });
    ctx.addCommand("ui broken", args -> "error: a part that fails");
    ctx.addCommand("ui demo", args -> "a part of ui, " + args.length + " words");
    ctx.addCommand("ui find", args -> "in place of apksim's own");
  }

  public static final class DemoManager {
    final String whose;

    DemoManager(String whose) {
      this.whose = whose;
    }
  }
}
EOF
cat > "$TMP/classes/META-INF/apksim-plugin.properties" <<'EOF'
id=demo
class=testplugin.DemoPlugin
calls=android.os.SystemProperties.native_get,android.app.ApplicationPackageManager.getInstalledPackages,android.provider.Settings$Secure.getString
EOF
CP="$CLASSPATH_ROOT/work/apksim.jar:$(ls "$CLASSPATH_ROOT"/work/runtime/lib/*.jar "$CLASSPATH_ROOT"/work/runtime/android-all-flat.jar 2>/dev/null | tr '\n' ':')"
"$JDK/bin/javac" --release 22 -cp "$CP" -d "$TMP/classes" "$TMP/src/testplugin/DemoPlugin.java"
"$JDK/bin/jar" cf "$TMP/demo.jar" -C "$TMP/classes" .
fi

if [[ -n "$IMAGE" ]]; then
  cp "$APK" "$TMP/app.apk"
  chmod -R a+rX "$TMP"
  CID="$(docker create --init --entrypoint bash -e PLUGIN_CHECK_JAR=/plugin-check/demo.jar "$IMAGE" \
    /opt/apksim/scripts/plugin-check.sh /plugin-check/app.apk)"
  trap 'docker rm -f "$CID" >/dev/null; rm -rf "$TMP"' EXIT
  rm -rf "$TMP/image"
  docker cp -q "$TMP" "$CID:/plugin-check"
  docker cp -q "$ROOT/scripts/plugin-check.sh" "$CID:/opt/apksim/scripts/plugin-check.sh"
  docker start -a "$CID"
  exit
fi

# holds ZIP NAME [TEXT]: whether an entry whose name starts with NAME (and has TEXT in it) is there. The image has no unzip.
holds() {
  python3 -c 'import sys, zipfile
z, name, text = zipfile.ZipFile(sys.argv[1]), sys.argv[2], (sys.argv + [""])[3].encode()
sys.exit(not any(n.startswith(name) and (not text or text in z.read(n)) for n in z.namelist()))' "$@"
}

echo "==> 1. Check no plugin jars in core classpath (work/lib, work/runtime/lib)"
for dir in "$ROOT/work/lib" "$ROOT/work/runtime/lib"; do
  [[ -d "$dir" ]] || continue
  for jar in "$dir"/*.jar; do
    [[ -f "$jar" ]] || continue
    if holds "$jar" META-INF/apksim-plugin.properties; then
      echo "FAIL: plugin jar found in core classpath: $jar" >&2
      exit 1
    fi
  done
done

echo "==> 2. Check a --plugin that is no file fails fast with exit 2"
set +e
ERR="$(JAVA_HOME="$JDK" "$ROOT/apksim" --headless --plugin nonexistent-plugin-xyz "$APK" 2>&1)"
RC=$?
set -e
if [[ "$RC" -ne 2 ]]; then
  echo "FAIL: expected exit 2 for a plugin that is no file, got $RC: $ERR" >&2
  exit 1
fi

echo "==> 3. Check zero dev.apksim.plugin.* classes loaded during ordinary launch"
# Without the startup cache: a JVM loads some of what is in that as it starts, whether it is used or not.
JAVA_HOME="$JDK" "$ROOT/apksim" --headless --exit-after-first-frame --jvm -XX:AOTMode=off \
  --jvm "-Xlog:class+load:file=$TMP/classes.log" "$APK" >/dev/null 2>&1
if grep -q "dev\.apksim\.plugin\." "$TMP/classes.log"; then
  echo "FAIL: plugin SPI classes loaded on ordinary launch:" >&2
  grep "dev\.apksim\.plugin\." "$TMP/classes.log" >&2
  exit 1
fi

echo "==> 4. Verify SPI end-to-end"
PORT=17451
# launch LOG OPTS...: with the plugin, once it answers.
launch() {
  local log="$TMP/$1"
  shift
  JAVA_HOME="$JDK" "$ROOT/apksim" --headless --control "$PORT" --plugin "$JAR" "$@" "$APK" >"$log" 2>&1 &
  SIM_PID=$!
  for _ in $(seq 1 240); do
    if APKSIM_DRIVE_TRIES=1 python3 "$ROOT/scripts/drive.py" "$PORT" ping 2>/dev/null | grep -q pong; then return; fi
    kill -0 "$SIM_PID" 2>/dev/null || break
    sleep 0.25
  done
  echo "FAIL: no answer" >&2; cat "$log" >&2; exit 1
}
trap 'kill "${SIM_PID:-}" 2>/dev/null || true; rm -rf "$TMP"' EXIT
launch run.log --plugin-opt demo.greeting=hi_plugin

OUT="$(python3 "$ROOT/scripts/drive.py" "$PORT" demo)"
echo "demo command output: $OUT"
HOOKS="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'location 12.5 1' 'location none' 'wait 300' demohooks)"
# A command whose changesApp throws without an argument runs all the same.
CHANGE="$(python3 "$ROOT/scripts/drive.py" "$PORT" demochange 'demochange status' 'demochange now')"
# The calls it hears of. A command with a thread of its own, one that fails there, a part of `ui`, `ui`'s own beside it, and a name apksim has.
STRICT="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'demostrict on' 'demostrict read' 'demostrict on' 'demostrict read' 2>&1 || true)"
PARTS="$(python3 "$ROOT/scripts/drive.py" "$PORT" democalls democommand demowear demoslow 'checked demoslow now' 'ui demo x' 'checked ui broken' 'ui stats' size 2>&1 || true)"
# In place of a command that only reads, a plugin's is still a write under a write lease.
LEASE="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'ui find x' claim 2>&1; python3 "$ROOT/scripts/drive.py" "$PORT" 'ui find x' 'ui stats' 'claim --force' 'claim release' 2>&1 || true)"
python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true
wait "$SIM_PID" || true
launch watch.log --device watch
WATCH="$(python3 "$ROOT/scripts/drive.py" "$PORT" demowear)"
python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true
wait "$SIM_PID" || true
grep -q "a manager for the app" <<<"$WATCH" || { echo "FAIL: the Wear SDK did not answer with the plugin's manager: $WATCH" >&2; exit 1; }

[[ "$(grep -c "demochange.*ok" <<<"$CHANGE")" == 3 ]] || { echo "FAIL: demochange did not run: $CHANGE" >&2; exit 1; }
grep -q "demochange: changesApp: java.lang.ArrayIndexOutOfBounds" "$TMP/run.log" || { echo "FAIL: a changesApp that throws was not reported" >&2; exit 1; }
echo "$LEASE"
[ "$(grep -c "in place of apksim's own" <<<"$LEASE")" = 1 ] && grep -q 'ui find x -> error: write lease held' <<<"$LEASE" && grep -q 'ui stats -> {' <<<"$LEASE" || {
  echo "FAIL: a write lease let another client run a plugin's command" >&2; exit 1; }
for WANT in 'heard [getInstalledPackages[5], getString[' ', android_id]] and answered, first before onInstall' 'true, unknown command: no-such-command / error: tap: ' ' / error: this command waits, so it is not for the app'"'"'s main thread, IllegalStateException, error: size: the app is still starting' 'demowear -> no manager' 'waited on apksim-plugin-demoslow' 'failed error: demoslow takes nothing' 'a part of ui, 3 words' 'failed error: a part that fails' 'ui stats -> {'; do
  grep -qF "$WANT" <<<"$PARTS" || { echo "FAIL: no '$WANT' in: $PARTS" >&2; exit 1; }
done
grep -q "ok kept=true" <<<"$STRICT" || { echo "FAIL: the app's StrictMode policy judged a plugin's command, or is gone after it: $STRICT" >&2; exit 1; }
if grep -q "the plugin's size" <<<"$PARTS"; then echo "FAIL: a plugin's command hid apksim's: $PARTS" >&2; exit 1; fi
grep -qE "callAs=true shared=true connection=true testRun=false credential=true places=(none;)?(12.5;)+none;" <<<"$HOOKS" || { echo "FAIL: a call as another app, a shared file, a connection, a service of Robolectric's or the location: $HOOKS" >&2; exit 1; }
grep -q "greeting=hi_plugin" <<<"$OUT" || { echo "FAIL: missing option value in $OUT" >&2; exit 1; }
grep -q "installed=true" <<<"$OUT" || { echo "FAIL: onInstall not called: $OUT" >&2; exit 1; }
grep -q "resolved=yes" <<<"$OUT" || { echo "FAIL: external bound service not visible to resolveService: $OUT" >&2; exit 1; }
grep -q "sys=true" <<<"$OUT" || { echo "FAIL: lazy system service not resolved: $OUT" >&2; exit 1; }

echo "plugin-check: ALL PASSED"
