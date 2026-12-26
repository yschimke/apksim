> **What to review:** only the last commit, [45dd5f96](https://github.com/aglose/apksim/pull/@wear-face-picker-1052@/commits/45dd5f96891f33b6951238583770db479196ea3d). The nine before it are #1434, #1439, #1440, #@wear-notifications-1052@, #@wear-watch-faces-1052@ and #@wear-watch-face-format-1052@, to be reviewed there. I rebase this when they land.

Part of #1052 (the watch's own screens). A developer of a watch face needs to test it where the user has it: picked on the watch, behind the app, with the watch's own signs over it. With `--launcher`, one of the app's watch faces can now be the watch's own.

**Problem**

- With `--launcher` the watch face is always a plain clock, also for an app that has a watch face.
- `watchface show` puts the face in an activity on the app's own stack, which the app's lifecycle callbacks see.

**Change**

- A finger that stays on the face, or `launcher faces`, leads to a list: the clock and the app's faces, with the preview pictures of its manifest. A tap picks one.
- With `--launcher`, `watchface show` picks one too, also a face in the Watch Face Format, and needs no activity. `watchface remove` brings the clock back.
- The picked face stays bound while other screens or the app are in front, and is told that it is not visible. After `restart` it is bound again when the face is next in front.
- A finger that stays or moves is no tap for the face.
- The dot for notifications and the ongoing activity are drawn over it.
- A face that cannot be drawn leaves the clock there. The log and `watchface` say why.
- Without the option `watchface` works as it did: `FaceActivity` and the new screen share `WearWatchFaces.Shown`.

**Cost when not used**

- Neutral. `WearWatchFaces` is loaded by the first `watchface` command or the first look at the list.

**Checked locally**

- Linux x64, JDK 24, no GPU: `WEAR_HOME=1 scripts/wear-watch-face-check.sh`, new, in part `wear` of `ci-smoke.sh`: picked, held, tapped, swiped, covered, a notification, ambient with and without burn-in protection, a style, another font size, behind the app, the lock screen, `restart`, taken away.
- With the change taken out for each of these, that check fails (the first one on this commit, the others before the last rebase): being told that it is hidden, a swipe that is no tap, the clock after `watchface remove`, `restart`, a face that stays bound behind the app, the dot over it, and another font size.
- On Linux too, with all of it merged into `main` at 701b4e72, both modes of that script, `wear-complication-check.sh`, `wear-tile-check.sh` and every mode of `wear-home-check.sh` pass.
- Mac (M4, macOS 26.5, headless), on this branch and merged the same way: `wear-tile-check.sh`, `notification-reply-check.sh`, both modes of `wear-watch-face-check.sh`, `wear-complication-check.sh` and all four modes of `wear-home-check.sh` pass.
- `run-quick-checks.py` on that merge passes, except the network tap check, "Exit statuses of training", "crawl.py data comparison" and "Licence notices". The four also fail in this container without these PRs.
- By hand, on an earlier version: a tile host that does not work leaves the clock.

**Not done**

- Editing a face where it is picked: the `watchface` command does that.
- After `restart`, `watchface set` and `watchface style` do nothing until the face is in front again.
- The picked face is not remembered over a new launch, nor by a replay that starts at a checkpoint.
- Behind the lock screen `watchface show` opens the face in an activity and does not pick it.
- Faces are drawn by the tile host, which needs a source checkout.
- No check covers the ongoing activity over an app's face.
- Not compared with a watch. Not run: arm64 Linux and the Docker image.
