package dev.apksim;

import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

  private static final int CHIP = 0xFF2A2B2E;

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
  /** The statuses of ongoing activities on the screen, with what each is of. */
  private final Map<TextView, WearOngoing> counting = new HashMap<>();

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
    screen = which;
    posted = posted();
    counting.clear();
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
  }

  /** The app's notifications as last looked at, of which the list of apps has only the ongoing activities; "" without any. Nothing of theirs is loaded for an app that posts none. */
  private String posted() {
    return LazySystemServices.isLoaded("notification") ? notifications.get().shownKeys(APPS.equals(screen)) : "";
  }

  /** A few times a second: the face, the list's ongoing activities and the notifications follow what the app posts and takes back, not under a finger. */
  void tick() {
    count();
    if (((Root) window).touched || posted().equals(posted) || stream != null && !stream.changed()) return;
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
    // As on a watch: what goes on is at the bottom of the face, with its icon. The newest, when there are several.
    List<WearOngoing> ongoing = ongoing();
    if (!ongoing.isEmpty()) {
      WearOngoing first = ongoing.get(0);
      LinearLayout chip = new LinearLayout(context);
      chip.setGravity(Gravity.CENTER);
      chip.setMinimumHeight(dp(32));
      chip.setPadding(dp(12), 0, dp(12), 0);
      chip.setBackground(round(CHIP, dp(16)));
      chip.setContentDescription(first.title);
      chip.addView(icon(first), new LinearLayout.LayoutParams(dp(18), dp(18)));
      TextView status = status(first, 13);
      status.setMaxWidth(dp(96));
      status.setPadding(dp(6), 0, 0, 0);
      chip.addView(status);
      chip.setOnClickListener(v -> Notifications.touch(first));
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
      lp.topMargin = dp(8);
      lp.gravity = Gravity.CENTER_HORIZONTAL;
      face.addView(chip, lp);
    }
    return face;
  }

  private View apps() {
    LinearLayout list = list("Apps");
    PackageManager pm = app.getPackageManager();
    List<ResolveInfo> found = pm.queryIntentActivities(
        new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.getPackageName()), 0);
    for (WearOngoing o : ongoing()) {
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
      lp.topMargin = dp(4);
      list.addView(row(o), lp);
    }
    for (ResolveInfo r : found) list.addView(row(pm, r));
    return scroll(list);
  }

  private List<WearOngoing> ongoing() {
    return posted().isEmpty() ? List.of() : notifications.get().ongoing();
  }

  /** Something that goes on, above the apps: its icon, its title and its status. */
  private View row(WearOngoing o) {
    LinearLayout row = new LinearLayout(context);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setMinimumHeight(dp(52));
    row.setPadding(dp(12), dp(6), dp(12), dp(6));
    row.setBackground(round(CHIP, dp(26)));
    row.addView(icon(o), new LinearLayout.LayoutParams(dp(24), dp(24)));
    LinearLayout words = column();
    words.setPadding(dp(10), 0, 0, 0);
    TextView title = new TextView(context);
    title.setText(o.title);
    text(title, 15, Color.WHITE);
    title.setGravity(Gravity.START);
    title.setSingleLine(true);
    title.setEllipsize(TextUtils.TruncateAt.END);
    words.addView(title);
    TextView status = status(o, 13);
    status.setGravity(Gravity.START);
    words.addView(status);
    row.addView(words);
    row.setOnClickListener(v -> Notifications.touch(o));
    return row;
  }

  private ImageView icon(WearOngoing o) {
    ImageView icon = new ImageView(context);
    try {
      Drawable d = o.icon == null ? null : notifications.get().load(o.icon);
      if (d != null) d.mutate().setTint(Color.WHITE);
      icon.setImageDrawable(d);
    } catch (RuntimeException e) {
      // An icon the framework cannot load here: the words are enough.
    }
    return icon;
  }

  /** Its status, which counts while it is on the screen ({@link #count}). */
  private TextView status(WearOngoing o, int sp) {
    TextView v = new TextView(context);
    v.setText(o.status(SystemClock.elapsedRealtime()));
    text(v, sp, Color.LTGRAY);
    v.setSingleLine(true);
    v.setEllipsize(TextUtils.TruncateAt.END);
    counting.put(v, o);
    return v;
  }

  /**
   * The timers go on. From {@link #tick} and not a message of the view's: one that is always due within a second would keep
   * `settle` waiting for as long as something goes on.
   */
  private void count() {
    long now = SystemClock.elapsedRealtime();
    counting.forEach((v, o) -> {
      String text = o.status(now);
      if (!text.contentEquals(v.getText())) v.setText(text);
    });
  }

  static GradientDrawable round(int color, float radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(color);
    d.setCornerRadius(radius);
    return d;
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
    private float downX;
    private float downY;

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
      if (what == MotionEvent.ACTION_DOWN) {
        downX = e.getX();
        downY = e.getY();
      } else if (what == MotionEvent.ACTION_UP && screen.equals(FACE)) {
        // As on a Pixel Watch: the notifications are below the face. Seen here, so also when it starts on something to tap.
        float up = downY - e.getY();
        if (up >= dp(40) && up > Math.abs(e.getX() - downX)) post(() -> {
          if (window == this) show(NOTIFICATIONS);
        });
      }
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
