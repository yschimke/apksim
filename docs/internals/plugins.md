# Opt-in Plugin Architecture (`dev.apksim.plugin`, `Plugins`, `ExternalBinders`)

Issue #1051 adds a strictly opt-in plugin SPI for external SDKs and services (such as Credential Manager,
Firebase, Play Billing, GMS Location, Play Core, and GMS Wearable Data Layer) without adding dependencies,
startup time, or memory to ordinary launches or standby JVMs.

## Guardrails

1. **No extra core dependencies:** `work/lib/` and `work/runtime/lib/` never hold plugin jars or their
   private dependencies. A plugin is a jar anywhere, with private dependencies
   in `lib/*.jar` beside it.
2. **Zero overhead when disabled:** No `ServiceLoader` or directory scanning runs on ordinary launches.
   Every core hook site guards on `Plugins.ACTIVE` (`static final boolean`, `false` unless `-Dapksim.plugins`
   is non-empty).
3. **Explicit activation:** `--plugin FILE.jar` (repeatable) and `--plugin-opt <id>.<key>=<value>`. A file that is not there
   or has no `META-INF/apksim-plugin.properties` fails with exit code 2 before the JVM starts.
4. **Standby isolation:** Any `--plugin` launch forces a cold launch (`WARM_OK=""`), never attaches to an
   ordinary standby JVM, and never spawns one.

## SPI (`dev.apksim.plugin`)

- `ApksimPlugin`: `id()`, `order()`, `onInstall(PluginContext)`, `onCall(className, method, args)`, `onReset()`.
- `PluginContext`:
  - `addSystemService(name, supplier)` — lazy Binder lookup via `LazyBinderServices.onMiss`, in place of an empty one that Robolectric has
    under the name (`credential`)
  - `addBoundService([component,] matcher, handler)` — backed by `ExternalBinders` (shared with core
    platform services such as Wear Health Services and Wear Weather) and surfaced in
    `ShadowSimPackageManager.queryIntentServices` / `resolveService`. With a component it outlasts a test
    (`ExternalBinders.registerLasting`)
  - `addActivityResultHandler(handler)` — activities outside the app that it starts, for a result or not, in a test run
    too (`ExternalBinders.registerActivities`)
  - `addPackage(info, activities, services)` — synthetic package/component visibility, with the package's providers and granted
    permissions; adding one again merges
  - `addCommand(name, handler)` — control channel commands dispatched from `Host.runCommand`. A handler
    whose `changesApp(args)` is true runs after the input sent before it, and the flight recorder keeps the command.
    One whose `background(args)` is true gets a thread of its own, for a command that waits or dumps the heap: the frame
    loop goes on. A name of two words (`"ui theme"`) makes that part of one of apksim's own commands the plugin's, asked
    first, except what apksim answers before the command reaches `runCommand` (`ui rev|tree|at`,
    `settle`, `wait`). A name of one word never replaces a command of apksim's. Under a write lease (`claim`) a plugin's
    command counts as a write. A test run (`adb shell apksim`) has a plugin's commands of one word without a thread of their own
    On the main thread it runs without the app's StrictMode thread policy, which is back afterwards: one with `penaltyDeath`
    ended an app when a plugin read its accounts from preferences
  - `command(args...)`: runs a control command, apksim's own or a plugin's, and returns its answer: a face that an app installs is shown with
    `command("watchface", "show", FILE)`. On the main thread only, where commands run, and an answer that is an error is thrown as an
    `IllegalStateException`. So is one before `Host` takes commands: in `onInstall`, `Application.onCreate` and what those post. A test run has
    only the plugins' commands. The flight recorder leaves the command out, since a replay has the plugin run it again. Not
    done: the touches and keys that `tap`, `swipe` or `type` makes are still recorded, so a replay has those twice
  - `addWearManager(className, factory)`: a manager of the Wear SDK's that apksim lacks, which `Sdk.getWearManager` then answers on a watch, made
    for each call. The class is the plugin's too, so its package goes in `appPackages`. apksim's own managers come first
  - `addLocationObserver(observer)` — receives simulated fixes from `LocationSim`, and null when there is no location any more. In a test
    run too, where `--location` starts with the first observer
  - `addTileRenderer(renderer)`: who draws the app's tiles and Wear widgets ("Renderers" below)
  - `loadApk(file)`: a context with the code, native libraries and resources of an APK of the plugin's, which sees nothing of the app or
    the plugin (`SystemApks`; the way apksim loads its own tile host, wear-tiles.md "Why an APK of its own")
  - `callAs(packageName, action)` — a call to the app's service or callback as from a package the plugin added:
    `Binder.getCallingUid` names that one meanwhile
  - `share(file)` — a `content://` address by which the app reads a file of the host's (`PickedFiles`)
  - `openConnection(url)` — a connection of the plugin's that is recorded, replayed and slowed down as the app's (`Net`)
  - `testRun()` — whether this is `--instrument`, whose activities and services Robolectric only records
  - `application()`, `options()`, `currentTimeMillis()`

## Descriptor (`META-INF/apksim-plugin.properties`)

```properties
id=my-plugin
class=com.example.MyPlugin
# Optional: classes the app itself uses.
appPackages=com.example.sharedlib
# Framework methods whose calls the plugin hears of:
calls=android.telephony.TelephonyManager.getImei,android.provider.Settings$Secure.getString
```

When `appPackages=...` is set, `AppClasses.open` serves matching `.class` bytes from the plugin's
`URLClassLoader` to APK DEX code. They are then the only copy: list every package of the plugin's that they use, and give the
plugin's own class (in `class=`) none of those packages, since it is loaded before.

An app's other processes (app-processes.md) run without the plugins of the first.

`calls` names framework methods, all overloads, whose every call is told to `ApksimPlugin.onCall` before it runs
(`Plugins.watched`, in front of what `InvokeDynamicSupport` binds), the app's `attachBaseContext` included. In the descriptor
rather than registered, because a launch binds each method's call site for good at its first call. Name the class that has the method's body
(`android.app.ApplicationPackageManager`, not `PackageManager`), and a method that is native or that Robolectric or apksim
has a shadow of: `android-all-flat.jar` calls the others directly. A name that matches nothing is not reported.

## Service plugins (`api=1`)

A descriptor with an `api` line is a service plugin, the smaller kind that upstream has
(external-binders.md "Local service plugins", `ServicePlugins`): of `PluginContext` it has `application()`,
`addPackage(info, services)`, `addBoundService(component, matcher, handler)`, `addTileRenderer(renderer)`, `addActivity(matcher, handler)` `addCommand(handler)`, `addSystemService(name, binder)` and `addWearManager(type, manager)`, only during `onInstall`, and `command(...)`,
`testRun()`, `openConnection(url)`, `postOnMain(action)`, `loadApk(file)` and `portable()`; it gets a new instance for each test, closed after it. Its descriptor may have `shares=` and `calls=` (`onCall` with a Throwable), which external-binders.md describes.
The ART engine also has `addControlCommand`, `addActivityResultHandler(function)` and `addWatchFaceRenderer`, and refuses `addActivity`, `addCommand` and `loadApk`. The launcher reads the line and hands the jar to the one loader or the other; the
interfaces are the same ones, so a service plugin built against either runs on both. Both kinds can be in one launch.

## Renderers
What draws a tile, a Wear widget or a face in the Watch Face Format can be a plugin's. Either kind of plugin can bring one.

**Tiles and widgets:** `PluginContext.addTileRenderer(TileRenderer)`. Renderers are asked in the order they were added each time a tile or
widget is put on the screen, by the `tile` command, by a tap beside the watch face or by adb. The first that returns a `Tile` has it; null leaves it to the next one, and in
the end to the tile host. The renderer gets the screen's context, the service, the tile's id, whether it is a widget and the container
asked for. It returns a view, and does what the system UI does on a watch: it binds the service, asks for the content, draws it and asks again when that is out of
date. The hook is there and not at "draw this layout" because the renderers there are (AndroidX's `TileUiClient`, for one) do the asking themselves.
apksim keeps which tile is shown, the `tile` command, input, screenshots, and the requests for an update, which it passes on.
- With a renderer that takes every tile, the tile host APK is not needed. For one it leaves, it is.
- What a renderer throws is in `tile`'s answer and in the tile's place on the screen, and the app goes on.
- A renderer that must not see the app's classes, or has resources of its own, is best an APK: `loadApk` and a view from its class loader.
- `widgetUpdates` is the service a widget's app binds to push new content. The app keeps it when the widget is off the screen, so it outlives the `Tile`.

**Faces in the Watch Face Format:** no interface of apksim's, as Android has one already. A runtime is a package with a wallpaper service of the category
`com.google.android.wearable.watchface.category.RUNTIME_WATCH_FACE_SERVICE` and androidx's `WatchFaceControlService`; androidx's
`WatchFaceRuntimeService` is the class to extend. A plugin adds both with `addPackage` and `addBoundService(component, matcher, handler)`, whose matcher
has to look at the intent's package as Android does. `watchface show FACE.apk` takes the app's own runtime if it is one, else that of
any other package (wear-watch-faces.md), and FACE.apk can be the app itself (`--no-activity`, as it has none). The tile host's client talks to it as to any face, so this needs the tile host.
A plugin whose service comes from `loadApk` creates it itself: `attach`, `onCreate`, then `onBind`, as the check's plugin does.

`scripts/renderer-plugin/Renderers.java` is a small plugin that draws tiles and a widget, made of nothing but this repository's own parts. `scripts/renderer-plugin-check.sh` runs it; `scripts/format-runtime-plugin-check.sh` is the one with a face's runtime.

Not done: a renderer in the app's other processes, `loadApk` with split APKs, and a runtime whose service starts others of its own package.

## Who uses it

android-simulator (`simulator/apksim-plugins/` there) builds plugins against this package and hands them to apksim with
`--plugin`: the stand-ins for Google Play services, Firebase's messages (`fcm`) among them, as one plugin; and
its tools that look into an app (`strictmode`, `leaks`, `ui theme`), in the runtime here for a while.
A car's host is in the runtime (car-apps.md), whose `car` command comes before a plugin's of that name, and so is the XR headset
(xr.md). Here are aglose's own two pilots, for the location client and the Wearable Data Layer.
A hook goes in here when such a plugin needs it, and out when none does.

## Verification

```bash
scripts/plugin-check.sh                          # this checkout, with testapks/library-fixture
scripts/plugin-check.sh APK
scripts/plugin-check.sh --image IMAGE APK        # the same in the Linux image (ci-smoke.sh's part `app`)
```
It makes a small plugin and uses each hook, services and commands among them.
