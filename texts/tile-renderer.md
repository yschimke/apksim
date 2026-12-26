> **What to review:** only the last commit, [2a0f3ff8](https://github.com/yschimke/apksim/commit/2a0f3ff8441a32ce2628f7362bd5eae5e2c005aa). The one before it is #1487, to be reviewed there. I rebase this when it lands.

Part of #1052. A developer of a tile or a Wear widget wants to know what a watch will do with it. The `tile` command draws with the AndroidX libraries, which are not what a watch runs. This lets those who have a watch's own renderer draw with that.

**Problem**

- A watch draws tiles and widgets with a package of Google's, `com.google.android.wearable.protolayout.renderer`, whose widget player is native code. AndroidX's player is another program. #1487 closes three differences I found (numbers declared inside a click, the operations a watch takes, the name above a widget), but only trying the real one finds the next.

**Change**

- `--jvm -Dapksim.tileRenderer=FILE` makes the `tile` command draw with that package's APK. The user takes it from a Wear OS emulator with `adb pull`; the docs say how. `tile show`, `refresh`, `remove`, the app's own updates and the three widget sizes all go through it.
- The tile host loads the package's classes and talks to them by reflection, through the interfaces that the watch's system UI uses.
- A tile or widget it refuses says so on the screen, as today. The renderer itself only logs it, or says nothing.
- **Nothing of Google's is in this repository, a release or an image.** Only names are: the interfaces, two classes, a property, log tags and lines of its dump.

**Cost when not used**

- Neutral. It is opt-in and AndroidX stays the default. The new class is loaded only with the option.

**Beside Wear OS 7's emulator (API 37, `sdk_gwear_arm64`, 454x454)**

<img src="https://raw.githubusercontent.com/yschimke/apksim/af978dca2e8239817d7584e058dc818ef2fda018/pairs/tile-renderer.png" width="560" alt="The test app's tile and small widget, drawn by the watch's renderer in apksim and on a Wear OS 7 emulator">

- The same test tile and widget. Places, sizes, corners and texts are the same. The emulator's font is a little wider.
- The tile's events differ (`a` and `ara`). The emulator removed and added the tile once more. Neither shows an enter event, see below.

**Checked locally**

- Linux x64 (JDK 24) and Mac (M-series, headless), with the renderer 1.6.1 of Wear OS 7.1's image: `WEAR_TILE_RENDERER=FILE scripts/wear-tile-check.sh`. The ordinary check passes on both too.
- Each of these was taken out, and the check failed: reading the renderer's log, loading its library, treating the APK as a system file, and the added and removed events.
- By hand on Linux, on an earlier version: Home Assistant's five tiles (signed out) and the 18 of Google's `WearTilesKotlin` sample look the same as with AndroidX. Google's two sample widgets have the same text and differ in at most 0.3% of the pixels.
- `run-quick-checks.py` passes, except the network tap check, which fails on an unmodified `main` in this container too.

**Not done**

- CI does not run the new check, as it has no such APK.
- The APK must be for the computer's CPU. Only version 1.6.1 was tried. There is no comparison with a real watch.
- It relies on names inside Google's package, so a later version could break it. The screen then says what failed.
- For an app that targets API 36 or later, the renderer leaves the enter and leave events to a job of the system UI's, which does not run here. The app never hears of them. One that targets 35 does.
- An app that keeps asking for updates is drawn about every 20 s, not every second, and such an update loses the state a click gave the tile.
- Health data and the ambient state.
