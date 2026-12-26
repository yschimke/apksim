> **What to review:** only the last commit, [c92214d2](https://github.com/aglose/apksim/pull/@wear-watch-faces-1052@/commits/c92214d2d39676d4f1dd917aa8d79a75dd71fd03). The three before it are #1440, to be reviewed there. I rebase this when it lands.

Part of #1052 (watch faces).

**Problem**

apksim has no Wear OS system UI, and that is what draws an app's watch face, tells it that the watch is ambient and fills its complication slots. So a watch face app could be launched but its face could not be seen.

**Change**

- `watchface list` names the app's faces, and `watchface show COMPONENT` draws one on a screen of the app's stack. Taps, screenshots, `ambient on|off`, `home` and `recreate` work on it.
- `watchface set SLOT SOURCE` puts one of the app's own complications in a slot, and `watchface style SETTING=OPTION` changes the style. The face's own default sources are used where they are in the app.
- The part that talks androidx's watch face protocol is in the tile host's APK, for the same reason as for tiles: each call crosses as a parcel, so it works for apps shrunk by R8. That APK grows from 0.7 to 1.2 MB. As before, it needs a source checkout and `scripts/build-tile-host.sh`.
- Nothing is loaded before the command is used, so the cost for other launches should be neutral.
- A face that throws as it is made ends the app, as the uncaught exception it is. A tile host that is missing or doesn't work is an error in the answer.
- CI: `scripts/wear-watch-face-check.sh`, in the smoke test's `wear` part, on a small face added to the watch face fixture. It takes about 10 s here.
- Docs: `docs/internals/wear-watch-faces.md` and the website's device page.

**Siblings**

This is a new feature, not a fix for a report. The other kind of watch face, the Watch Face Format, has no code of its own and is drawn by a runtime of Google's. It is not in this PR.

**Checked locally**

On a Mac mini (Apple Silicon), headless: `wear-watch-face-check.sh` and `wear-tile-check.sh` pass on this branch, and `wear-complication-check.sh` on the one that follows it.

On Linux x64, headless, on main at b7a8f719:

- `wear-watch-face-check.sh`, `wear-complication-check.sh`, `wear-check.sh`, `wear-home-check.sh` and `wear-tile-check.sh` pass.
- To see that the check proves something, I broke 18 behaviours one at a time, among them the default source, updates in both ways, a touch that wakes the watch, burn-in protection and the choices kept over `recreate`. It failed for 16. The other two are the tick a minute (by hand, below) and a second place that tells the face it is hidden, which the first already does.
- By hand: the ambient time moves on after a minute, and doesn't without the tick. A small `CanvasWatchFaceService` of the older library is drawn, also after `home`. A face that throws ends the app.
- Before the last rebase: Google's `WatchFaceKotlin` sample, unmodified (its last version before it was removed from wear-os-samples): it is drawn, all three style settings change it, and it goes ambient and back.
- The same sample built with R8 works too. It needed one keep rule for a class that only its XML names.
- `kill-restore` brings the face back, with its default style and sources.
- The quick checks: 91 of 94 pass on the branch that follows this one. The runner hook check failed there and passes when run alone. The network tap check also fails here on unmodified main, and the h2 check fails because my copy of the Conscrypt jar has no Linux library.

**Not done**

- Not run in a window on the Mac, on arm64 Linux or in the Docker image. Launch times were not measured, and nothing was compared with a real watch.
- No face from the Play Store was tried, and no face drawn with OpenGL.
- Complications of other apps and of the system (battery, date, steps): those slots stay empty. The next PR adds the system's.
- The style editor, a face's configuration screen, and previews.
- Faces of the older wearable library only get drawn, without ambient mode or taps. That was tried with a small one of my own only.
- `settle` does not end on a face that draws every second.
