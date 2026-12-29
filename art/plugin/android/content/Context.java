package android.content;

import android.content.pm.PackageManager;
import android.os.Looper;
import java.util.concurrent.Executor;

public abstract class Context {
  public static final int BIND_AUTO_CREATE = 1;
  public abstract String getPackageName();
  public abstract PackageManager getPackageManager();
  public Context getApplicationContext() { return this; }
  public Looper getMainLooper() { return Looper.getMainLooper(); }
  public Executor getMainExecutor() { return new android.os.Handler(getMainLooper())::post; }
  public boolean bindService(Intent intent, ServiceConnection connection, int flags) {
    return bindService(intent, flags, getMainExecutor(), connection);
  }
  public abstract boolean bindService(Intent intent, int flags, Executor executor, ServiceConnection connection);
  public abstract void unbindService(ServiceConnection connection);
}
