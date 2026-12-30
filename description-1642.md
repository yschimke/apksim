Part of #1052. The small points from your reviews of #1484 and #1485.

**Problem**

- A watch face was not told that its surface had gone when it was taken away or another face took its place, so a render thread that ends in `surfaceDestroyed` stayed.
- A face heard `onVisibilityChanged` also when nothing had changed.
- A face that was made again (`recreate`, a change of language) gave its complications new ids.
- A face that its control service had not given in 20 s was said to have no control service.
- `watchface show FACE.apk` answered a path with a space in it with the usage line.
- `Sdk.VERSION_CODES` had no `WEAR_CINNAMON_BUN_1` and `_2`, and `website/pages/automation.md` did not name `show FACE.apk`.

**Change**

- `giveSurface` sets `mReportedSurfaceCreated`, so `Engine.detach` reports the surface as destroyed. `surfaceDestroyed` uses the engine's own `reportSurfaceDestroyed`, so it is reported once.
- `visible()` tells the engine of a change only.
- An id belongs to a face and a slot, as androidx documents for `ComplicationRequest.complicationInstanceId`, for as long as the app runs. The old source of a slot now ends before the new one begins, as both have that id. The copy of a picked face over the lock screen (#1643) has ids of its own.
- An update through the Wear SDK names the slot's id only. Each `ComplicationsManager` now keeps the sources it was told of, and a late update of a source that was replaced is refused.
- The log, `watchface` and the errors of `set` and `style` say `its control service gave no face in 20 s`. `no control service` is left for an app that has none.
- `show` joins its arguments, as `push` does.
- Both constants are there, as in the `wear-sdk.jar` of Android 37.2.
- The instance id is `apksim-N` again. No particular runtime needed the `wfId-` prefix. It is androidx's sign that a system gives an instance the same id each time, which apksim does not do. Without it a face reads `defaultInstance` as its `watchFaceInstanceId`.

I left one point as it is: `getResourcesForApplication` for an `ApplicationInfo` without a package name. Android 17 throws a `NullPointerException` there too: `ApplicationPackageManager` begins with `app.packageName.equals("system")`.

While no watch face of an app and no complication is shown, none of this runs, but for the two constants.

**Checked locally**

- `scripts/wear-watch-face-check.sh` covers the first five points, the late update and the copy's ids. The fixture has a new face, `BareFace`, a wallpaper without androidx that prints what its engine is told, and `CountComplication` prints its ids. It also replaces a source while its update waits, and `WEAR_HOME=1` shows and removes a copy of the picked face over the lock screen. With each of these seven changes taken out by itself, the check fails at that point. It takes about 20 s longer, as it waits for the message.
- The nine Wear checks pass on Linux x64. `WEAR_HOME=1 wear-watch-face-check.sh` passes too. Of the 144 quick checks 137 pass. The other seven (runner hook, network tap, Linux TUN, h2, kept session data, `crawl.py` data, licence notices) fail in this container for other branches too.
- On an Apple Silicon Mac, headless, at 20726760: both modes of the watch face check, the complication check and the tile check pass.
- The constants were compared with that `wear-sdk.jar` by `javap`. No check covers them.

**Not done**

- A path with two spaces in a row, or a tab: the control channel splits its line on whitespace, so `show` gets single spaces.
- An app that uses the Wear SDK itself, not through androidx: `wear-complications.md` says which of its updates are not checked, or are refused.
- The ids are not kept over a restart of the app.
- Not compared with a real watch.
