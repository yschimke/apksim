# Wear OS Platform Compatibility (`com.google.wear.*`, `dev.apksim.wear.*`)

Issue #1052 extends `apksim`'s Wear OS support so unmodified Wear OS APKs run and can be tested in CI
with zero startup or memory regression on ordinary phone launches and standby JVMs.

## Isolation Guarantee

- Core Wear platform services (`dev.apksim.wear.*`) are gated on `Device.peek().watch()` (or explicit
  Wear launch flags / commands) and never loaded on phone launches or standby JVMs.
- `com.google.wear.*` platform library stand-ins live in `apksim.jar` (automatically keyed by
  `ClassCache.keyPart` and preferred over compile-only stubs bundled in APKs) and load strictly on demand.
- The Wearable Data Layer is `experimental/gms-wearable`, outside `work/apksim.jar` (wearable.md).

## Subsystems

1. **Modern `wear-sdk` (`com.google.wear.*`) & unified ambient:**
   `Sdk` (`VERSION.WEAR_SDK_INT` / `WearApiVersion`, `WEAR_TIRAMISU_1..4` through `WEAR_CINNAMON_BUN_2`,
   `isApiVersionAtLeast`), `AmbientManager` (`createController(Context, AmbientOptions)` +
   `AmbientComponentState`), `RemoteInteractionsManager`, `WearSettings` (`isStatusBarEnabled`,
   `isDynamicColorThemingEnabled`, `isWristDetectionAutoLockingEnabled`), `ComplicationsManager`,
   and `DisplayOffloadService`. Any other manager is a plugin's (plugins.md, `addWearManager`): `WatchFacePushManager`,
   which `androidx.wear.watchfacepush` calls, comes from android-simulator's `watch-face-push`, and without it that library fails with a `NoClassDefFoundError`. `ambient on [burnin] [lowbit]` and `ambient off`
   drive both legacy `WearableActivityController` and modern `AmbientManager`.
2. **Watch settings:** `DeviceSettings` has a watch's `Settings.Global`/`Secure` defaults.
3. **Shared lazy external Binder seam:** `dev.apksim.ExternalBinders` (from #1051).
4. **Health Services:** health-services.md.
5. **Tiles:** wear-tiles.md. `--tile COMPONENT` runs `tile show` once the app is up.
6. **Complications and watch faces:** wear-complications.md and wear-watch-faces.md. `--watchface COMPONENT` runs `watchface show` once the app is up.
7. **Watch state and weather (`dev.apksim.wear.WatchState`, `Weather`):** `sensor worn`, `watch`, `watch step-goal N` and
   `watch weather ...` (control-commands.md, wear-weather.md).
8. **The watch's own screens behind an app (`WearHome`, `--launcher`):** wear-home.md.
9. **A paired phone (`--experimental-gms-wearable`):** wearable.md. `RemoteInteractionsManager` is the Wear SDK's side of opening an
   activity on the phone: `RemoteActivityHelper.availabilityStatus` is available while a phone is connected, as the pilot tells it
   (`WearableActivities.peersChanged`), and its `startRemoteActivity` goes by the helper's own broadcast. With this SDK the
   helper (1.2.0) hands it only the link and its categories, so the node it was given is lost (read in the library, not tried on a watch).
10. **Fixture & CI verification:** `testapks/wear-platform-fixture/` + `scripts/wear-platform-check.sh`, besides `testapks/wearapp` + `scripts/wear-check.sh`.
