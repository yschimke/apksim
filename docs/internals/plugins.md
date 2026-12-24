# Opt-in Plugin Architecture (`dev.apksim.plugin`, `Plugins`, `ExternalBinders`)

Issue #1051 adds a strictly opt-in plugin SPI for external SDKs and services (such as Credential Manager,
Firebase, Play Billing, GMS Location, Play Core, and GMS Wearable Data Layer) without adding dependencies,
startup time, or memory to ordinary launches or standby JVMs.

## Guardrails

1. **No extra core dependencies:** `work/lib/` and `work/runtime/lib/` never hold plugin jars or their
   private dependencies. Installed plugins live in `work/plugins/<id>/<id>.jar` (with optional private
   dependencies in `work/plugins/<id>/lib/*.jar`) or at an explicit jar path.
2. **Zero overhead when disabled:** No `ServiceLoader` or directory scanning runs on ordinary launches.
   Every core hook site guards on `Plugins.ACTIVE` (`static final boolean`, `false` unless `-Dapksim.plugins`
   is non-empty).
3. **Explicit activation:** `--plugin <id|/path/to/plugin.jar>` (repeatable) and
   `--plugin-opt <id>.<key>=<value>`, or explicit `plugins = id1, id2` in `defaults.conf`. Unknown plugin
   IDs or jars missing `META-INF/apksim-plugin.properties` fail fast with exit code 2 before JVM startup.
4. **Standby isolation:** Any `--plugin` launch forces a cold launch (`WARM_OK=""`), never attaches to an
   ordinary standby JVM, and never spawns one.
5. **Independent benchmarks:** `scripts/bench.py` and `scripts/startup-gate.py` accept `--plugins <id,...>`,
   with dedicated `scripts/plugin-startup-gate.json` and `scripts/plugin-footprint-gate.json` configs.

## SPI (`dev.apksim.plugin`)

- `ApksimPlugin`: `id()`, `order()`, `onInstall(PluginContext)`, `onAppCreated(PluginContext)`,
  `onCall(className, method, args)`, `onCycle(wallNowMs, elapsedNowMs)`, `onReset()`, `onShutdown()`.
- `PluginContext`:
  - `addSystemService(name, supplier)` — lazy Binder lookup via `LazyBinderServices.onMiss`
  - `addBoundService([component,] matcher, handler)` — backed by `ExternalBinders` (shared with core
    platform services such as Wear Health Services and Wear Weather) and surfaced in
    `ShadowSimPackageManager.queryIntentServices` / `resolveService`
  - `addStartServiceHandler(handler)` — external `startService` routing in `BackgroundWork`
  - `addBroadcastInterceptor(interceptor)` — broadcast interception in `TestActivities.ShadowSimContextImpl`
  - `addContentProvider(authority, provider)` — registers external providers in `ShadowContentResolver`
  - `addActivityResultHandler(handler)` — external `startActivityForResult` flows in `ActivityResults`
  - `addPackage(info, activities, services)` — synthetic package/component visibility
  - `addCommand(name, handler)` — control channel commands dispatched from `Host.runCommand`. A handler
    whose `changesApp(args)` is true runs after the input sent before it, and the flight recorder keeps the command.
    One whose `background(args)` is true gets a thread of its own, for a command that waits or dumps the heap: the frame
    loop goes on. A name of two words (`"ui theme"`) makes that part of one of apksim's own commands the plugin's, asked
    first, except what apksim answers before the command reaches `runCommand` (`ui rev|tree|at`, `db`, `content`,
    `settle`, `wait`). A name of one word never replaces a command of apksim's. Under a write lease (`claim`) a plugin's
    command counts as a write.
  - `showScreen(activityClass)` — an activity of the plugin's own over the app's, on the app's stack as a tile's or the
    widget home screen's is. The class comes from the plugin's loader (`Plugins.screen`, asked by `Host.start`), and it is
    given every configuration change itself. For a test run there is no such stack: it throws.
    A checkpoint and `kill-restore` leave it out, so a replay opens it again only from the recorded command, with `--plugin`
  - `addLocationObserver(observer)` — receives simulated fixes from `LocationSim`
  - `deviceRole()`, `scenePeerSocket()`, `application()`, `stateDir()`, `options()`, `currentTimeMillis()`

## Descriptor (`META-INF/apksim-plugin.properties`)

```properties
id=my-plugin
class=com.example.MyPlugin
# Optional escape hatches:
frameworkShadows=false
shadows=android.foo.Bar=com.example.ShadowBar:0
appPackages=com.example.sharedlib
# Framework methods whose calls the plugin hears of:
calls=android.telephony.TelephonyManager.getImei,android.provider.Settings$Secure.getString
```

When `frameworkShadows=true`, the launcher opts that launch out of `android-all-flat.jar` and
`-Dapksim.singleShadowMap=true` so `SimRunner.addLazyShadows` can register the plugin's shadows.
When `appPackages=...` is set, `AppClasses.open` serves matching `.class` bytes from the plugin's
`URLClassLoader` to APK DEX code.
`calls` names framework methods, all overloads, whose every call is told to `ApksimPlugin.onCall` before it runs
(`Plugins.watched`, in front of what `InvokeDynamicSupport` binds), the app's `attachBaseContext` included. In the descriptor
rather than registered, because a launch binds each method's call site for good at its first call. Name the class that has the method's body
(`android.app.ApplicationPackageManager`, not `PackageManager`), and a method that is native or that Robolectric or apksim
has a shadow of: `android-all-flat.jar` calls the others directly. A name that matches nothing is not reported.

## Who uses it

android-simulator (`simulator/apksim-plugins/` there) builds plugins against this package and hands them to apksim with
`--plugin`. Its car host was in the runtime here until it moved: the `car` command, its fixture and its check are there now.
Its tools that look into an app are a plugin too: `strictmode`, `leaks` and `ui theme` were in the runtime here for a while.
A hook goes in here when such a plugin needs it.

## Verification

```bash
scripts/plugin-check.sh
```
