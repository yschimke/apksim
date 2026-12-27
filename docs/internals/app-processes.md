# An app's other processes (`dev.apksim.AppProcesses`, issue 877)

With `--processes declared`, each process an app's manifest names with `android:process` is an apksim instance of its own:
headless, started the first time something calls into it. Off by default: then each hook is one check
of a flag of `AppProcesses`, and it starts no thread, process or connection. The class and the `PendingIntent` shadow are still loaded.

**How a process starts.** The launch's instance is the app's default process. `AppProcesses.start` runs the launcher again
with `--process FILE`, the options that say what the device is (`SHARED`; a new option of that kind goes there) and the
APK it runs itself. Saved options and the default device profile are left out (`--no-defaults`): a saved `--fresh` would
empty the data under the running app, and what they say of the device is in `SHARED` already. FILE, in its scratch
folder and deleted once read, holds the process's name, the data slot, the clock's offset, the app's uid, its splits, the permissions it holds and the
default process's binder endpoint, whose key must not be on a command line. On a Mac the launch is taken by a standby when
there is one. Its output is printed with the process's name in front (`[:remote] ...`).

**What differs in it.** `Storage.dataDir` answers the default process's slot without taking its lock, and `SlotDevice` reads
the slot's settings but never writes them, the cookies or Health Connect's records. `SimKeyStore` reads the keys again
when another process has saved some, and changes them under a file lock. The uid and the process name are set in `ShadowSimProcess.starting`, before any
code of the app's, and `ShadowSimActivityThread` supplies that name before `mBoundApplication` exists and corrects
`mBoundApplication.processName` before `AppComponentFactory` and `Application`'s constructor run (`ShadowSimActivityManager`
does the same for the initial `getRunningAppProcesses` entry), so `Application.getProcessName()`,
`ActivityThread.currentProcessName()`, `ActivityThread.getProcessName()`, `Process.myProcessName()` and
`getRunningAppProcesses()` all report the process's name before `attachBaseContext`. `AppInfo` lists only the manifest receivers of this process, and `InstallState.installProviders` makes only
its providers, after the others' are registered as remote: one's onCreate may ask for another process's. Once they are up, before `Application.onCreate`, it calls the default process (`ready`), as a device
publishes providers then: a service asked for waits for the main thread, and so for onCreate. When the default process ends,
so does it.

**Calls.** Each process hands out one binder (`Node`, over `RemoteBinders`): bind, start and stop a service, a provider's
binder, a broadcast. Each refuses a caller whose uid is not the app's: another app (`--peer`) shares the connection. The default process also keeps the list of processes, routes broadcasts and starts activities.
Processes then call each other directly.

- Services: `away` finds the ones another process runs, in `ShadowSimContextImpl`'s start, stop, bind and unbind. The
  service's process binds it as any service (`BoundServices`) and calls the client's `Bound` back. A process that ends
  gives onServiceDisconnected, and a binding with BIND_AUTO_CREATE starts it again after a second, as ActiveServices does,
  unless it ended four times within a minute. One without the flag starts nothing: it is made when the process comes up
  (`bindIfWaiting`), and ended with onBindingDied when the service is destroyed under it. The bindings of one connection
  share what it was last given (`Bound.active`), so a second one calls nothing back. stopService goes the way of the starts before it, and waits for its answer.
- Providers: `RemoteProviders.Remote`, as for another app's, without the checks between apps. A provider with
  `android:multiprocess="true"` is made in each process that asks for it.
- Broadcasts: to every running process, and to a manifest receiver's, which is started for an explicit broadcast (for any,
  below target 26; for any of `am broadcast`'s and `--broadcast`'s, which stand for the system). An implicit one with an
  action under `android.` stays in the process that sends it, as each instance sends its own. `ShadowSimPendingIntent`
  routes a broadcast PendingIntent (alarms, a notification's buttons), which Robolectric gives to this process alone.
  Another app's (`system broadcast`) comes to the default process, which hands it to the others' exported manifest receivers (`fromPeer`).
- Notifications and channels are the app's, whichever process makes them (`ProcessNotifications`): a change goes to the default
  process, which shows them, and from there to the others; a process that starts is given those there are before `Application.onCreate`.
  When two change the same one at once, the default process's order counts: a process keeps its own change until that is acknowledged: as it attaches, for one the default process had by then. The foreground
  services' notifications of a process that ends go with it.
- The device (`ProcessDevice`): a control command or `settings put` that changes it in the default process is given to each other
  one, with a `toggle` resolved, and done there as a control command. A process that starts later gets the last of each kind: in
  the file it starts from for settings and where a launch option says the same (they win over the launch's own), else as commands once it is
  attached. A new command that changes the device goes in `forOthers`.
- `ContentResolver.notifyChange` reaches the observers in every process (`ShadowSimContentResolver`), through the default one.
  Not for `content://settings`: each process keeps settings of its own and tells its observers itself.
- Jobs: the process that schedules one keeps it, and when it is due it runs in the process its service declares, started for it
  (`BackgroundWork.run`, `AppProcesses.runJob`), which is told the job's namespace too, as a JobInfo does not carry it. One whose process ends first, or that throws as it starts there, runs again after its backoff. `jobs`, `services` and
  `alarms` answer for every running process, each other one's after its name (`[:remote] 77: ...`), and `jobs run ID` finds the job.
- A PendingIntent in a Parcel takes its intents, kind, code and flags along, and the process that reads it makes it again
  (`ShadowSimPendingIntent`). Robolectric writes only its number in a list of the writing process's. A mark comes first, so
  that an app without the option (`--peer`) skips what it does not use and gets null, and one with it knows a PendingIntent that has none, which is null to it: its number is of another process's list.
- Activities: the default process has the one stack, as the system has on a device. For an activity another process declares,
  `Host.start` puts a stand-in there (`AwayActivity`), and that process makes the activity itself (`AwayActivities`). Starts,
  launch modes, results and Back to the home screen are then decided as for any activity. The stand-in passes on what it goes
  through: its state (resumed, paused, stopped), new intents, results, its finish. A pause or stop is told at once, as it comes before the next start, and a pause is waited for (`AwayActivity.onPause`, 500 ms at most, as AOSP does; its answer has the pause's number, so a late one to an earlier pause or stop does not count); what is
  resumed, and the order, once the stack is arranged (`arranged`). In the other process `Host.arrange` gives each activity its stand-in's state instead of working one out, and with none of them in view the process is in the background (`Host.processState`), as the default one is with only stand-ins in view (`AwayActivity.alone`). One that is not resumed there has no window focus (`AwayActivities.behind`), as another process's window may have it. An activity that finishes there is paused, sends its result, and the stand-in finishes with it.
  One that starts another there asks the default process, with a number for its request, and the answer comes back under that number.
  The app's `ActivityLifecycleCallbacks` in the default process hear nothing of a stand-in (`unseen`).
- Their picture: that process renders its windows as it always does, with nothing where none is, and the raster thread copies each frame into
  a file both have mapped (two pictures: the one being read and the newest). The default process copies it into a bitmap that the stand-in
  draws, never one that a frame may still be rasterized from (`AwayActivity.Picture.show`), and unmaps the file as the stand-in is destroyed. The other process lets go of it with its last activity (`AwayActivities.ended`). A frame is for the activity in front as it is recorded (`AwayActivities.drawn`), not as it is ready, and says whether what is below shows, by the theme the activity has then. So a no-history activity that starts one there finishes with its first picture, if that covers it (`AwayActivity.covers`). It also says which others of the process are in it and whether they cover what is below, as one of them may never have a frame of its own (`AwayActivity.ready`). There is one dim layer, as in one process: a picture has its process's in it, so that one hears when a window above dims (`AwayActivity.dimmer`). One that a newer one overtakes is dropped, never the last. Until the first one the activity below stays in view, paused, and a launch has had no first frame yet (`Host.awaitsPicture`: `--shot`, `--exit-after-first-frame`), and it shows
  around a dialog.
- Their input: Back, keys, text and the wheel go to the process as the window's own events (`Host.goesAway`), touches as the stand-in's view gets them. A frame also says where the activity's windows take touches (`Host.awayTakes`: nowhere with `FLAG_NOT_TOUCHABLE` or before its first picture, only inside with `FLAG_NOT_TOUCH_MODAL`): others go to what is below the stand-in, and windows with `FLAG_WATCH_OUTSIDE_TOUCH` hear of them (`Host.OUTSIDE`; those of the process that gets the touch from that process itself). In the process, what is asked after input waits until that input is done (`Host.awayActivities`), so an activity has all that was typed as it pauses. Keys do not: a device gives no window below the focused activity the focus either (`DisplayContent.mFindFocusedWindow`).
- The commands that read or act on what is shown (`AwayCommands.theirs`: `nodes`, `tap-text`, `ui`, `ui-tree`, `viewtree`, `windows`, `insets`, `a11y`,
  `recreate`) go to the process whose activity is in front (`Host.awayTop`), behind the input sent to it, and its loop answers as it answers a
  client. `wait until` and `wait-tree` go there with the time that is left, and end here when that process has not answered `Host.AWAY_LATE_NANOS` after it (`settle` too). When the screen passes to another process before the answer, the
  command is asked again of that one, or here (`AwayCommands.inFront`). `settle` waits here for the first picture, asks the other process, whose last
  picture must have gone out too, and then waits for that to be drawn here. `ui tree`'s revisions are far apart from process to process
  (`Inspect.ownRevisions`), so that a client which follows the screen never takes one for the other's. A new command that looks at views goes in `AwayCommands.READS`.
- The display (`DeviceControls.tellDisplay`): after `rotate`, `size`, `device`, `fold`, `skin` or a drag of the window's edge each process is told what it is now
  (`display-as`, one command for all of it), and one that starts later has it before its first activity.
- The system bars: each turn the other process compares what its front window asks for (hidden bars, dark icons, behaviour) with what it last told, and
  the stand-in's window asks for the same (`SystemBars.ask`), so the default process draws and swipes them as for any activity. A swipe that brings them back is a touch, which both get.
- A permission request goes to the default process as the stand-in's own (`Permissions.askThere`): the prompt, the `permission` command and the launch's
  policy answer it, and all processes have what it grants.
- What a process asked of the others before it ends itself goes out first (`sendPending`).
- `Process.killProcess` of another of the app's processes, `getRunningAppProcesses` (preserving each peer's reported
  importance and process state: the default process's current `Host.processState()` — republished when the default
  process hides, locks, resumes or empties/populates its activity stack — and for declared child processes
  what their stand-ins say (`AwayActivity.states`): `PROCESS_STATE_TOP` with an activity in view, `PROCESS_STATE_CACHED_ACTIVITY`
  with only stopped ones, `PROCESS_STATE_SERVICE` without any, matching `getMyMemoryState` in each), and permissions granted or
  revoked while it runs (`Permissions`).

**Checked.** `scripts/app-processes-check.sh` (ci-smoke's device leg) with `testapks/process-fixture`: what a device
guarantees across processes, with a third process of a full name, early process-name checks in `Application`'s static
initializer, constructor and `attachBaseContext`, sibling importances in `getRunningAppProcesses` / `getMyMemoryState`
(including `home`, child reattach while behind home, `resume`, `lock` and `unlock` transitions, and an activity of a child in front),
a kill, the device changed while they run and before one starts, and no process left behind. Activities there: results both ways, launch modes, a dialog, a kill, the colours on the
screen, touches with one and two fingers, the wheel, text, keys, Home, another theme and Back, the commands that read the screen, the display, the bars and a permission.
The fixture requests `ACCESS_NETWORK_STATE` for the call to `getActiveNetworkInfo()` in
`App.device` at startup. `scripts/art-check.py` also checks its first frame offline in the
single-process interpreter, where an undeclared permission fails at that call.
Not covered there: the limit of four ends within
a minute, cookies, Health Connect and `--network replay`. In the same leg, `scripts/vpn-live-check.sh` checks
that `SHARED` carries `apksim.vpn=false` to the `vpn-fixture` app's `:vpn` service. Without it the child starts a real
tunnel even when the launch disabled VPN support.

**Cost.** With the option off, 12 interleaved cold launches of the test app on Linux took as long as main's in the same
259 MB, and on a Mac mini M4 warm launches took 256 ms as main's did. Its cold launches took about 5 ms more of 675 (48
interleaved rounds, 95% interval 1 to 10 ms). Another process is a JVM: 400 to 490 ms to start on that Mac, about 70 ms
from a standby; 1 s and 190 MB resident in a 4-core x86-64 Linux container without a startup cache. The pages it shares
with the first are counted in both.

**Not done.**
- The picture of a process has all its visible activities, so a stand-in below another of its process draws nothing (`AwayActivity.inAnother`). With a see-through activity of another process between two of them, the upper one's picture has the lower one in it, and hides the one between.
- The commands that read the screen ask one process, the one whose activity is in front. Where that leaves touches to an activity of another process beside it (`FLAG_NOT_TOUCH_MODAL`), a device's accessibility reports both; here `nodes`, `tap-text`, `ui` and `wait` do not see the one beside it. `tap` reaches it.
- Of an activity in another process: `screenreader`, `debug layout`, the saved sign-in and the events of `events` see the default process's windows alone. The keyboard that apksim
  draws (`keyboard soft on`) does not come up for its text fields; typing works.
  `getTaskId`, `isTaskRoot` and `getAppTasks` there see that process's activities alone. The history of a touch (`getHistorySize`) is not passed on.
- `process-death` makes an activity of another process anew without its saved state.
- ProcessPhoenix's activity runs in the default process, whose end it brings about (`Restarts`).
- When its process ends, an activity finishes with RESULT_CANCELED. A device makes one that had stopped again when the user returns to it.
- Alarms and jobs belong to the process that makes them: they end with it, another process's JobScheduler does not list or
  cancel them, and two processes that schedule the same id have a job each. Cancelling a PendingIntent, or
  changing its extras, does not reach the copies other processes were given, and an old copy sent back brings the old extras.
- A notification detached from its foreground service (`STOP_FOREGROUND_DETACH`) still goes when the service's process ends. One
  over 8 MB as a Parcel stays in its process, with a line in the log.
- Changes to the device that do not go through the default process's commands: `mic`, `watch`, `ble`, `health`, network rules, `screenreader`, `memory`, a setting or radio the app itself
  changes (`Settings.System.putInt`, `BluetoothAdapter.disable()`).
- `Application.onConfigurationChanged` and a service's: apksim calls neither in any process, only the activities'. The
  resources have the new configuration. The launch's theme, locale and font scale come after `Application.onCreate`, also in
  the default process.
- Ordered broadcasts (they arrive as plain ones).
- A provider of another process that is asked for in `attachBaseContext`, before any is registered, is made in the asking one.
- Cookies and Health Connect records a process other than the default one writes are lost when it ends.
- `--network replay` works in each, but answers repeated requests in order per process. `--network record` and
  `--network-unmatched fetch:` are refused, as each would write the file.
- The data folder's path differs between the processes (each has a link to the slot in its own scratch folder). Either
  path opens the same files.
- `isolatedProcess` runs in the declared process, not isolated. Control commands and `logcat` over adb are the default
  process's.
- A `--plugin`'s service is found from the default process only.
- Another app's broadcast to a receiver that another process registered while it runs, and the URI grants of one: they stay in the
  default process. The others know no other app, so such a receiver cannot answer it.
- Test runs (`--instrument`), beamed instances, `apksim os` (it starts its apps with `--processes one`) and `--record*` options.
