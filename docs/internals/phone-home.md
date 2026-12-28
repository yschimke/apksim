# A phone's home screen

Behind an app on a phone was a still picture ("Home screen", a tap brings the app back). With `--launcher` there is a real one,
as on a watch (wear-home.md): the app's icons, the list of its apps, its shortcuts and its widgets. Without the option nothing changes
and none of its classes is loaded.

## What it does
- `PhoneHome` (runtime) is the screen. What it has in common with `WearHome` is `SystemHome`: the apps, and the window.
- `home`, KEYCODE_HOME and Back on the root activity lead there. A swipe up, or a tap on "Apps", leads to the list. Back leads from the
  list to the home screen, and nowhere from there.
- A tap on an icon brings the app's task to the front as it is, by the rules of wear-home.md.
- The last activity finishing leaves the process running behind the home screen, where apksim ends without the option. So does
  `--no-activity`, which starts there.
- `launcher` answers `app`, `home` or `apps` (`lock` behind the lock screen); `launcher home|apps` goes there, and `launcher list` and
  `launcher open N|COMPONENT|LABEL` are as on a watch. `launcher info` is one line of JSON for programs: the screen, and each app and
  shortcut with its bounds in pixels where it is shown.
- It is on what has a phone's system bars: phones, foldables, tablets. `launcher` is an error on a TV, a desktop or a headset, and in a car.
- `device watch` and `device phone` change which of the two there is.

## Shortcuts (`Shortcuts`)
- **Manifest** shortcuts are read from the launcher activity's `android.app.shortcuts`, as Robolectric's `ShortcutManager` does not have
  them. **Dynamic** and **pinned** ones are the `ShortcutManager`'s. A long press on an icon shows them, and `launcher shortcut ID` starts one.
- One with several intents starts all of them (`startActivities`), so Back from it leads to the one before. For that the
  queue of starts had to be read from its oldest: `ApksimResults.first`, which `TaskStackBuilder` needs too.
- `requestPinShortcut` puts the shortcut beside the icons without a question to the user.
- Robolectric takes a dynamic shortcut out of the dynamic ones when it is pinned, so it is on the home screen and no longer in the long press.
- A disabled manifest shortcut is not shown and does not start. A disabled pinned one is there, faded.

## Widgets
`widget` places them on this screen, not on an activity of its own (app-widgets.md); the commands are the same, except that
`WidgetScreen.Home` is `PhoneHome` here.
- The app is stopped behind its widgets, as on a phone, and `getAppTasks` does not list the home screen.
- A long press on the wallpaper lists the app's widgets, and one on a widget offers its settings (where it is `reconfigurable`) and Remove.
- A widget's settings are started for a result with no activity to get it: `ActivityResults.forHome` has tokens for those, and
  `Host.finishActivities` shows the home screen when they finish, unless something else was opened over them.
- `requestPinAppWidget` shows the home screen with the question, and the answer brings the app to the front again, after the widget's
  settings if it has them. A question
  that has no answer yet is asked again whenever the home screen comes up; Home answers no.
- The last 124 dp are the icons', so the grid has fewer rows than without the option.

## Why a window
As on a watch (wear-home.md "Why a window and not an activity"): the app sees what `home` does without the option, and `dumpsys`,
ActivityLifecycleCallbacks and ProcessLifecycleOwner know of no other activity. The property is `apksim.home` for both.

## Checked
`scripts/phone-home-check.sh APK OUT [IMAGE]`, part `app` of `ci-smoke.sh`: each of the above but the last activity's end and
changes of `device`. Those were tried by hand; `wear-home-check.sh` has one, from a watch to a phone with an app open. Test app: `res/xml/shortcuts.xml`, `ShortcutsActivity`, and the widgets of app-widgets.md. No phone or emulator was compared. On a Mac the
same script passed too.

## Not done
- Recents: one stack holds every task.
- `unlock` after `lock` over the home screen leads to the app, not there.
- The order and place of icons, folders, more pages, the dock, a search field and the app's own wallpaper. Dragging and resizing a widget by hand.
- Widgets keep their cells when the screen turns, and one that no longer fits is cut off. Widgets are gone when the process ends.
- `process-death` with a widget's settings open drops the widget.
- Notifications: there is no shade over it.
- `serve`, `beam` and `mcp` do not take the option.
