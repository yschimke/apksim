# Wear OS Platform Compatibility (`com.google.wear.*`, `dev.apksim.wear.*`, `gms-wearable`)

Issue #1052 extends `apksim`'s Wear OS support so unmodified Wear OS APKs run and can be tested in CI
with zero startup or memory regression on ordinary phone launches and standby JVMs.

## Isolation Guarantee

- Core Wear platform services (`dev.apksim.wear.*`) are gated on `Device.peek().watch()` (or explicit
  Wear launch flags / commands) and never loaded on phone launches or standby JVMs.
- `com.google.wear.*` platform library stand-ins live in `apksim.jar` (automatically keyed by
  `ClassCache.keyPart` and preferred over compile-only stubs bundled in APKs) and load strictly on demand.
- GMS Wearable Data Layer (`gms-wearable`) lives in `plugins/gms-wearable/` and is built outside
  `work/lib/` into `work/plugins/gms-wearable/gms-wearable.jar` (`scripts/build-plugin.sh gms-wearable`).

## Subsystems

1. **Modern `wear-sdk` (`com.google.wear.*`) & unified ambient:**
   `Sdk` (`VERSION.WEAR_SDK_INT` / `WearApiVersion`, `WEAR_TIRAMISU_1..4` through `WEAR_CINNAMON_BUN_2`,
   `isApiVersionAtLeast`), `AmbientManager` (`createController(Context, AmbientOptions)` +
   `AmbientComponentState`), `RemoteInteractionsManager`, `WearSettings` (`isStatusBarEnabled`,
   `isDynamicColorThemingEnabled`, `isWristDetectionAutoLockingEnabled`), `ComplicationsManager`,
   `WatchFacePushManager`, and `DisplayOffloadService`. `ambient on [burnin] [lowbit]` and `ambient off`
   drive both legacy `WearableActivityController` and modern `AmbientManager`.
2. **Watch settings and declared properties:** `DeviceSettings` has a watch's `Settings.Global`/`Secure` defaults.
   `ManifestProperties.declare` gives a package a property its manifest lacks (the Watch Face Format runtime's version).
3. **Shared lazy external Binder seam:** `dev.apksim.ExternalBinders` (from #1051).
4. **Health Services:** health-services.md.
5. **Tiles:** wear-tiles.md. `--tile COMPONENT` runs `tile show` once the app is up, and the launcher shell shows tiles the same way.
6. **Complications, Watch Faces & DWF (`dev.apksim.wear.watchface.WatchFaceHost`):**
   `--watchface COMPONENT`, `--dwf-runtime APK`, `complication list|request`, `watchface list|show|ambient|tap|dwf`.
7. **Unified `WatchState` & Weather Provider (`dev.apksim.wear.WatchState`, `WeatherProviderBinder`):**
   `com.google.android.wearable.libraries.weather.provider.IWeatherProviderService` Binder, `watch state|weather ...`.
8. **Opt-in Wear System UI launcher (`dev.apksim.wear.launcher.WearLauncherHost`):**
   `--launcher`, `launcher status|enable|home|swipe left|right|tile N|picker|pick N|apps`.
9. **Paired phone↔watch GMS Wearable Data Layer (`plugins/gms-wearable`):**
   `--plugin gms-wearable` implements real GMS `IGmsServiceBroker.getService` (tx 46) → `IWearableService`
   SafeParcelable Binder IPC (`NodeClient`, `MessageClient`, `DataClient`, `IWearableListener`) and registers
   synthetic `com.google.android.gms` with the GMS signing certificate. By default, the mobile (`phone`) `apksim`
   hosts a project-scoped Unix domain socket broker at `/tmp/apksim-wear-<user>/<project>-<hash>.sock` (derived
   from the project root so separate checkouts never collide, outside `$HOME` for macOS `sandbox-exec`, and
   under macOS's 104-byte `sun_path` limit) and the watch `apksim` connects/reconnects automatically. Override
   with `--plugin-opt gms-wearable.pair=NAME`, an explicit Unix path (`broker=/path/to.sock`), TCP mode
   (`brokerListen=tcp:PORT` / `broker=tcp:HOST:PORT` or `tcp`), or `off` to disable.
   `--experimental-gms-wearable` (wearable.md) answers far more of the client (data items with assets, capabilities, channels,
   listener services). The plugin is kept for what that has not: instances of a project pair by themselves, pairing over
   TCP, and the `wearable` control command. Use one of them, not both.
10. **Fixture & CI verification:** `testapks/wear-platform-fixture/` + `scripts/wear-platform-check.sh`, besides `testapks/wearapp` + `scripts/wear-check.sh`.
