# This fork

[yschimke/apksim](https://github.com/yschimke/apksim) exists to bring changes to [aglose/apksim](https://github.com/aglose/apksim).
Its `main` is aglose's `main`, the pull requests open there, and what is being prepared for one. Nothing stays here for good:
what aglose does not want goes to [android-simulator](https://github.com/yschimke/android-simulator), which runs on apksim, or is
removed.

apksim itself is the place for how Android and its devices behave: phones, watches, cars, headsets, glasses, widgets, processes,
WebView, and the JVM client. Google Play services, other vendors' services and tools that look into an app are plugins in
android-simulator (`simulator/apksim-plugins/`), on the plugin API in [internals/plugins.md](internals/plugins.md).

## What is only here, and where it goes

| Part | Where it goes |
| --- | --- |
| Home screen for widgets: the `widget` command ([app-widgets.md](internals/app-widgets.md)) | aglose, next: the widget service it needs has landed there |
| Headset: `--device xr`, `xr` ([xr.md](internals/xr.md)) | aglose |
| Car apps: `car` ([car-apps.md](internals/car-apps.md)) | aglose |
| AI glasses: `--glasses`, `glasses` ([glasses.md](internals/glasses.md)) | aglose, after the headset |
| App data: `db`, `prefs`, `datastore`, `content`, `data`, `--data-from` ([storage-and-device.md](internals/storage-and-device.md)) | aglose, as two or three changes |
| `apksim os --headless` and the client's `ApksimApp` ([multi-app.md](multi-app.md)) | aglose |
| Wear SDK: versions, `RemoteInteractionsManager`, `WearSettings`, `WatchFacePushManager` ([wear.md](internals/wear.md)) | aglose, once the watch's own screens are in |
| Opening an activity on the paired phone or watch ([wearable.md](internals/wearable.md)) | aglose, open there as #1526 |
| Plugin hooks beyond aglose's service plugins: commands, activity results, `calls`, `appPackages` ([plugins.md](internals/plugins.md)) | aglose, one at a time, each for a plugin that uses it. As one lands, the fork's own goes |
| A plugin's renderer for tiles, Wear widgets and Watch Face Format faces: `addTileRenderer`, `loadApk`, another package's runtime ([plugins.md](internals/plugins.md) "Renderers") | aglose, as two changes: tiles after #1487, faces after #1485 |
| Smaller ones: `battery`, `cutout`, `network rule`, a frozen clock, `debug rtl`, screen reader headings and actions, fixes to the native loader | aglose, one small change each |
| The runtime's libraries fetched from Google's copy of Maven Central first (`build.gradle.kts`) | aglose, ready |
| WebView on a Chromium, on Linux ([webview.md](internals/webview.md)) | Not decided. aglose's WebKitGTK does the same and comes first here too |
| The Linux build that android-simulator downloads, published after each change to `main` that passes CI (`linux-release.yml`) and the client's jar (`client-release.yml`) | Removed once aglose publishes the same |

A change is made on a branch cut from aglose's `main`, small enough for one pull request there, and merged here as well. Once
aglose has landed it, aglose's version replaces the one here.
