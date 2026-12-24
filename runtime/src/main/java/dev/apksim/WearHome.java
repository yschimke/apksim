package dev.apksim;

import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * What a watch shows when no app is in front ({@code --launcher}): a watch face with the time, the list of the app's
 * launcher activities, and its notifications ({@link WearNotifications}). Nothing here is loaded without the option, or before the app is left.
 *
 * <p>It is a window, not an activity: the app's activities are stopped below it, as they are for `home` without the option,
 * and the app's lifecycle callbacks see nothing of it. Host draws it and sends it input as it does any window, so `tap`,
 * `nodes`, `shot`, `settle` and `rotary` work on it. docs/internals/wear-home.md.
 */
final class WearHome {
  static final String FACE = "face";
  static final String APPS = "apps";
  static final String NOTIFICATIONS = "notifications";

  private final Application app;
  private final Consumer<Intent> start;
  private final Supplier<Notifications> notifications;
  final Context context;
  private View window;
  private String screen;
  /** The notifications' screen once it has been shown; it knows which of its own parts it is on. */
  private WearNotifications stream;
  /** What was posted when the screen was drawn ({@link #tick}). */
  private String posted = "";

  /** {@code start}: what a tap on an app in the list does with its launcher intent. */
  WearHome(Application app, Consumer<Intent> start, Supplier<Notifications> notifications) {
    this.app = app;
    this.start = start;
    this.notifications = notifications;
    // Not the app's theme. The package is what the home screen's window has without the option (ShadowSimUiAutomation).
    context = new ContextThemeWrapper(app, android.R.style.Theme_DeviceDefault) {
      @Override
      public String getPackageName() {
        return "com.android.launcher3";
      }

      @Override
      public String getOpPackageName() {
        return getPackageName();
      }
    };
  }

  /** The screen shown: {@link #FACE}, {@link #APPS} or {@link #NOTIFICATIONS}. */
  String screen() {
    return screen;
  }

  void show(String which) {
    if (!which.equals(NOTIFICATIONS)) stream = null;
    else if (stream == null) stream = new WearNotifications(this, notifications.get());
    posted = posted();
    View next = new Root(context, switch (which) {
      case APPS -> apps();
      case NOTIFICATIONS -> stream.view();
      default -> face();
    });
    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.OPAQUE);
    lp.setTitle(which.equals(APPS) ? "Apps" : which.equals(NOTIFICATIONS) ? "Notifications" : "Watch face");
    app.getSystemService(WindowManager.class).addView(next, lp);
    close();
    window = next;
    screen = which;
  }

  /** The app's notifications as last looked at, "" without any. Nothing of theirs is loaded for an app that posts none. */
  private String posted() {
    return LazySystemServices.isLoaded("notification") ? notifications.get().shownKeys() : "";
  }

  /** A few times a second: the face's dot and the notifications follow what the app posts and takes back, not under a finger. */
  void tick() {
    if (screen.equals(APPS) || ((Root) window).touched || posted().equals(posted) || stream != null && !stream.changed()) return;
    View before = ((Root) window).getChildAt(0);
    int down = before.getScrollY();
    show(screen);
    View now = ((Root) window).getChildAt(0);
    if (down > 0) now.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
      @Override
      public void onLayoutChange(View v, int l, int t, int r, int b, int l0, int t0, int r0, int b0) {
        v.removeOnLayoutChangeListener(this);
        v.scrollTo(0, down);
      }
    });
  }

  void close() {
    if (window != null) app.getSystemService(WindowManager.class).removeViewImmediate(window);
    window = null;
  }

  /** The crown's button, which on a Pixel Watch goes from the face to the apps and from anywhere else to the face. */
  void crown() {
    show(screen.equals(FACE) ? APPS : FACE);
  }

  private View face() {
    LinearLayout face = column();
    face.setGravity(Gravity.CENTER);
    face.setContentDescription("Watch face");
    TextClock time = new TextClock(context);
    time.setFormat12Hour("h:mm");  // as wide as the round screen lets it be: no AM or PM
    text(time, 56, Color.WHITE);
    face.addView(time);
    TextClock date = new TextClock(context);
    String day = android.text.format.DateFormat.getBestDateTimePattern(app.getResources().getConfiguration().getLocales().get(0), "EEEdMMM");
    date.setFormat12Hour(day);
    date.setFormat24Hour(day);
    text(date, 14, Color.LTGRAY);
    face.addView(date);
    int waiting = posted().isEmpty() ? 0 : notifications.get().shown().size();
    if (waiting > 0) {
      TextView dot = new TextView(context);
      dot.setText("\u25CF");
      dot.setContentDescription(waiting == 1 ? "1 notification" : waiting + " notifications");
      text(dot, 10, 0xFFFF9E80);
      dot.setPadding(0, dp(12), 0, 0);
      face.addView(dot);
    }
    // As on a Pixel Watch: the notifications are below the face.
    float[] down = new float[2];
    face.setOnTouchListener((v, e) -> {
      if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
        down[0] = e.getX();
        down[1] = e.getY();
      } else if (e.getActionMasked() == MotionEvent.ACTION_UP) {
        float up = down[1] - e.getY();
        if (up >= dp(40) && up > Math.abs(e.getX() - down[0])) face.post(() -> {
          if (FACE.equals(screen) && window != null) show(NOTIFICATIONS);
        });
      }
      return true;
    });
    return face;
  }

  private View apps() {
    LinearLayout list = list("Apps");
    PackageManager pm = app.getPackageManager();
    List<ResolveInfo> found = pm.queryIntentActivities(
        new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.getPackageName()), 0);
    for (ResolveInfo r : found) list.addView(row(pm, r));
    return scroll(list);
  }

  /** A column under a title, whose first and last row can be scrolled to the middle, where a round screen is widest. */
  LinearLayout list(String name) {
    LinearLayout list = column();
    int height = app.getResources().getDisplayMetrics().heightPixels;
    list.setPadding(dp(20), height / 6, dp(20), height / 3);
    TextView title = new TextView(context);
    title.setText(name);
    text(title, 14, Color.LTGRAY);
    list.addView(title);
    return list;
  }

  ScrollView scroll(LinearLayout list) {
    ScrollView scroll = new ScrollView(context);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.addView(list);
    // The crown's turns go to the focused view.
    scroll.setFocusableInTouchMode(true);
    scroll.setDefaultFocusHighlightEnabled(false);
    return scroll;
  }

  private View row(PackageManager pm, ResolveInfo r) {
    LinearLayout row = new LinearLayout(context);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setMinimumHeight(dp(52));
    row.setPadding(dp(8), 0, dp(8), 0);
    ImageView icon = new ImageView(context);
    try {
      icon.setImageDrawable(r.loadIcon(pm));
    } catch (RuntimeException e) {
      // An icon the framework cannot load here: the name is enough.
    }
    row.addView(icon, new LinearLayout.LayoutParams(dp(32), dp(32)));
    TextView label = new TextView(context);
    label.setText(r.loadLabel(pm));
    text(label, 15, Color.WHITE);
    label.setGravity(Gravity.START);
    label.setPadding(dp(10), 0, 0, 0);
    row.addView(label);
    ComponentName name = new ComponentName(r.activityInfo.packageName, r.activityInfo.name);
    row.setOnClickListener(v -> start.accept(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .setComponent(name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)));
    return row;
  }

  LinearLayout column() {
    LinearLayout c = new LinearLayout(context);
    c.setOrientation(LinearLayout.VERTICAL);
    return c;
  }

  static void text(TextView v, int sp, int color) {
    v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
    v.setTextColor(color);
    v.setGravity(Gravity.CENTER);
  }

  int dp(int n) {
    return Math.round(n * app.getResources().getDisplayMetrics().density);
  }

  /** The window's view: Back goes from the others to the face, by way of the list from one notification, and nowhere from the face. */
  private final class Root extends FrameLayout {
    /** A finger is down on it. */
    boolean touched;

    Root(Context c, View content) {
      super(c);
      setBackgroundColor(Color.BLACK);
      addView(content);
      content.requestFocus();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
      int what = e.getActionMasked();
      touched = what != MotionEvent.ACTION_UP && what != MotionEvent.ACTION_CANCEL;
      return super.dispatchTouchEvent(e);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
      if (super.dispatchKeyEvent(e)) return true;
      if (e.getKeyCode() != KeyEvent.KEYCODE_BACK) return false;
      if (e.getAction() == KeyEvent.ACTION_UP && !screen.equals(FACE)) post(() -> {
        if (window == this) show(stream != null && stream.back() ? NOTIFICATIONS : FACE);
      });
      return true;
    }
  }
}
