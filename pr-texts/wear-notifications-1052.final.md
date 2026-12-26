> **What to review:** only the last commit, [3014f40f](https://github.com/aglose/apksim/pull/@wear-notifications-1052@/commits/3014f40fa1105c22093d7c194384443f41035d60). The two before it are #1434 and #1439, to be reviewed there. I rebase this when they land.

Part of #1052 (the watch's own screens). A developer needs to test that the app's notifications can be read, answered and dismissed on the watch itself, and that a workout, timer or call leads back to the app from the watch face. This adds both, only with `--launcher`.

It uses `notifications reply` from #1434 and the screens of #1439.

**Problem**

- With `--launcher` there is a watch face, and nothing on it shows that the app has posted something. A test can call `notifications`, and it cannot do what the user does.
- An app says that something goes on with `androidx.wear.ongoing`. A watch then shows it on the face and in its list of apps, and a tap leads back. Neither could be seen or tapped in apksim.

**Change: notifications**

- The face has a dot while the app has notifications. A swipe up, or `launcher notifications`, leads to the list, with the newest first.
- A tap opens one, with its whole text, its messages or its picture, then Open, its actions and Dismiss. The list ends with Clear all.
- An action that takes a reply leads to a screen with a field and the action's choices, or the choices alone where it takes no other text. `type` and `tap-text` work there.
- The buttons run the code of the `notifications` command, so Open, or a reply that starts an activity, brings the app to the front.
- The screens follow what the app posts and takes back. The list stays where it was scrolled to, and a reply that is being typed is left alone.
- The summary of a group is not listed beside its group. It goes away with the last of the group, as in a device's shade.
- They are drawn from the notification's title, text, messages and picture. Custom views that an app made for a phone's shade are not used.

**Change: ongoing activities**

- The newest one is at the bottom of the watch face, with its icon and status. All of them are above the apps, with their titles too. A tap sends the touch intent.
- Timers and stopwatches count with the app's clock. `settle` still answers while they do.
- `notifications ongoing` lists them with their status now, and `notifications ongoing N` taps one. Both work without `--launcher`.
- `WearOngoing` reads the library's data from its parcel. It does not call the app's copy of the library, whose methods R8 renames. What the ongoing activity leaves out comes from its notification.

**Cost when not used**

- Neutral. `WearNotifications` is loaded when its screen is first shown. `WearOngoing` is loaded for the command, or for an app that has notifications while one of these screens is up. Without `--launcher` no screen of this runs.

**Checked locally**

On `main` at b7a8f719 with #1434 and #1439:

- Linux x64, JDK 24, no GPU: `scripts/wear-home-check.sh` with `WEAR_NOTIFICATIONS=1` and with `WEAR_ONGOING=1`, both new, in part `wear` of `ci-smoke.sh`.
- With the change taken out for each of these, a check fails: an open notification that changes, a reply left alone while typed, the place in a scrolled list, the screen left behind by a reply that starts an activity, Dismiss, screens that follow the app, a touch intent that brings the app back, a stopwatch that counts, and a swipe that starts on the ongoing activity.
- On Linux too, the other two modes of `wear-home-check.sh`, `notification-reply-check.sh`, `wear-check.sh`, `health-services-check.sh` and `push-check.py` pass. One Health Services test (`endInAnUpdate`) failed once with three checks running side by side, and passed by itself.
- Mac (M4, macOS 26.5, headless): all four modes of `wear-home-check.sh`, `notification-reply-check.sh` and `push-check.py` pass.
- `run-quick-checks.py` passes on Linux, except the network tap check and "Exit statuses of training". Both also failed on an earlier unmodified `main` in this container.
- By hand, on an earlier version: the ongoing activities check with the fixture built with R8.

**Not done**

- Not compared with a watch. The layout is plain and not a copy of any maker's, and makers differ in which ongoing activity is on the face.
- No notification pops up over the app or the face.
- There is no voice, handwriting or emoji entry for a reply.
- A screen is not drawn again under a finger. No check covers that.
- Animated icons of ongoing activities are not drawn.
- CI has no Wear app built with R8 that has an ongoing activity.
- Not run: arm64 Linux and the Docker image.
