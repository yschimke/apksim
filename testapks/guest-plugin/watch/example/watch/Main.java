package example.watch;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import example.vendor.wear.PushManager;

/** Says what the manager answers, or that there is none. */
public final class Main extends Activity {
  @Override protected void onResume() {
    super.onResume();
    setContentView(new View(this));
    new Handler(Looper.getMainLooper()).postDelayed(this::ask, 500);
  }

  private void ask() {
    try {
      PushManager manager = (PushManager) Class.forName("com.google.wear.Sdk")
          .getMethod("getWearManager", Context.class, Class.class).invoke(null, this, PushManager.class);
      String said = manager == null ? "no manager" : manager.push("a face");
      try {
        if (manager != null) manager.push("");
      } catch (PushManager.Refused e) {
        said += ", then " + e.getMessage();
      }
      System.err.println("watch: " + said);
    } catch (ReflectiveOperationException | LinkageError e) {
      System.err.println("watch: no class, " + e);
    }
  }
}
