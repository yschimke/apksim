package dev.apksim.wearplugin.shared;

import android.content.Context;

/** Stands for a manager of the Wear SDK's that apksim does not have. The app is compiled against it and does not bring it. */
public final class EchoManager {
  private final Context context;

  public EchoManager(Context context) {
    this.context = context;
  }

  public String say(String what) {
    return context.getPackageName() + " said " + what;
  }
}
