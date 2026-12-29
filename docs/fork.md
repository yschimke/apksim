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
| A phone's home screen: `--launcher` on a phone ([phone-home.md](internals/phone-home.md)) | aglose, after the `widget` command. A launcher that looks like a maker's own is a plugin |
| Headset: `--device xr`, `xr` ([xr.md](internals/xr.md)) | aglose |
| Car apps: `car` ([car-apps.md](internals/car-apps.md)) | aglose |
| AI glasses: `--glasses`, `glasses` ([glasses.md](internals/glasses.md)) | aglose, after the headset |
| The app's data as a whole: `data`, `--data-from` and `adb shell content` ([storage-and-device.md](internals/storage-and-device.md)) | aglose, as two or three changes |
| `apksim os --headless` and the client's `ApksimApp` ([multi-app.md](multi-app.md)) | aglose |
| Sound of `MediaPlayer` and `SoundPool`, Ogg Vorbis ([media.md](internals/media.md) "Sound of MediaPlayer and SoundPool") | aglose, as three changes; `audiowatch` for all apps goes with `os --headless` |
| Microphone: `--mic live` with `micwatch`, and `MediaRecorder`'s sound ([media.md](internals/media.md) "Microphone") | aglose, as two changes; `micwatch` for all apps goes with `os --headless` |
| Wear SDK: versions, `RemoteInteractionsManager`, `WearSettings` ([wear.md](internals/wear.md)) | aglose, once the watch's own screens are in |
| Plugin hooks beyond aglose's service plugins: commands with names of their own, `command`, `calls`, `appPackages`, `addWearManager` ([plugins.md](internals/plugins.md)) | aglose, one at a time, each for a plugin that uses it. `plugin ID ARGS` and activity results are open there as #1610 and #1609: once they have landed, the plugins move to those and the fork's own goes |
| A plugin's renderer for tiles and Wear widgets, and its runtime for Watch Face Format faces ([plugins.md](internals/plugins.md) "Renderers") | aglose, open there as #1580 and #1579. `loadApk`, which the fork's plugins use for it, goes with them or stays out |
| Headphones and serial Bluetooth devices: `bluetooth connect`, `rfcommwatch` ([bluetooth.md](bluetooth.md)) | aglose, as two changes: headphones, then the serial sockets |
| Smaller ones: `battery`, `cutout`, `network rule`, a frozen clock, `debug rtl`, screen reader headings and actions, fixes to the native loader | aglose, one small change each |
| The runtime's libraries fetched from Google's copy of Maven Central first (`build.gradle.kts`) | aglose, ready |
| WebView on a Chromium, on Linux ([webview.md](internals/webview.md)) | Not decided. aglose's WebKitGTK does the same and comes first here too |
| The Linux build that android-simulator downloads, published after each change to `main` that passes CI (`linux-release.yml`), the Mac build added to it (`mac-release.yml`) and the client's jar (`client-release.yml`) | Removed once aglose publishes the same |

A change is made on a branch cut from aglose's `main`, small enough for one pull request there, and merged here as well. Once
aglose has landed it, aglose's version replaces the one here.
