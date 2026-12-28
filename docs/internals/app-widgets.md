# App widgets

An app's home screen widgets are drawn by the launcher from `RemoteViews` the app sends to a system service. apksim has
neither, so `AppWidgetManager` was Robolectric's: no provider was installed, an update went nowhere, and nobody could see
a widget. Two parts, and nothing of either is made before an app asks for `AppWidgetManager` or the command is used.

## The service (`AppWidgets`)
The framework's own `AppWidgetManager`, `AppWidgetHost` and `AppWidgetHostView` run, over an `IAppWidgetService` in this
process. `getService("appwidget")` is Robolectric's proxy, which answers nothing, so two constructor shadows hand the
service in; the third class gets the plain ViewGroup shadow in place of Robolectric's stand-in for it.
- **Providers** are read from the manifest as `AppWidgetServiceImpl` reads them: each enabled receiver of
  `APPWIDGET_UPDATE` with the `android.appwidget.provider` meta-data. Read again at every question, so a component the
  app enables shows up. Only the app's own: no other app is installed.
- **Broadcasts**: ENABLED with a provider's first widget, UPDATE when one is bound (also for one with a configure
  activity) and every `updatePeriodMillis` (30 minutes at least, of uptime, which `clock` does not move), OPTIONS_CHANGED,
  DELETED, DISABLED with the last.
- **Updates** are copied, as a parcel would, merged when partial, and refused over the bitmap limit of six bytes a pixel
  of screen. A host that is not listening is told of what it missed when it starts.
- **Lists** need nothing here: Android 17's `AppWidgetManager` binds the app's `RemoteViewsService` itself and sends the
  rows along with the views.
- **Settings**: a widget with a configure activity waits for it, and the framework sends no rows until then. It is over when
  the activity finishes with RESULT_OK (`TestActivities.finish`), and the widget gets a second UPDATE.
- Binding needs no permission: the user's "always allow" is taken as given.
- Test runs have the service too, and it is empty again before each test (`reset`, `LeftWidgetTest`).

## The home screen (`WidgetScreen`)
`widget add` binds a widget and shows it on `WidgetScreen.HomeActivity`, an activity on the app's own stack, as a tile's
is (wear-tiles.md): taps, screenshots, `nodes` and `settle` treat it as any screen, what a widget opens goes above it, and
Back returns to the app. With `--launcher` a phone has its real home screen for them instead (phone-home.md). A tap that opens the app the launcher's way brings the app's task to the front, and the home
screen goes.
- Cells are 72 dp, 8 dp apart, as many as fit between the bars. A widget gets its `targetCellWidth/Height`, or the cells
  its minimum needs, and is told that size (`OPTION_APPWIDGET_SIZES` and the four bounds). A size outside its resize
  limits, or a place that is taken, is an error that says what would do.
- Corners are rounded by 16 dp, as Android 12's launcher does: those of the view with the id `@android:id/background`, or
  without one of what the widget draws. A background that clips to its outline keeps its own.
- One with a `configure` activity (unless `configuration_optional`) opens that first. Left with Back, the widget is
  deleted, as launchers do.
- `requestPinAppWidget` shows a dialog there, which `widget pin accept|reject` answers too; the app's `successCallback`
  gets the new id. In a test run `isRequestPinAppWidgetSupported` is false: nobody is there to ask.

`widget info` is one line of JSON for programs: each provider (sizes in dp and cells, resize mode, layouts, configure
activity, features) and each widget placed (id, cells, size, updates, layout, bounds on the screen).

## What was checked
`AppWidgetTest`: a host of the test's own, the manifest's providers, update, click, options, delete, news missed while the
host does not listen, the settings, a list from a `RemoteViewsService` and its change, the bitmap limit, a provider disabled and
enabled, `updateAppWidgetProviderInfo`, previews. `LeftWidgetTest`: a widget one test leaves is gone in the next.
`scripts/widget-check.sh APK OUT [IMAGE]`, part `app` of `ci-smoke.sh`: the command, and `widget-pixels.py` for the round corners. Test app: `CounterWidget` and `ListWidget`
(`Widgets.kt`). By hand in a live launch, with an activity that hosts both: they are drawn, the settings open from the host and
answer it, the button counts.

## Not done
Widgets are gone when the process ends. No picker, no previews on screen (an app's `setWidgetPreview` is kept and given
back). No bind dialog (`ACTION_APPWIDGET_BIND`). The home screen is in the app's task, so `getAppTasks` lists it. A
widget's views see the home screen's configuration, which is the app's. A provider the app disables keeps the widgets bound
to it. No test waits for a periodic update. Nothing was compared with an emulator.
