# Captures for the watch PRs

Emulator: emulator-5580 (Wear 37.0). Before each capture: `cmd battery unplug`, screen on. A capture is
`adb -s emulator-5580 exec-out screencap -p > emulator/NAME.png` once the screen is still. LOOK at each PNG and retake one that shows a
dialog, a charging screen, a half finished animation or the wrong thing. If a state can't be reached in three tries, skip it and say what the emulator showed.
`B="am broadcast -a com.google.android.wearable.app"`

## Transcript first (emulator/debug.txt): each command and its whole output, exactly, in this order
Install wearapp-debug.apk and watchface-debug.apk. T=dev.apksim.wearapp/dev.apksim.wearapp.CounterTile, W=dev.apksim.watchface
1. `$B.DEBUG_SURFACE --es operation version`
2. `... add-tile --ecn component $T`, the same again, then `DEBUG_SYSUI --es operation show-tile --ei index` with the index it gave (capture 1439-tile after the tile has drawn)
3. `DEBUG_SYSUI show-tile --ei index 99`, `show-tile` without an index
4. `add-tile` with `--ecn component dev.apksim.wearapp/.NoTile`, `add-tile` without a component
5. `remove-tile --ecn component $T`, the same again
6. `DEBUG_SURFACE --es operation frobnicate`, `DEBUG_SURFACE --es operation show-tile --ei index 0`
7. `set-watchface --ecn component $W/$W.PlainFace`, `DEBUG_SYSUI show-watchface` (capture 1484-face), `set-watchface --ecn component $W/.NoFace`
8. `set-complication --ecn component $W/$W.ClockComplication --ecn watchface $W/$W.PlainFace --ei slot 101 --ei type 4` (capture 1440-complication), then with slot 7, with type 7, with type 99
9. `unset-complication --ecn component $W/$W.ClockComplication`, the same again, `unset-watchface`, the same again

## Captures
- 1439-tile-tapped: CounterTile shown again (add-tile, show-tile), then a tap on its Add button: the count is 1.
- 1484-tapped: PlainFace as the face, tapped once in its upper part (227,60): it draws a bar.
- 1484-ambient: the same, ambient (`input keyevent KEYCODE_SLEEP`, or whatever puts this image into ambient with the face still drawn), then wake it.
- 1486-picker: a long press on the face (`input swipe 227 227 227 227 1500`), the face picker, with PlainFace in it if a swipe finds it. (With `pm grant dev.apksim.wearapp android.permission.POST_NOTIFICATIONS` first:)
- 1486-dot: `am start -n dev.apksim.wearapp/.NotifyActivity`, Home: PlainFace with whatever says that there are notifications.
- 1483-list: from there a swipe up: the notifications. 1483-open: the one from "Ana" opened. 1483-reply: its Reply screen, with the choices.
- 1434-replied: "On my way" chosen, and the notification from Ana again, which then says "chosen: On my way".
- Then `cmd notification` or a force-stop of dev.apksim.wearapp to clear them.
- 1483-ongoing-face: `am start -n dev.apksim.wearapp/.OngoingTestActivity`, Home: the face with the ongoing activity on it. 1483-ongoing-apps: the app list, where it is above the apps.
- 1485-format: a face in the Watch Face Format. Build it from shots/face: in a scratch copy of testapks/wearapp put shots/face/res/* over formatface/src/main/res and build `:formatface:assembleDebug`; install it, then
  `DEBUG_SURFACE --es operation set-watchface --es watchFaceId dev.apksim.formatface` (also into debug.txt) and show-watchface. 1485-format-ambient: the same, ambient.
- 1487-widget-NAME: the fixture's Wear widgets, from the branch wear-widgets-1052 (its testapks/wearapp, built in a second worktree and installed over the first): for each widget service in its manifest add-tile and show-tile.
