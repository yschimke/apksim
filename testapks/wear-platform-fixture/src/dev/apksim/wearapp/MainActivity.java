package dev.apksim.wearapp;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.os.OutcomeReceiver;
import android.provider.Settings;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.google.android.wearable.compat.WearableActivityController;
import com.google.wear.Sdk;
import com.google.wear.services.ambient.AmbientManager;
import com.google.wear.services.remoteinteractions.RemoteInteractionsManager;
import dev.apksim.wearplugin.shared.EchoManager;
import java.util.List;

public class MainActivity extends Activity {
  private static final String TAG = "WearApp";
  private TextView status;
  private ScrollView scroll;
  private WearableActivityController legacyAmbient;
  private boolean ambientActive;
  private boolean burnIn;
  private boolean lowBit;
  private int stemCount;
  private int rotaryCount;

  private final AmbientManager.AmbientCallback modernAmbientCb = new AmbientManager.AmbientCallback() {
    @Override
    public void onEnterAmbient(Bundle details) {
      ambientActive = true;
      burnIn = details.getBoolean(AmbientManager.EXTRA_BURN_IN_PROTECTION, false);
      lowBit = details.getBoolean(AmbientManager.EXTRA_LOWBIT_AMBIENT, false);
      updateStatus();
    }

    @Override
    public void onExitAmbient() {
      ambientActive = false;
      updateStatus();
    }
  };

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    scroll = new ScrollView(this);
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    status = new TextView(this);
    status.setPadding(24, 48, 24, 48);
    box.addView(status);
    for (int i = 0; i < 20; i++) {
      TextView item = new TextView(this);
      item.setText("Row " + i);
      item.setPadding(24, 18, 24, 18);
      box.addView(item);
    }
    scroll.addView(box);
    setContentView(scroll);

    legacyAmbient = new WearableActivityController(TAG, this, new WearableActivityController.AmbientCallback() {
      @Override public void onEnterAmbient(Bundle details) { updateStatus(); }
      @Override public void onExitAmbient() { updateStatus(); }
    });
    legacyAmbient.setAmbientEnabled();
    legacyAmbient.onCreate();

    AmbientManager am = Sdk.getWearManager(this, AmbientManager.class);
    if (am != null) am.registerAmbientCallback(getMainExecutor(), modernAmbientCb);

    Log.i(TAG, "MANAGER " + pluginManager());

    updateStatus();
  }

  /** What a manager says that only a plugin brings (plugin/): without the plugin the class is not there. */
  private String pluginManager() {
    try {
      EchoManager echo = Sdk.getWearManager(this, EchoManager.class);
      return echo == null ? "none" : echo.say("hello");
    } catch (NoClassDefFoundError e) {
      return "has no class";
    }
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (legacyAmbient != null) legacyAmbient.onResume();
  }

  @Override
  protected void onPause() {
    if (legacyAmbient != null) legacyAmbient.onPause();
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    if (legacyAmbient != null) legacyAmbient.onDestroy();
    super.onDestroy();
  }

  @Override
  public boolean onGenericMotionEvent(MotionEvent event) {
    if ((event.getSource() & InputDevice.SOURCE_ROTARY_ENCODER) != 0
        && event.getAction() == MotionEvent.ACTION_SCROLL) {
      rotaryCount++;
      float delta = -event.getAxisValue(MotionEvent.AXIS_SCROLL)
          * ViewConfiguration.get(this).getScaledVerticalScrollFactor();
      scroll.scrollBy(0, Math.round(delta));
      updateStatus();
      return true;
    }
    return super.onGenericMotionEvent(event);
  }

  @Override
  public boolean onKeyDown(int keyCode, KeyEvent event) {
    if (keyCode == KeyEvent.KEYCODE_STEM_1) {
      openOnPhone();
      return true;
    }
    if (keyCode == KeyEvent.KEYCODE_STEM_PRIMARY) {
      stemCount++;
      updateStatus();
      return true;
    }
    return super.onKeyDown(keyCode, event);
  }

  private void openOnPhone() {
    Sdk.getWearManager(this, RemoteInteractionsManager.class).startRemoteActivity(
        Uri.parse("https://example.com/from-watch"), List.of(), getMainExecutor(), new OutcomeReceiver<Void, Throwable>() {
          @Override public void onResult(Void result) { Log.i(TAG, "PHONE opened"); }
          @Override public void onError(Throwable error) { Log.i(TAG, "PHONE " + error.getMessage()); }
        });
  }

  private void updateStatus() {
    int sdk = Sdk.VERSION.WEAR_SDK_INT;
    String wearVer = Settings.Global.getString(getContentResolver(), "wear_os_version_string");
    float vScroll = ViewConfiguration.get(this).getScaledVerticalScrollFactor();
    boolean hasRotaryDev = false;
    for (int id : InputDevice.getDeviceIds()) {
      InputDevice d = InputDevice.getDevice(id);
      if (d != null && (d.getSources() & InputDevice.SOURCE_ROTARY_ENCODER) != 0) hasRotaryDev = true;
    }
    RemoteInteractionsManager rim = Sdk.getWearManager(this, RemoteInteractionsManager.class);
    int remoteStatus = rim != null ? rim.getStatus() : -1;
    String line = "sdk=" + sdk
        + " wearOs=" + wearVer
        + " vScroll=" + Math.round(vScroll)
        + " rotaryDev=" + hasRotaryDev
        + " rotary=" + rotaryCount
        + " scrollY=" + scroll.getScrollY()
        + " stem=" + stemCount
        + " ambient=" + ambientActive + "/" + burnIn + "/" + lowBit
        + " remote=" + remoteStatus;
    status.setText(line);
    Log.i(TAG, "STATUS " + line);
  }
}
