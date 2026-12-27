package dev.apksim.processes;

import android.app.Activity;
import android.content.Intent;
import android.util.Log;
import android.view.MotionEvent;

/** As a dialog, in the default process. */
public class HereDialog extends Activity {
  @Override
  protected void onResume() {
    super.onResume();
    Log.i("Processes", "WEB HereDialog resumed");
  }

  @Override
  public boolean dispatchGenericMotionEvent(MotionEvent e) {
    Log.i("Processes", "WEB HereDialog wheel " + e.getAxisValue(MotionEvent.AXIS_VSCROLL));
    return true;
  }

  @Override
  protected void onNewIntent(Intent i) {
    Log.i("Processes", "WEB HereDialog new intent");
  }

  @Override
  public boolean dispatchTouchEvent(MotionEvent e) {
    Log.i("Processes", "WEB HereDialog touch " + MotionEvent.actionToString(e.getActionMasked()));
    return true;
  }
}
