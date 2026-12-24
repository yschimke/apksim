#!/bin/bash
# Verifies opt-in plugin architecture isolation and end-to-end SPI behavior (issue #1051):
# 1. No plugin jars live in work/lib or work/runtime/lib.
# 2. Unknown --plugin IDs fail fast (exit 2) before JVM startup.
# 3. Ordinary launches without --plugin load zero dev.apksim.plugin.* classes.
# 4. Explicit --plugin + --plugin-opt activates a plugin in an isolated child URLClassLoader,
#    runs lifecycle hooks (onInstall, onAppCreated, onCycle, onShutdown), dispatches control
#    commands (addCommand), registers lazy system/bound services, and forces a cold launch.
set -euo pipefail
# 5. A library of the app's whose native methods the plugin answers (the test app's androidx.graphics.path), also once the
#    app has a per-APK AOT cache; a checkpoint refused with only the plugin's screen open.
#   plugin-check.sh [APK]                  this checkout
#   plugin-check.sh --image IMAGE APK      the Linux image: the plugin is compiled here, all else runs in the image
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TMP="$(mktemp -d "${TMPDIR:-/tmp}/apksim-plugin-check.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT
IMAGE=""
if [[ "${1:-}" == --image ]]; then IMAGE="${2:?usage: plugin-check.sh --image IMAGE APK}"; shift 2; fi
APK="${1:-$ROOT/testapks/gaps-fixture/gaps-fixture-quiet.apk}"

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

import android.app.Activity;
import android.app.ActivityOptions;
import android.companion.virtual.VirtualDeviceManager;
import android.content.res.Configuration;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.Window;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Map;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.view.View;
import java.util.List;
import java.util.Set;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.widget.Button;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.AddedDisplay;
import dev.apksim.plugin.AppNatives;
import dev.apksim.plugin.CommandHandler;
import dev.apksim.plugin.DisplaySpec;
import dev.apksim.plugin.PluginContext;
import dev.apksim.plugin.WindowScene;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

public final class DemoPlugin implements ApksimPlugin {
  private final AtomicInteger cycles = new AtomicInteger();
  private final StringBuffer places = new StringBuffer();
  private String greeting = "default";
  private AddedDisplay display;
  private boolean installed;
  private boolean early;
  private boolean appCreated;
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
      return "ok greeting=" + greeting + " installed=" + installed + " appCreated=" + appCreated
          + " cycles=" + cycles.get() + " resolved=" + resolved + " sys=" + (sys != null)
          + " role=" + ctx.deviceRole();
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
      Path file = Files.writeString(ctx.stateDir().resolve("shared.txt"), "shared text");
      String shared;
      try (var in = ctx.application().getContentResolver().openInputStream(ctx.share(file))) {
        shared = new String(in.readAllBytes());
      }
      return "ok callAs=" + called + " shared=" + shared.equals("shared text")
          + " connection=" + (ctx.openConnection(new URL("http://127.0.0.1:1/")) != null) + " testRun=" + ctx.testRun()
          + " credential=" + (android.os.ServiceManager.getService("credential") == demoBinder) + " places=" + places;
    });
    ctx.addCommand("demoscene", args -> {
      ctx.setWindowScene(args[1].equals("on") ? new HalfScene() : null);
      return "ok " + (ctx.frontActivity() != null);
    });
    ctx.setAppNatives(new AppNatives() {
      @Override
      public boolean library(String name) {
        return name.equals("androidx.graphics.path");
      }

      @Override
      public Object call(Class<?> owner, String name, Class<?> type, Object[] args) {
        return type == int.class ? args.length * 100 + (Integer) args[1] + Math.round((Float) args[3] * 1000) : null;
      }
    });
    // The app's own class, whose method is `external fun internalConicToQuadratics(FloatArray, Int, FloatArray, Float, Float): Int`.
    ctx.addCommand("demonatives", args -> {
      Class<?> conics = ctx.application().getClassLoader().loadClass("androidx.graphics.path.ConicConverter");
      Object converter = conics.getConstructor().newInstance();
      for (Method m : conics.getDeclaredMethods()) {
        if (!m.getName().equals("internalConicToQuadratics")) continue;
        m.setAccessible(true);
        return "ok natives=" + m.invoke(converter, new float[6], 7, new float[60], 2f, 0.25f) + " apkAot=" + Boolean.getBoolean("apksim.apkAot");
      }
      return "error: no such method";
    });
    // The app's front activity again, on a display of its own.
    ctx.addCommand("demodisplay", args -> {
      if (args[1].equals("add")) {
        if (display == null) display = ctx.addDisplay(new DisplaySpec("Demo device", "Demo display", 320, 240, 160, Set.of()));
        Activity front = ctx.frontActivity();
        front.startActivity(new Intent(front, front.getClass()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
            ActivityOptions.makeBasic().setLaunchDisplayId(display.id()).toBundle());
        return "ok";
      }
      List<Activity> there = display.activities();
      Activity shown = there.isEmpty() ? null : there.get(0);
      String says = "ok there=" + there.size() + " nodes=" + !display.nodes().isEmpty() + " shot=" + display.screenshot(Path.of(args[2]));
      if (args[1].equals("back")) return says + " back=" + display.back();
      if (args[1].equals("remove")) {
        display.remove();
        display = null;
        return says + " destroyed=" + shown.isDestroyed()
            + " devices=" + ctx.application().getSystemService(VirtualDeviceManager.class).getVirtualDevices().size();
      }
      if (shown == null) return says;
      // A key reaches the window of the display it is for, and only that.
      Configuration c = shown.getResources().getConfiguration();
      InputDevice pad = display.inputDevice("demo-pad", InputDevice.SOURCE_DPAD | InputDevice.SOURCE_KEYBOARD, InputDevice.SOURCE_DPAD, Map.of());
      Keys here = new Keys(shown), front = new Keys(ctx.frontActivity());
      display.key(KeyEvent.KEYCODE_DPAD_CENTER, pad);
      ctx.deviceDisplay().key(KeyEvent.KEYCODE_A, null);
      return says + " width=" + c.screenWidthDp + " touch=" + c.touchscreen + " nav=" + c.navigation + " keys=" + here.seen + front.seen;
    });
    ctx.addCommand("demoscreen", new CommandHandler() {
      @Override
      public String handle(String[] args) {
        ctx.showScreen(DemoScreen.class);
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
    // Answers only once the main thread has run something: on it, it would wait for ever.
    ctx.addCommand("demoslow", new CommandHandler() {
      @Override
      public String handle(String[] args) throws Exception {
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
      public String handle(String[] args) {
        return "the plugin's size";
      }

      @Override
      public boolean background(String[] args) {
        return true;
      }
    });
    ctx.addCommand("ui broken", args -> "error: a part that fails");
    ctx.addCommand("ui demo", args -> "a part of ui, " + args.length + " words");
    ctx.addCommand("ui find", args -> "in place of apksim's own");
  }

  /** The keys that reach an activity's window from now on, with the device each came from. */
  private static final class Keys {
    final List<String> seen = new ArrayList<>();

    Keys(Activity a) {
      Window.Callback app = a.getWindow().getCallback();
      a.getWindow().setCallback((Window.Callback) Proxy.newProxyInstance(DemoPlugin.class.getClassLoader(), new Class<?>[] {Window.Callback.class}, (p, m, args) -> {
        if (args != null && args[0] instanceof KeyEvent e && e.getAction() == KeyEvent.ACTION_DOWN && m.getName().equals("dispatchKeyEvent")) {
          seen.add(e.getKeyCode() + (e.getDevice() != null && e.getDevice().getName().equals("demo-pad") ? "pad" : ""));
          return true;
        }
        return m.invoke(app, args);
      }));
    }
  }

  /** Every window at half its size, at 100,200: a touch and `nodes` have to go through the same place. */
  private static final class HalfScene implements WindowScene {
    private boolean drawn;

    @Override
    public boolean active() {
      return true;
    }

    @Override
    public boolean changed() {
      return !drawn;
    }

    @Override
    public List<View> windows(List<View> windows) {
      return windows;
    }

    @Override
    public Panel panel(View window) {
      return new Panel() {
        @Override
        public View root() {
          return window;
        }

        @Override
        public float[] toPanel(float x, float y) {
          return new float[] {(x - 100) * 2, (y - 200) * 2};
        }

        @Override
        public void toScreen(Rect r) {
          r.set(r.left / 2 + 100, r.top / 2 + 200, r.right / 2 + 100, r.bottom / 2 + 200);
        }

        @Override
        public void enter(Canvas canvas, View drawing) {
          canvas.translate(100, 200);
          canvas.scale(0.5f, 0.5f);
        }
      };
    }

    @Override
    public boolean drawBackground(Canvas canvas, int width, int height) {
      drawn = true;
      canvas.drawColor(0xff204060);
      return true;
    }
  }

  /** The plugin's own screen, which the app's class loader does not have. */
  public static final class DemoScreen extends Activity {
    @Override
    protected void onCreate(Bundle state) {
      super.onCreate(state);
      Button button = new Button(this);
      button.setText("Demo screen");
      button.setAllCaps(false);
      button.setOnClickListener(v -> button.setText("Demo tapped"));
      setContentView(button);
    }
  }

  @Override
  public void onAppCreated(PluginContext ctx) {
    appCreated = true;
  }

  @Override
  public void onCycle(long wallNowMs, long elapsedNowMs) {
    cycles.incrementAndGet();
  }

  @Override
  public void onShutdown() {
    System.err.println("[demo-plugin] shutdown ok");
  }
}
EOF
cat > "$TMP/classes/META-INF/apksim-plugin.properties" <<'EOF'
id=demo
class=testplugin.DemoPlugin
nativePackages=androidx.graphics.path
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

echo "==> 2. Check unknown --plugin fails fast with exit 2"
set +e
ERR="$(JAVA_HOME="$JDK" "$ROOT/apksim" --headless --plugin nonexistent-plugin-xyz "$APK" 2>&1)"
RC=$?
set -e
if [[ "$RC" -ne 2 ]]; then
  echo "FAIL: expected exit 2 for unknown plugin, got $RC: $ERR" >&2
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
# A screen of the plugin's own: shown over the app's, used, and gone with Back.
SCREEN="$(python3 "$ROOT/scripts/drive.py" "$PORT" activity 'demoscreen show' 'settle 5000 300' activity 'tap-text Demo screen' \
  'settle 5000 300' nodes back 'settle 5000 300' activity demoscreen 'settle 5000 300' activity)"
# The plugin places the windows: the button, which fills the screen, is pressed at its place on the panel and not beside it.
SCENE="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'demoscene on' 'settle 5000 300' nodes 'tap 20 20' 'settle 5000 300' nodes \
  'tap 200 400' 'settle 5000 300' nodes 'demoscene off' 'settle 5000 300' nodes)"
# The calls it hears of. A command with a thread of its own, one that fails there, a part of `ui`, `ui`'s own beside it, and a name apksim has.
PARTS="$(python3 "$ROOT/scripts/drive.py" "$PORT" democalls demoslow 'checked demoslow now' 'ui demo x' 'checked ui broken' 'ui stats' size 2>&1 || true)"
# In place of a command that only reads, a plugin's is still a write under a write lease.
LEASE="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'ui find x' claim 2>&1; python3 "$ROOT/scripts/drive.py" "$PORT" 'ui find x' 'ui stats' 'claim --force' 'claim release' 2>&1 || true)"
# The app on a second display: beside the device's, at its size, drawn, with keys of its own, gone with Back, and with the display.
SECOND="$(python3 "$ROOT/scripts/drive.py" "$PORT" back 'settle 5000 300' 'demodisplay add' 'settle 5000 300' "demodisplay show $TMP/second.png" \
  "demodisplay back $TMP/none.png" 'settle 5000 300' "demodisplay show $TMP/none.png" 'demodisplay add' 'settle 5000 300' \
  "demodisplay remove $TMP/none.png" 'demodisplay add' 'settle 5000 300' "demodisplay back $TMP/none.png")"
python3 "$ROOT/scripts/drive.py" "$PORT" quit >/dev/null 2>&1 || true
wait "$SIM_PID" || true

[[ "$(grep -o 'there=.*' <<<"$SECOND")" == "there=1 nodes=true shot=true width=320 touch=1 nav=2 keys=[23pad][29]
there=1 nodes=true shot=true back=true
there=0 nodes=false shot=false
there=1 nodes=true shot=true destroyed=true devices=0
there=1 nodes=true shot=true back=true" && -s "$TMP/second.png" ]] || { echo "FAIL: an activity on a second display: $SECOND" >&2; exit 1; }
[[ "$(grep -c "testplugin.DemoPlugin.DemoScreen" <<<"$SCREEN")" == 2 ]] || { echo "FAIL: the plugin's screen did not open, close and open again: $SCREEN" >&2; exit 1; }
grep -q "Demo tapped" <<<"$SCREEN" || { echo "FAIL: a tap did not reach the plugin's screen: $SCREEN" >&2; exit 1; }
[[ "$(grep -o 'text="Demo [a-z]*"' <<<"$SCENE" | tr '\n' ' ')" == 'text="Demo screen" text="Demo screen" text="Demo tapped" text="Demo tapped" ' ]] \
  || { echo "FAIL: touches do not go through the scene's panel: $SCENE" >&2; exit 1; }
grep -q "demoscreen: changesApp: java.lang.ArrayIndexOutOfBounds" "$TMP/run.log" || { echo "FAIL: a changesApp that throws was not reported" >&2; exit 1; }
echo "$LEASE"
[ "$(grep -c "in place of apksim's own" <<<"$LEASE")" = 1 ] && grep -q 'ui find x -> error: write lease held' <<<"$LEASE" && grep -q 'ui stats -> {' <<<"$LEASE" || {
  echo "FAIL: a write lease let another client run a plugin's command" >&2; exit 1; }
for WANT in 'heard [getInstalledPackages[5], getString[' ', android_id]] and answered, first before onInstall' 'waited on apksim-plugin-demoslow' 'failed error: demoslow takes nothing' 'a part of ui, 3 words' 'failed error: a part that fails' 'ui stats -> {'; do
  grep -qF "$WANT" <<<"$PARTS" || { echo "FAIL: no '$WANT' in: $PARTS" >&2; exit 1; }
done
if grep -q "the plugin's size" <<<"$PARTS"; then echo "FAIL: a plugin's command hid apksim's: $PARTS" >&2; exit 1; fi
grep -qE "callAs=true shared=true connection=true testRun=false credential=true places=(none;)?(12.5;)+none;" <<<"$HOOKS" || { echo "FAIL: a call as another app, a shared file, a connection, a service of Robolectric's or the location: $HOOKS" >&2; exit 1; }
grep -q "greeting=hi_plugin" <<<"$OUT" || { echo "FAIL: missing option value in $OUT" >&2; exit 1; }
grep -q "installed=true" <<<"$OUT" || { echo "FAIL: onInstall not called: $OUT" >&2; exit 1; }
grep -q "appCreated=true" <<<"$OUT" || { echo "FAIL: onAppCreated not called: $OUT" >&2; exit 1; }
grep -q "resolved=yes" <<<"$OUT" || { echo "FAIL: external bound service not visible to resolveService: $OUT" >&2; exit 1; }
grep -q "sys=true" <<<"$OUT" || { echo "FAIL: lazy system service not resolved: $OUT" >&2; exit 1; }
grep -q "\[demo-plugin\] shutdown ok" "$TMP/run.log" || { echo "FAIL: onShutdown not called" >&2; cat "$TMP/run.log" >&2; exit 1; }

echo "==> 5. An app's native methods, and a plugin's screen alone"
if holds "$APK" classes 'Landroidx/graphics/path/ConicConverter;'; then
  # The classes of that cache were translated without the plugin, so a launch with it must not take them.
  if [[ -f "$ROOT/work/app.aot" ]]; then JAVA_HOME="$JDK" "$ROOT/apksim" --build-apk-aot "$APK"; fi
  launch natives.log
  NATIVES="$(python3 "$ROOT/scripts/drive.py" "$PORT" demonatives quit)"
  wait "$SIM_PID" || true
  grep -q "natives=2507 apkAot=false" <<<"$NATIVES" || { echo "FAIL: the plugin did not answer the app's native method, or not in the plugin launch's own translation: $NATIVES" >&2; exit 1; }
fi
launch alone.log --no-activity --feature android.hardware.touchscreen=false
ALONE="$(python3 "$ROOT/scripts/drive.py" "$PORT" 'demoscreen show' 'settle 5000 300' 'rec checkpoint now' touchmode config quit)"
wait "$SIM_PID" || true
grep -q "only a plugin's screen is open" <<<"$ALONE" || { echo "FAIL: a checkpoint of a plugin's screen alone: $ALONE" >&2; exit 1; }
grep -q "config -> .*-touch .* dpad/" <<<"$ALONE" || { echo "FAIL: a device without a touchscreen: $ALONE" >&2; exit 1; }

echo "plugin-check: ALL PASSED"
