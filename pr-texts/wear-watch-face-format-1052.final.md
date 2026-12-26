> **What to review:** only the last two commits, [45336913](https://github.com/aglose/apksim/pull/@wear-watch-face-format-1052@/commits/453369130a5a6398eaf57277e6ddf348b9937279) (the format) and [a3f65a30](https://github.com/aglose/apksim/pull/@wear-watch-face-format-1052@/commits/a3f65a30bf46799167b681fc24ac9d40a2ea1a8c) (the watch's own values). The four before them are #1440 and #@wear-watch-faces-1052@, to be reviewed there. I rebase this when they land.

Part of #1052 (watch faces). Animations in these faces also need #1441.

**Problem**

Most new watch faces are in the Watch Face Format: an APK with XML and pictures and no code, which a watch draws with a runtime app of Google's. apksim could only show faces that are written in code.

A face also asks for the watch's own complications by number: battery, date, steps and so on. apksim only had the sources in the app's APK, so these slots stayed empty. A face in the Watch Face Format has no sources of its own, so all its slots did.

**Change**

- Launch Google's runtime as the app, then `watchface show FACE.apk`. The face is put beside it as a package with resources only, and the runtime draws it. Styles, taps, screenshots and `ambient on|off` work as for any face.
- The runtime is Google's, so it is not in the repo, the image or a release. The docs say how to pull it from a Wear OS emulator.
- `WearSystemComplications` has battery, date, time, world clock, day of week, day and date, steps, heart rate, and unread notifications. A face's default sources are filled in when it is shown, and `watchface set SLOT battery` chooses one.
- They follow the simulated device: `sensor steps`, `sensor heart-rate`, the language, 12 or 24 hours, and the app's notifications. The battery is always full, as apksim has nothing that sets it. These are looked at once a second, only while a slot shows them. `settle` skips that look.
- `getResourcesForApplication` now gives another installed package's own resources. Robolectric's are empty for any package but the app's.
- The Wear SDK classes that the runtime asks for: the ambient controller for watch faces, `AppLaunchTransitionHelper` (nothing is animated) and the `VERSION_CODES` constants. `DisplayOffloadManager.instance()` answers that there is no second display processor.
- `recreate` brings back the face shown last, no longer the first.
- Nothing is loaded before the command is used, so the cost for other launches should be neutral.
- The tile host's APK now has watchface-data 1.3.0-alpha07, because 1.2.1 can't read the colour settings these faces have.
- CI: `scripts/wear-watch-face-check.sh` now also shows a face without code and the watch's own values. As Google's runtime can't be in CI, the fixture has a small stand-in for it.

**Siblings**

- A question about another package that Robolectric answers as if that package had no APK: `grep -n "getResourcesForApplication\|getApplicationIcon\|getApplicationLabel\|getProperty" runtime/src/main/java/dev/apksim/health/ShadowSimPackageManager.java`. The icon and `getProperty` already read the package's own APK. `getResourcesForApplicationAsUser` is a hidden API and still answers null.
- A default source of a face that nothing answers: `grep -n "SystemDataSources\|systemDefault" -r runtime/src wear-tile-host/src`. App shortcuts, next event, sunrise and sunset, and favourite contact are not done, as nothing here has that data. Their slots stay empty, as before.

**Checked locally**

On a Mac mini (Apple Silicon), headless: `wear-watch-face-check.sh`, `wear-complication-check.sh` and `wear-tile-check.sh` pass. Google's runtime was not run there.

On Linux x64, headless, on main at b7a8f719:

- `wear-watch-face-check.sh`, `wear-complication-check.sh`, `wear-home-check.sh`, `wear-tile-check.sh` and `wear-check.sh` (plain, modern and buttons) pass.
- I broke 8 behaviours of this PR one at a time, such as another package's resources, the face after `recreate` and the default sources. It failed each time.
- With the runtime from the Wear OS 6.1 emulator image (334500020), Google's samples SimpleDigital, Flavors, Weather and Complications are drawn. Complications shows the watch's steps in a slot.
- The quick checks: 91 of 94 pass in the last full run. The runner hook check passes when run alone; the network tap and h2 checks also fail in this container without the change.

Before the last rebase:

- SimpleAnalog sweeps at 15 fps and changes for ambient, with #1441. PhotosMulti is drawn. Flavors takes its three style settings.
- A face that was built again is shown with its new colours, and a broken APK leaves the shown face as it was.
- The types, texts and titles of the watch's own values are those of the system UI in that emulator image. I read it and did not run it.

**Not done**

- The four sources above, taps on the watch's own complications (they open the watch's own apps), the user's photos, and Watch Face Push.
- Google's Complications sample draws only for new data, and there a changed text shows one update late. The runtime records the new text at once and HWUI draws an older layer. The cause is open. Faces with a clock hide it.
- The language and 12 or 24 hours were tried by hand only, before the last rebase.
- The Wear SDK classes above have no automatic check, as only Google's runtime uses them.
- Not run in a window on the Mac, on arm64 Linux or in the Docker image, and nothing was compared with a watch.
