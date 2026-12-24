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
  - `addSystemService(name, supplier)` — lazy Binder lookup via `LazyBinderServices.onMiss`, in place of an empty one that Robolectric has
    under the name (`credential`)
  - `addBoundService([component,] matcher, handler)` — backed by `ExternalBinders` (shared with core
    platform services such as Wear Health Services and Wear Weather) and surfaced in
    `ShadowSimPackageManager.queryIntentServices` / `resolveService`. With a component it outlasts a test
    (`ExternalBinders.registerLasting`)
  - `addStartServiceHandler(handler)` — external `startService` routing in `BackgroundWork`
  - `addBroadcastInterceptor(interceptor)` — broadcast interception in `TestActivities.ShadowSimContextImpl`
  - `addContentProvider(authority, provider)` — registers external providers in `ShadowContentResolver`
  - `addActivityResultHandler(handler)` — activities outside the app that it starts, for a result or not, in a test run
    too (`ExternalBinders.registerActivities`)
  - `addPackage(info, activities, services)` — synthetic package/component visibility, with the package's providers and granted
    permissions; adding one again merges
  - `addCommand(name, handler)` — control channel commands dispatched from `Host.runCommand`. A handler
    whose `changesApp(args)` is true runs after the input sent before it, and the flight recorder keeps the command.
    One whose `background(args)` is true gets a thread of its own, for a command that waits or dumps the heap: the frame
    loop goes on. A name of two words (`"ui theme"`) makes that part of one of apksim's own commands the plugin's, asked
    first, except what apksim answers before the command reaches `runCommand` (`ui rev|tree|at`, `db`, `content`,
    `settle`, `wait`). A name of one word never replaces a command of apksim's. Under a write lease (`claim`) a plugin's
    command counts as a write. A test run (`adb shell apksim`) has a plugin's commands of one word without a thread of their own
  - `showScreen(activityClass)` — an activity of the plugin's own over the app's, on the app's stack as a tile's or the
    widget home screen's is. The class comes from the plugin's loader (`Plugins.screen`, asked by `Host.start`), and it is
    given every configuration change itself. For a test run there is no such stack: it throws.
    A checkpoint and `kill-restore` leave it out, so a replay opens it again only from the recorded command, with `--plugin`
  - `setWindowScene(scene)` — a `WindowScene` says where the app's windows are when they do not lie flat on the screen: which
    windows there are, the `Panel` each is on (a matrix to and from the screen), and what is drawn behind them. `Panels`
    answers `Host`, `HwRenderer`, `Nodes` and `AccessibleWindows` from it: a touch goes to the topmost window under it, at its
    place on the panel, and gives that window the focus; `nodes` has bounds on the screen; a window covers only what is on
    its own panel; Back on a panel that is no activity's window is the front activity's `onBackPressed`. `changed()` is
    asked in each turn of the loop, and the rest while drawing. Without a plugin each site is one check of a constant
  - `setAppNatives(natives)` — answers the native methods of a library the app brings, whose `.so` files need another device
    (`nativePackages` below)
  - `addDisplay(spec)` — a display beside the device's, on which the app starts activities ("A second display" below);
    `deviceDisplay()` is the device's own, for the keys and motion of input devices that are no touchscreen
  - `frontActivity()` — the activity in front
  - `addLocationObserver(observer)` — receives simulated fixes from `LocationSim`, and null when there is no location any more. In a test
    run too, where `--location` starts with the first observer
  - `callAs(packageName, action)` — a call to the app's service or callback as from a package the plugin added:
    `Binder.getCallingUid` names that one meanwhile
  - `share(file)` — a `content://` address by which the app reads a file of the host's (`PickedFiles`)
  - `openConnection(url)` — a connection of the plugin's that is recorded, replayed and slowed down as the app's (`Net`)
  - `testRun()` — whether this is `--instrument`, whose activities and services Robolectric only records
  - `deviceRole()`, `scenePeerSocket()`, `application()`, `stateDir()`, `options()`, `currentTimeMillis()`

## Descriptor (`META-INF/apksim-plugin.properties`)

```properties
id=my-plugin
class=com.example.MyPlugin
# Optional escape hatches:
frameworkShadows=false
shadows=android.foo.Bar=com.example.ShadowBar:0
appPackages=com.example.sharedlib
nativePackages=com.example.devicelib
# Framework methods whose calls the plugin hears of:
calls=android.telephony.TelephonyManager.getImei,android.provider.Settings$Secure.getString
```

When `frameworkShadows=true`, the launcher opts that launch out of `android-all-flat.jar` and
`-Dapksim.singleShadowMap=true` so `SimRunner.addLazyShadows` can register the plugin's shadows.
When `appPackages=...` is set, `AppClasses.open` serves matching `.class` bytes from the plugin's
`URLClassLoader` to APK DEX code. They are then the only copy: list every package of the plugin's that they use, and give the
plugin's own class (in `class=`) none of those packages, since it is loaded before.

`nativePackages=...` names packages of the app's whose native methods the plugin answers (`setAppNatives`, in `onInstall`: what
the app calls in `attachBaseContext` or a static initializer of its Application comes before). The launcher reads it with
`sed`, so it is one line that starts with the key, and passes them on as `apksim.nativePackages`, which the translator reads (`dex/PluginPackages`):
- their native methods get a Java body that asks the plugin (`PluginNatives`), so R8 may have renamed anything but the
  classes, and `System.loadLibrary` loads nothing for a library the plugin says is its own;
- they read `Build.FINGERPRINT` as `apksim/device` in a test run, where the field is Robolectric's; in a launch they read the
  field;
- what any of the app's code makes a WeakReference for in its first 5 seconds is held (`PluginNatives.weakly`): Jetpack XR's
  owner of its lifecycle, which nothing else holds after R8, was collected before the message that resumes it.
Translations made so have a key of their own in the class cache (`-nativesHASH`). An ordinary launch's have none of this.
A launch with such a plugin does not use the per-APK AOT cache (launch.md), whose classes were translated without it, and which
would come first on the class path.

An app's other processes (app-processes.md) run without the plugins of the first.

`calls` names framework methods, all overloads, whose every call is told to `ApksimPlugin.onCall` before it runs
(`Plugins.watched`, in front of what `InvokeDynamicSupport` binds), the app's `attachBaseContext` included. In the descriptor
rather than registered, because a launch binds each method's call site for good at its first call. Name the class that has the method's body
(`android.app.ApplicationPackageManager`, not `PackageManager`), and a method that is native or that Robolectric or apksim
has a shadow of: `android-all-flat.jar` calls the others directly. A name that matches nothing is not reported.

## A second display (`SecondDisplay`)

`addDisplay` makes a virtual device with one display, by the names, size, density and categories of its `DisplaySpec`, as the
companion app of AI glasses does on a phone. The app finds it in `VirtualDeviceManager` and `DisplayManager`. One at a time; it
goes with `AddedDisplay.remove()`. In an ordinary launch each place that asks for it is one check of a constant.
- **Activities**: a start whose options name the display, or that an activity there makes without options, goes to a stack of
  its own; launch modes, `CLEAR_TOP`, results and Back work in it as in the device's. The top of each stack is resumed, and
  each display has a focused window. `recreate()` keeps the display (`ActivityController.stayOn`). Removing it ends them, and
  one started for a result gives RESULT_CANCELED; `restart` and `process-death` end them too, where a device would bring them
  back after the latter. `Host.rootViews` leaves its windows out, so `nodes`, `shot`, touches and frames are the device's.
- **Configuration**: Robolectric gives every activity the device's. `configure` puts the display's size and density, no
  touchscreen and a D-pad in the activity's own resources; the rest (locale, font scale, night) stays the device's.
- **Drawing** (`Screen`): a renderer of its own draws every frame that is recorded, also when nobody looks. Drawing only
  for a screenshot lost the backgrounds of list items after the first picture: HWUI drops the display lists of
  Compose's layers when a frame that has them is recorded but not drawn.
- **Input** (`AppDisplay`): `motion` and `key` go to the window that has the keys, from an `inputDevice` that the plugin names.
  The windows start out of touch mode whatever the device is in.

Not done: the process ends with the device's last activity, though one is still on the display; a change of the device's
configuration does not reach a running activity there; in a test run it throws; the window on the Mac, `serve` and
recordings show the device alone; a start whose activity only declares a `requiredDisplayCategory` goes to the device.

## Who uses it

android-simulator (`simulator/apksim-plugins/` there) builds plugins against this package and hands them to apksim with
`--plugin`. Its car host, XR headset and AI glasses were in the runtime here until they moved: the `car`, `xr` and `glasses` commands,
their fixtures and their checks are there now. So are the stand-ins for Google Play services that were in `experimental/gms-*` and
`plugins/` here, as one plugin. Here are left aglose's own two pilots, for the location client and the Wearable Data Layer, and
`plugins/gms-wearable`, which pairs a phone and a watch by itself (wear.md).
Its tools that look into an app are a plugin too: `strictmode`, `leaks` and `ui theme` were in the runtime here for a while.
A hook goes in here when such a plugin needs it.

## Verification

```bash
scripts/plugin-check.sh                          # this checkout, with testapks/gaps-fixture's quiet APK
scripts/plugin-check.sh APK                      # with the test app's APK also `setAppNatives`, for its androidx.graphics.path
scripts/plugin-check.sh --image IMAGE APK        # the same in the Linux image (ci-smoke.sh's part `app`)
```
It makes a small plugin and uses each hook: services, commands, a screen of the plugin's own, a scene that shows the windows at
half their size, a second display with an activity of the app's, an app's native methods with and without a per-APK AOT cache of the app, and a plugin's screen with none of the
app's behind it.
