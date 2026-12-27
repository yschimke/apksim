package dev.apksim.processes;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;

/**
 * Runs in :web, does what its intent says ("do") once it is in front and answers; without that it stays, and logs what
 * reaches it as "WEB ..." for scripts/app-processes-check.sh.
 */
public class WebActivity extends Activity {
  /** The state of the one that changed last. */
  static volatile String state = "none";
  private static int destroyed;

  private String todo;
  private boolean done;
  private int pauses;
  private final int number = ++count;
  private static int count;
  private final BroadcastReceiver go = new BroadcastReceiver() {
    @Override public void onReceive(Context c, Intent i) { answer(App.getProcessName()); }
  };

  private void log(String what) {
    Log.i("Processes", "WEB " + getClass().getSimpleName() + " " + what);
  }

  private void state(String s) {
    state = s;
    log(s);
  }

  @Override
  protected void onCreate(Bundle b) {
    super.onCreate(b);
    todo = getIntent().getStringExtra("do");
    if ("redirect".equals(todo)) {
      startActivity(new Intent(this, HereDialog.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP));
      finish();
      return;
    }
    FrameLayout all = new FrameLayout(this);
    all.setBackgroundColor(0xff3366cc);
    EditText text = new EditText(this);
    text.setSingleLine();
    text.setId(android.R.id.edit);  // so that what is typed is kept when the activity is made again
    text.addTextChangedListener(new TextWatcher() {
      @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
      @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
      @Override
      public void afterTextChanged(Editable s) {
        log("text " + s);
        if (s.toString().equals("solid")) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        if (s.toString().endsWith("beside")) getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        if (s.toString().equals("hidden")) getWindow().getDecorView().setVisibility(View.INVISIBLE);
        if (s.toString().equals("again")) startActivity(new Intent(getIntent()).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      }
    });
    all.addView(text, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 200, Gravity.BOTTOM));
    int fill = ViewGroup.LayoutParams.MATCH_PARENT;
    setContentView(all, this instanceof WebDialog ? new ViewGroup.LayoutParams(500, 600) : new ViewGroup.LayoutParams(fill, fill));
    text.requestFocus();
    if ("through".equals(todo)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
    state("created in " + App.getProcessName());
  }

  private void answer(String text) {
    setResult(RESULT_OK, new Intent().putExtra("text", text));
    finish();
  }

  @Override
  protected void onResume() {
    super.onResume();
    state("resumed");
    if (todo == null || todo.equals("slow") || todo.equals("through") || done) return;
    done = true;
    switch (todo) {
      case "answer": answer(App.getProcessName()); break;
      case "finish": finish(); break;
      case "ask here": startActivityForResult(new Intent(this, AnswerActivity.class), 9); break;
      case "ask there": startActivityForResult(new Intent(this, WebActivity.class).putExtra("do", "answer"), 9); break;
      case "single top":
        startActivity(new Intent(this, WebActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("text", "again to"));
        break;
      case "clear top":
        startActivity(new Intent(this, WebDialog.class).putExtra("do", "go back"));
        break;
      case "go back":
        startActivity(new Intent(this, WebActivity.class).putExtra("text", "back to")
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        break;
      case "wait":
        registerReceiver(go, new IntentFilter("dev.apksim.processes.GO"), Context.RECEIVER_NOT_EXPORTED);
        App.ask(this, "local", "shown");
        break;
      case "answer and end": answer(App.getProcessName()); Process.killProcess(Process.myPid()); break;
      case "kill": Process.killProcess(Process.myPid()); break;
      default: answer("cannot " + todo);
    }
  }

  @Override
  protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    String text = i.getStringExtra("text");
    log("new intent " + text);
    if ("back to".equals(text)) {
      // The one above it is destroyed on its own time.
      getWindow().getDecorView().postDelayed(() -> answer(text + " the same, above " + (destroyed == number + 1 ? "destroyed" : "not")), 1000);
    } else {
      answer(text + " the same");
    }
  }

  @Override
  protected void onActivityResult(int request, int code, Intent data) {
    answer(request + " " + code + " " + (data == null ? "nothing" : data.getStringExtra("text")) + " paused " + pauses);
  }

  @Override public void onWindowFocusChanged(boolean has) { log("focus " + has); }
  @Override protected void onUserLeaveHint() { log("leaves"); }

  @Override
  protected void onPause() {
    super.onPause();
    pauses++;
    if ("slow".equals(todo)) SystemClock.sleep(200);
    state("paused");
  }

  @Override
  protected void onStop() {
    super.onStop();
    if ("slow".equals(todo)) SystemClock.sleep(100);
    state("stopped");
    log("is behind, importance " + importance());
  }

  static int importance() {
    ActivityManager.RunningAppProcessInfo me = new ActivityManager.RunningAppProcessInfo();
    ActivityManager.getMyMemoryState(me);
    return me.importance;
  }

  @Override
  protected void onDestroy() {
    super.onDestroy();
    if ("wait".equals(todo)) unregisterReceiver(go);
    destroyed = number;
    state("destroyed");
    new Handler(Looper.getMainLooper()).postDelayed(() -> log("is gone, importance " + importance()), 500);
  }

  @Override
  public boolean dispatchTouchEvent(MotionEvent e) {
    int action = e.getActionMasked();
    if (action != MotionEvent.ACTION_MOVE || e.getPointerCount() > 1) {
      log("touch " + MotionEvent.actionToString(action) + " " + e.getPointerCount() + " at " + (int) e.getRawX() + "," + (int) e.getRawY());
    }
    super.dispatchTouchEvent(e);
    return true;
  }

  @Override
  public boolean dispatchGenericMotionEvent(MotionEvent e) {
    log("wheel " + e.getAxisValue(MotionEvent.AXIS_VSCROLL));
    return super.dispatchGenericMotionEvent(e);
  }
}
