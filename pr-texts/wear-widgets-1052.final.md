> **What to review:** all of it. This is one commit on `main` and needs no other PR. It touches some of the same lines as #1439 and #@wear-watch-faces-1052@, so I rebase whichever lands later.

Part of #1052. A developer of a Wear widget (Glance Wear) needs to see it at each of the watch's sizes, tap it, and have the app update it. This adds that to the `tile` command, and ports what android-simulator already does.

**Problem**

- A Wear widget's service answers with a Remote Compose document, not a tile layout. `tile show` of one only timed out.
- An app that called `triggerUpdateAll()` crashed: the library asks wear-sdk for its `TilesManager` and got null.

**Change**

- `tile list` names the app's widgets too, and `tile show COMPONENT [large | small | tile]` shows one in the container it prefers, or in the one named. Taps, `nodes`, screenshots, Back, `tile refresh` and `tile remove` work as they do for a tile.
- The tile host plays the document with AndroidX's own Remote Compose player, at the sizes android-simulator measured on the Wear OS 7 emulator image. The host sees nothing of the app and they exchange parcels only, so apps shrunk by R8 work.
- `triggerUpdate()` and `triggerUpdateAll()` work: the new content the app sends is drawn without another request.
- In the tile host, `ServiceView` now holds what tiles and widgets share. It was cut out of `TileView`, which should behave as before.

**Cost when not used**

- Neutral, for phones and watches. An ordinary launch loads none of these classes (checked in the class loading log). `TilesManager` is loaded only by an app that asks for it.
- The tile host APK, which is built only from a source checkout, grows from 0.7 to 1.4 MB.

**Checked locally**

- Linux x64, JDK 24: `wear-tile-check.sh`, extended with two widgets in the fixture. It runs in part `wear` of `ci-smoke.sh`, against the image too.
- Each part was taken out in turn, and the check then failed for that reason: the preferred container, the clicks, the update service, `TilesManager`, `onRemoved`, the wait for the app to finish it, the message about missing metadata, content sent after a failure, and the position on the screen.
- Google's `WearWidget` sample, debug and shrunk by R8: both widgets draw, and the shrunk app's own update is drawn.
- android-simulator's seven sample widgets draw.
- Tiles again, because `TileView` changed: Home Assistant's released Wear APK 5 of 5 (signed out), Google's `WearTilesKotlin` sample 18 of 18.
- `wear-check.sh` (also with `WEAR_MODERN=1` and `WEAR_BUTTONS=1`), `wear-home-check.sh`, `wear-weather-check.sh`, `health-services-check.sh` and the strict docs build pass.
- `run-quick-checks.py` passes, except the network tap check, which fails on an unmodified `main` in this container too. ("Exit statuses of training" passes once `work/jdk.path` names the JDK.)
- Mac (M-series, macOS 26.5.2, headless): `wear-tile-check.sh` and `wear-check.sh`, also with `WEAR_MODERN=1`, pass.

**Not done**

- Not compared with a real watch. The sizes come from emulator screens of 227 and 216 dp. For other screens they are a guess, as the docs say.
- Visible events (`onEvents`) and live values from the watch, such as heart rate, are not sent.
- The app is told the renderer version that Glance falls back to (1.6.0), so newer Remote Compose operations are not offered.
- Remote Compose's player does not load a number that a document declares inside a click's own actions. android-simulator met one app where every button then did what the first one does. None of the apps above does that.
- `--instrument` runs have no `tile` command, and the image and releases still do not ship the tile host, both as for tiles.
- Not run: arm64 Linux, the Docker image, the Mac window.
