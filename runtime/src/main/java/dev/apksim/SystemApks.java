package dev.apksim;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ApkAssets;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.view.LayoutInflater;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * APKs that are part of the system here and not the app's: the tile host ({@link WearTiles}) and those a plugin loads
 * ({@code PluginContext.loadApk}). Each has a loader that sees the platform and nothing of the app.
 */
final class SystemApks {
  /** By real path: files an app can read and never write on a device, whatever their mode is here ({@link DexLoading}). */
  private static final Set<Path> FILES = ConcurrentHashMap.newKeySet();

  /** Of the plugins' APKs: one each until the process ends, also for the next test's plugins, as a native library can be loaded once. */
  private static final Map<Path, ClassLoader> LOADERS = new HashMap<>();

  private SystemApks() {}

  static ClassLoader loader(Path apk) throws IOException {
    FILES.add(apk.toRealPath());
    return new dalvik.system.PathClassLoader(apk.toString(), apk + "!/lib/" + HostOs.apkAbi(), SystemLoader.get());
  }

  static AssetManager assets(Path apk) throws IOException {
    return new AssetManager.Builder().addApkAssets(ApkAssets.loadFromPath(apk.toString())).build();
  }

  static boolean has(Path file) {
    try {
      return !FILES.isEmpty() && FILES.contains(file.toRealPath());
    } catch (IOException e) {
      return false;  // not there
    }
  }

  static Context load(Context base, Path apk) throws IOException {
    if (!Files.isRegularFile(apk)) throw new java.io.FileNotFoundException(apk + ": no such file");
    Path real = apk.toRealPath();
    AssetManager assets = assets(real);  // first: it throws for a file that is no APK, for which a loader would have no classes
    synchronized (LOADERS) {
      ClassLoader loader = LOADERS.get(real);
      if (loader == null) LOADERS.put(real, loader = loader(real));
      return context(base, assets, loader);
    }
  }

  static Context context(Context base, AssetManager assets, ClassLoader loader) {
    Resources app = base.getResources();
    return new ApkContext(base, new Resources(assets, app.getDisplayMetrics(), app.getConfiguration()), loader);
  }

  private static final class ApkContext extends ContextWrapper {
    private final Resources resources;
    private final Resources.Theme theme;
    private final ClassLoader loader;
    private LayoutInflater inflater;

    ApkContext(Context base, Resources resources, ClassLoader loader) {
      super(base);
      this.resources = resources;
      this.loader = loader;
      theme = resources.newTheme();
      theme.applyStyle(android.R.style.Theme_DeviceDefault, true);
    }

    @Override
    public Resources getResources() {
      return resources;
    }

    @Override
    public AssetManager getAssets() {
      return resources.getAssets();
    }

    @Override
    public Resources.Theme getTheme() {
      return theme;
    }

    /** Layouts are inflated with this context's resources and classes: the base's inflater has the app's. */
    @Override
    public Object getSystemService(String name) {
      if (!LAYOUT_INFLATER_SERVICE.equals(name)) return super.getSystemService(name);
      if (inflater == null) inflater = LayoutInflater.from(getBaseContext()).cloneInContext(this);
      return inflater;
    }

    @Override
    public ClassLoader getClassLoader() {
      return loader;
    }
  }
}
