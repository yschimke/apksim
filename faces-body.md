Part of #1051, for the watch faces of #1052. Builds on #1485, which is on #1484: please review only the last commit, 4dc843dc. I'll rebase it when they land.

**Problem**

A face in the Watch Face Format has no code, so it needs a runtime. `watchface show FACE.apk` looks for one only in the app that runs. A tool with its own player for the format can't show a face beside an app.

**Change**

- No new API. If the app has no runtime, `watchface show` takes one from another package, as a watch does. A plugin can already add a package and its services with `addPackage` and `addBoundService`.
- A fix in the plugin loader, found with real faces. A plugin got `android.support.*` from the app, but those classes belong to a library, and androidx.wear.watchface has some of them, so drawing failed. They now come from the plugin's own JAR, as do `android.arch` and `android.databinding`. In the other direction, `org.json`, `org.xmlpull`, `dalvik` and the EGL and GL interfaces are Android's, and a plugin couldn't load them. Now it can.
- Without `--plugin` the only change is that second lookup, when a face is shown and the app has no runtime.

**A real example**

android-simulator has its own player for the format. As a plugin it draws Google's sample faces (from [android/wear-os-samples](https://github.com/android/wear-os-samples/tree/main/WatchFaceFormat)) on this branch, with styles and complications set by `watchface style` and `watchface set`. No runtime from a watch image is involved.

![SimpleDigital, Flavors with a battery complication, and SimpleAnalog in two colours](https://raw.githubusercontent.com/yschimke/apksim/e622dbbbb464132d244e871ecd633ce0b9ac0c1b/faces.png)

The core of the plugin (Kotlin; `WffRuntimeService` is an androidx `WatchFaceRuntimeService`, and `addService` creates the service and passes it to `addBoundService`):

```kotlin
override fun onInstall(context: PluginContext) {
  context.addPackage(info, emptyList())  // a package of its own, as on a watch
  context.addService<WffRuntimeService>(own) {
    it.hasCategory(RUNTIME_WATCH_FACE_SERVICE) && (it.`package` ?: PACKAGE) == PACKAGE
  }
  context.addService<WatchFaceControlService>(own) {
    it.action == WATCH_FACE_CONTROL && it.`package` == PACKAGE
  }
}
```

android-simulator compiles a face before it is shown. Its compiler has a bug with analog hands, so I corrected the compiled files of Flavors and SimpleAnalog by hand for the picture. That is outside apksim. The plugin isn't published yet. `scripts/format-runtime-plugin/Runtime.java` here is a small one that is complete.

**Checked locally**

All on Linux x86-64:

- New `scripts/format-runtime-plugin-check.sh`, also in `ci-smoke.sh`: the fixture's `FormatFace`, brought by a plugin, draws a face beside an app that has no runtime, and the pixels are compared.
- It fails without the second lookup, without the `android.support` rule and without the `dalvik` one. `org.json` was found with the example above and no check covers it.
- `wear-watch-face-check.sh` and `service-plugin-check.sh` pass.

**Not done**

- Not run on a Mac, on arm64, or in the Docker image. Not tried with Google's runtime.
- A plugin doesn't see the Wear shared libraries that apksim stands in for, so a runtime that needs them has to be launched as the app.
