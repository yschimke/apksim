package dev.apksim.webview;

import android.graphics.Bitmap;
import dev.apksim.ShadowSimCookieManager;
import dev.apksim.net.PageProxy;

/**
 * What shows the pages: {@link Mac}'s WebKit pages (WKWebView, on Linux WebKitGTK), or {@link Chromium} on Linux (docs/internals/webview.md). Every call is
 * queued and returns at once; what came of it is told as an event ({@link Mac}'s EV_ numbers) by {@link #next}.
 * `id` is a page's; the methods are described where Mac declares its native ones.
 */
interface Engine {
  /** An event: its numbers and strings as webview.m writes them, and for EV_FRAME the picture. */
  record Event(int type, long view, long a, long b, long c, String[] strings, Picture picture) {}

  /** A page's pixels, to be used once. */
  interface Picture {
    /** A bitmap that shows them: `spare`, which has their size or is null, or a new one. Null: they could not be read. */
    Bitmap into(Bitmap spare);

    default void free() {}
  }

  /** The next event, once there is one. */
  Event next() throws InterruptedException;

  void frameDone(long id);

  /** `handled`: schemes of the web that are left to {@link PageHandled}, on a Mac alone. `before`: the page this one takes the place of, or 0. */
  void create(long id, int width, int height, int openWidth, boolean openHeight, float density, String userAgent, boolean dark,
      java.util.Set<String> handled, long before);

  void destroy(long id);

  void resize(long id, int width, int height, int openWidth, boolean openHeight, float density);

  void shown(long id, boolean shown);

  void transparent(long id, boolean transparent);

  void load(long id, long token, byte[] data, String mime, String base, String userAgent, String script, boolean javaScript, boolean dark,
      long form, long item, boolean anew, String[] headers, String encoding);

  void post(long id, long form, byte[] url, byte[] body);

  void clearHistory(long id);

  void stop(long id, long token, boolean say);

  void decide(long id, long decision, boolean allow);

  /** `watch`: in the world of PageScripts.WATCH, by a script that changes nothing the page shows. */
  void evaluate(long id, String script, long callback, boolean watch);

  void call(long id, long token, String script, boolean watch, boolean touch);

  void tap(long id, long token, String script, float x, float y);

  void text(long id, long token, int what, String text, int start, int length);

  void command(long id, long token, String name, String clip);

  void key(long id, long token, boolean down, int code, String types, int modifiers, boolean repeat, String command, String clip);

  void focus(long id, boolean focused);

  /** The answer to EV_BRIDGE, or to EV_DIALOG: null is cancelled, else what was typed or "". */
  void answer(long call, String result);

  /** From the next load on the app may have an answer of its own for what page `id` asks for (shouldInterceptRequest). */
  void ask(long id);

  /** Whether requests can say whose they are, without which the app is not asked about the web's. */
  default boolean asks() {
    return true;
  }

  // What answers EV_TASK and EV_INTERCEPT, in the order of Mac's native ones.

  boolean taskResponse(long key, String type, long length, String part);

  boolean taskAnswer(long key, int status, String[] headers);

  // For EV_WEB_TASK alone, which only a view with something `handled` has.

  default byte[] taskBody(long key) {
    return null;
  }

  default void taskRedirect(long key, int status, String[] headers, String to) {
    throw new UnsupportedOperationException();
  }

  boolean taskData(long key, byte[] data, int length);

  void taskEnd(long key, int failed);

  /** Pages are about to have the web: what is asked of them from here on waits for {@link #open}. */
  void opening();

  /** Pages reach the web through this proxy, or without `internet` what the app answers there; `why` there is none, else null. On a thread that may wait. */
  void open(PageProxy proxy, boolean internet, String why);

  /** Whether pages take only the server's own certificate for a host. */
  default boolean onlyItsOwn(String host) {
    return false;
  }

  /** The next page finds nothing that the ones before have kept. */
  void reset();

  /** The cookies pages have. */
  ShadowSimCookieManager.Pages cookies();

  /** The longest message a page's prompt() may bring here whole; 0: any. JsBridge sends a longer call in pieces. */
  default int longestPrompt() {
    return 0;
  }
}
