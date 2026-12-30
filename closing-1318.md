This is done with #1440, #1484, #1485, #1579 and #1642, so I'm closing it. Checked again on `main` at 24123400, on Linux:

- **Complications answer in each type.** Google's `Complications` sample, unmodified: its nine sources answer in every type they declare. A type that a source lacks is refused with the ones it has.
- **Update requests.** A tap in that sample asks for an update, and the new data is shown. `wear-complication-check.sh` also asks while nothing is shown.
- **A public watch face.** Google's `WatchFaceKotlin` sample, unmodified (its last version in wear-os-samples): it draws, its second hand moves, it goes ambient, and it shows two complications. It does nothing on a tap, so taps are checked on the test app's face only.
- **Watch Face Format.** apksim has no runtime for it. The app or a plugin can bring one, as `wear-watch-faces.md` says.
- **CI and cost.** `wear-complication-check.sh`, `wear-watch-face-check.sh` and `format-runtime-plugin-check.sh` run headless in CI. Nothing of this loads until a command or the app's own request needs it, and `startup-gate` is a required check on every PR. I made no separate measurement on a watch.

What is still missing is under "Not done" in `wear-complications.md` and `wear-watch-faces.md`. The main ones are the face editor, Watch Face Push and complications of other apps.
