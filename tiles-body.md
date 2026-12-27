Part of #1051, for the tiles and widgets of #1052. Builds on #1487: please review only the last commit, 0e327bc5. I'll rebase it when #1487 lands.

**Problem**

After #1527 I'd rather not ask apksim to know about other tile renderers. But a tool built on apksim may have its own, and today only the tile host can draw what `tile show` shows. A plugin can answer a service, but it can't take over the drawing.

**Change**

- A plugin can call `PluginContext.addTileRenderer(TileRenderer)`. For each tile or widget shown, apksim asks the plugins' renderers in order. The first that returns a `Tile` draws it. If none does, the tile host draws it as before.
- The renderer does the system UI's part: it binds the app's service, asks for the content, draws it and hands over a `View`. apksim keeps the `tile` command, which tile is shown, input, screenshots and update requests.
- The tile host now goes through the same interface, so there is one path.
- A renderer that throws doesn't end the app's run. The reason is on the screen and in the answer to `tile`.
- It works without the tile host's APK, which the releases don't have.
- Without `--plugin` nothing is loaded and the tile host draws as it did. The only addition is a look at an empty list when a tile is shown.

**A real example**

android-simulator has its own tile and widget renderers. Its [plugin](https://github.com/yschimke/android-simulator/tree/main/simulator/apksim-plugins/wear-renderers) puts them behind this hook, with its own AndroidX libraries in its JAR. The same app, first drawn by the tile host and then by the plugin:

![A tile, a large widget and a small widget, drawn by apksim and by the plugin](https://raw.githubusercontent.com/yschimke/apksim/e622dbbbb464132d244e871ecd633ce0b9ac0c1b/tiles.png)

They are close, as both use AndroidX. The tile's button shows which is which. (The linked plugin is for my fork's version of this hook; the pictures are from this branch, with two methods changed.)

The core of such a plugin:

```java
public void onInstall(PluginContext context) {
  context.addTileRenderer(request ->
      request.widget() ? new WidgetPage(request) : new TilePage(request));  // null leaves it to apksim
}
```

**Checked locally**

All on Linux x86-64:

- New `scripts/renderer-plugin-check.sh`, also in `ci-smoke.sh`: a small plugin draws a tile and a widget. It checks the order of the calls, that a tile is added only once, updates sent by the app, two renderers, one that throws at once and one that throws later, and no tile host, a broken one and a working one.
- It fails when a widget's updates don't go to the renderer, and when `leave` is not sent before `remove`.
- `wear-tile-check.sh`, `wear-home-check.sh` and `service-plugin-check.sh` pass.
- The plugin above passes its own 22 checks on this branch: tile and widget content, taps, updates and removal.

**Not done**

- Not run on a Mac, on arm64, or in the Docker image.
- An exception in a renderer's own callback, such as a service connection, still ends the app, as one in the app would.
- The API is still `api=1`: a plugin that uses the hook doesn't load on an older apksim.
