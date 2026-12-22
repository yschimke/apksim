# Wear OS tiles

A tile is not a screen of the app. The app has a `TileService` that answers a request with a layout, and on a watch the
system UI, another app, binds it, asks, and draws the layout with a renderer the app does not contain. apksim has no
system UI, so an app's tiles could not be seen at all. Issue 1052.

## Parts
- `WearTiles` (runtime): the `tile` command, finding the app's tiles in its manifest, and `TileActivity`, the screen a
  tile is on. Nothing loads it before the command is used, and an instance without it pays nothing.
- **The tile host** (`wear-tile-host/`, built by `scripts/build-tile-host.sh` into `work/runtime/wear-tile-host.apk`,
  0.6 MB): an APK of ours with one class, `TileView`, over androidx.wear.tiles and protolayout-renderer. It binds the
  service, speaks its AIDL and draws. `-Dapksim.tileHost=FILE` names another file.

## Why an APK of its own
The renderer needs the protolayout classes. An app has some of them, in the version it was built with, and a release build
has only the ones it uses, renamed by R8. A host that calls the app's classes by reflection therefore works for debug
builds and fails for the APKs people ship. (Home Assistant's release APK keeps the names `TileProvider` and
`TileRequestData`, but not what it does not call itself.)

So the tile host is loaded as a device loads the system UI: its own code and resources, seeing nothing of the app. Its
loader is a `PathClassLoader` over the APK with `SystemLoader` as parent (translator-and-caches.md "Code loaded at run
time", whose class cache keeps it). Both sides are in one process, but each one's `asInterface` finds a local binder of
the wrong class and makes a proxy, so every call crosses as a parcel, with the wire format of the library.
Images a tile names by resource id come from the app's resources, all else from the host's. `DexLoading` takes the host
for one of the system's files, so an app that targets API 34 does not stop it for being writable.

## What a tile gets
- Bind, `onTileAddEvent`, `onTileEnterEvent`, then the tile request with the device's size, density, font scale, shape and
  the renderer's schema version, and the resources request when the tile's `resourcesVersion` is a new one, or none when the
  tile brought its resources along (`ProtoLayoutScope`).
- `LoadAction`: a new request with the clicked state. Later requests keep its values but not the id of the click, as an app
  that acts on the click would do its work again on each refresh (androidx's own viewer sends no state at all then).
- `LaunchAction`: the activity starts above the tile, which gets the leave event, and Back returns to it (enter). A tile's
  `PendingIntent`s are sent.
- The timeline's entry for the current time, drawn again when the next one is due, and a new request after the tile's
  freshness interval.
- `TileService.getUpdater(context).requestUpdate(...)`: the library binds `androidx.wear.tiles.action.BIND_UPDATE_REQUESTER` of
  the system UI's package, which `WearTiles` answers through `ExternalBinders` from the first `tile show` on, by the wire
  format (the interface has two calls and the tile host has no part in it). The tile shown is asked for again, also when an
  activity is above it. A request already out is answered first and updates come a second apart (`TileView.update`), as an
  app may ask for one while it answers. How far apart a watch keeps them was not measured. For any other there is nothing to do, as `tile show` asks for it.
- Showing another tile, or Back, sends leave and unbinds, no more: the user still has the tile, and an app may delete its
  settings when one is removed. It keeps its id, and the add event is sent the first time only. `tile remove` is the user
  taking it away.
- **A failure is shown.** A service that throws in its request, or returns a failed future, answers nothing (its library
  logs it, tag `TileService`). After 10 s the screen says "Tile error: no answer to the tile request...", `tile` answers it
  too, and stderr has it. So is a layout the renderer refuses: `renderLayoutAndAttach`'s future fails for one, where
  `renderAndAttach`'s, the documented one, succeeds with nothing drawn.

`TileActivity` is registered with the PackageManager when a tile is first shown, and with
`FLAG_HARDWARE_ACCELERATED`: without it the window is a software one, which as on a device does not clip to outlines, and
every rounded button was square.

## Checked
- `scripts/wear-tile-check.sh` on the fixture's `CounterTile`, `BrokenTile`, `DeepTile` and `EagerTile` (`testapks/wearapp`,
  built with an older tiles library than the host on purpose): events, both actions, the state, an image of the app's, round corners, a timeline's second entry, the failures.
  In `ci-smoke.sh`'s app leg.
- By hand, unmodified: Home Assistant's release APK for Wear OS (2026.12.3, R8), all five tiles, signed out: each draws, its
  button opens the app and Back returns.
- By hand: a debug build of Google's `WearTilesKotlin` sample (Material 3 tiles), all 18 draw, with their images.

## Not done
- The Mac app, the Linux image and the releases do not ship the tile host: it needs a source checkout and an Android SDK.
- Health data for a tile's dynamic values (heart rate, steps), `onRecentInteractionEvents` in batches (the library makes
  them of enter and leave), the ambient state, a carousel of tiles, tile previews, Wear widgets, complications.
- The tile's screen is an activity of the app's process here: its `ActivityLifecycleCallbacks` see it, and
  `ProcessLifecycleOwner` calls the app visible, which on a watch they do not. A state the tile was given by a click is lost
  when the activity is made again (a new locale, font scale).
- `tile` in a test run (`--instrument`), which has no control channel of its own.
