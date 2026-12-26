package check;

import android.app.Application;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.os.IBinder;
import android.view.View;
import android.widget.TextView;
import dev.apksim.plugin.ApksimPlugin;
import dev.apksim.plugin.PluginContext;
import dev.apksim.plugin.TileRenderer;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Stand-ins for the renderers a plugin can bring, for scripts/renderer-plugin-check.sh. ClockTile gets a view of the plugin's own and
 * BrokenTile one that fails. DeepTile is left to apksim. The other tiles and the widgets are drawn by the classes of an APK, the tile
 * host's, as it is at hand. A face in the Watch Face Format is drawn by the fixture's FormatFace, as another package than the app's.
 */
public final class Renderers implements ApksimPlugin {
  @Override public void onInstall(PluginContext context) throws Exception {
    context.addTileRenderer(request -> switch (request.service().getShortClassName()) {
      case ".ClockTile" -> new Own(request);
      case ".BrokenTile" -> throw new AssertionError("no such luck");
      default -> null;
    });
    String tiles = System.getProperty("check.tiles"), runtime = System.getProperty("check.runtime");
    if (tiles != null) {
      context.addTileRenderer(request -> request.service().getShortClassName().equals(".DeepTile") ? null
          : new FromApk(request, context.loadApk(Path.of(tiles))));
    }
    if (runtime != null) face(context, Path.of(runtime));
  }

  /** A view of the plugin's own. */
  private static final class Own implements TileRenderer.Tile {
    private final TextView view;
    private final StringBuilder calls = new StringBuilder();

    Own(TileRenderer.Request request) {
      view = new TextView(request.context());
      view.setText("Drawn by a plugin");
      view.setTextColor(Color.WHITE);
      view.setBackgroundColor(Color.rgb(0, 0, 0x80));
      view.setGravity(android.view.Gravity.CENTER);
      calls.append("id=").append(request.id()).append(" widget=").append(request.widget()).append(' ');
    }

    private void call(String name) {
      calls.append(name);
      System.err.println("renderer: " + calls);
    }

    @Override public View view() { return view; }
    @Override public void bind(boolean added) { call(added ? "a" : "b"); }
    @Override public void enter() { call("e"); }
    @Override public void leave() { call("l"); }
    @Override public void refresh() { call("r"); }
    @Override public void remove() { call("x"); }
    @Override public void close() { call("c"); }
    @Override public String status() { return "shown " + calls; }
  }

  /** What dev.apksim.WearTiles does with the tile host, from outside. */
  private static final class FromApk implements TileRenderer.Tile {
    private final View view;
    private boolean bound;

    FromApk(TileRenderer.Request r, Context apk) throws Exception {
      if (android.view.LayoutInflater.from(apk).getContext() != apk) throw new IllegalStateException("the inflater is the app's");
      ClassLoader loader = apk.getClassLoader();
      Consumer<String> failed = why -> System.err.println("renderer: " + why);
      view = (View) (r.widget()
          ? loader.loadClass("dev.apksim.tilehost.WidgetView")
              .getConstructor(Context.class, Context.class, ComponentName.class, int.class, Consumer.class, int.class)
              .newInstance(r.context(), apk, r.service(), r.id(), failed, r.container())
          : loader.loadClass("dev.apksim.tilehost.TileView")
              .getConstructor(Context.class, Context.class, ComponentName.class, int.class, Consumer.class)
              .newInstance(r.context(), apk, r.service(), r.id(), failed));
    }

    private Object call(String method) throws Exception {
      try {
        return view.getClass().getMethod(method).invoke(view);
      } catch (InvocationTargetException e) {
        throw e.getCause() instanceof Exception why ? why : e;
      }
    }

    @Override public View view() { return view; }
    @Override public int container() {
      try {
        return (Integer) call("container");
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }
    @Override public void bind(boolean added) throws Exception { bound = true; call(added ? "add" : "bind"); }
    @Override public void enter() throws Exception { call("enter"); }
    @Override public void leave() throws Exception { call("leave"); }
    @Override public void refresh() throws Exception { call("refresh"); }
    @Override public void update() throws Exception { call("update"); }
    @Override public void remove() throws Exception { call(bound ? "remove" : "removeUnseen"); }
    @Override public void close() throws Exception { call("close"); }
    @Override public IBinder widgetUpdates() throws Exception {
      return (IBinder) view.getClass().getClassLoader().loadClass("dev.apksim.tilehost.WidgetView").getMethod("updates").invoke(null);
    }
    @Override public String status() throws Exception { return "plugin " + call("status"); }
  }

  /** A runtime for the Watch Face Format as a watch has one: a package of its own, with a wallpaper service and androidx's control service. */
  private static void face(PluginContext context, Path file) throws Exception {
    Application app = context.application();
    PackageInfo info = app.getPackageManager().getPackageArchiveInfo(file.toString(), 0);
    info.applicationInfo.sourceDir = info.applicationInfo.publicSourceDir = file.toString();
    context.addPackage(info, List.of());
    Context apk = context.loadApk(file);
    add(context, apk, info, "dev.apksim.watchface.FormatFace",
        i -> i.hasCategory("com.google.android.wearable.watchface.category.RUNTIME_WATCH_FACE_SERVICE")
            && (i.getPackage() == null || i.getPackage().equals(info.packageName)));
    add(context, apk, info, "androidx.wear.watchface.control.WatchFaceControlService",
        i -> "com.google.android.wearable.action.WATCH_FACE_CONTROL".equals(i.getAction()) && info.packageName.equals(i.getPackage()));
  }

  private static void add(PluginContext context, Context apk, PackageInfo info, String type, java.util.function.Predicate<Intent> matcher) {
    ComponentName name = new ComponentName(info.packageName, type);
    Context own = new android.content.ContextWrapper(apk) {
      @Override public String getPackageName() { return info.packageName; }
      @Override public android.content.pm.ApplicationInfo getApplicationInfo() { return info.applicationInfo; }
    };
    Service[] made = new Service[1];
    context.addBoundService(name, i -> name.equals(i.getComponent()) || matcher.test(i), i -> {
      try {
        if (made[0] == null) {
          Service s = (Service) apk.getClassLoader().loadClass(type).getConstructor().newInstance();
          Class<?> thread = Class.forName("android.app.ActivityThread", false, Service.class.getClassLoader());
          Service.class.getMethod("attach", Context.class, thread, String.class, IBinder.class, Application.class, Object.class)
              .invoke(s, own, thread.getMethod("currentActivityThread").invoke(null), type, null, context.application(), null);
          s.onCreate();
          made[0] = s;
        }
        return made[0].onBind(i);
      } catch (ReflectiveOperationException e) {
        throw new IllegalStateException(e);
      }
    });
  }
}
