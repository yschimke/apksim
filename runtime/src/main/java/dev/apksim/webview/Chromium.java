package dev.apksim.webview;

import static dev.apksim.webview.Browser.json;

import android.app.ActivityThread;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The pages on Linux: tabs of a headless Chromium ({@link Browser}), one for each WebView that has shown something. The
 * same as webview.m does with WKWebViews, told in the same events, so all above it (SimWebView, PageInput, PageField,
 * JsBridge) is one for both (docs/internals/webview.md "Linux").
 *
 * <p>Everything here runs on one thread, apksim-webview-chromium, and nothing on it waits: a command's answer comes back to it.
 * The browser starts with the first page and ends {@link #IDLE_SECONDS} after the last.
 *
 * <p>Whatever a page loads is stopped by Fetch.requestPaused: the app's text is served there as its base address's document, the
 * app's own files as file:///android_asset/, a page's own navigation waits there for the app's answer, and the rest is refused.
 */
final class Chromium implements Engine {
  private static final int IDLE_SECONDS = 10;
  /** The world of PageScripts.WATCH, and how it talks to us. */
  private static final String WORLD = "apksim", POST = "apksimPost";

  private final File binary;
  private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
  private final ScheduledThreadPoolExecutor on;
  private final Map<Long, Page> pages = new HashMap<>();
  private final Map<String, Page> sessions = new HashMap<>();
  private final Map<String, Page> targets = new HashMap<>();
  private final Map<Long, Page> calls = new HashMap<>();  // @JavascriptInterface calls in progress
  private Browser browser;
  private long next = 1, idle;
  private java.nio.file.Path profile;  // one for every browser of this process: what pages keep is there when the next one starts
  private String copied;  // the last text a page copied, and how often one has
  private long copies;

  Chromium(File binary) {
    this.binary = binary;
    on = new ScheduledThreadPoolExecutor(1, r -> {
      Thread t = new Thread(r, "apksim-webview-chromium");
      t.setDaemon(true);
      return t;
    });
    on.setRemoveOnCancelPolicy(true);
  }

  private void run(Runnable r) {
    on.execute(() -> guarded(r));
  }

  private void after(long millis, Runnable r) {
    on.schedule(() -> guarded(r), millis, TimeUnit.MILLISECONDS);
  }

  private static void guarded(Runnable r) {
    try {
      r.run();
    } catch (RuntimeException | LinkageError e) {
      System.err.println("[apksim] webview: " + e);
      e.printStackTrace();
    }
  }

  private void emit(int type, long view, long a, long b, long c, String... strings) {
    events.add(new Event(type, view, a, b, c, strings, null));
  }

  private Browser browser(float density) throws IOException {
    if (browser == null) {
      if (profile == null) profile = Browser.profile();
      browser = new Browser(binary, density, profile, this::run, this::event, this::ended);
    }
    return browser;
  }

  /** The browser ended by itself: every page with it. */
  private void ended() {
    if (browser == null) return;
    String said = browser.said();
    browser.close();
    browser = null;
    for (Page p : new ArrayList<>(pages.values())) {
      emit(Mac.EV_CRASHED, p.id, p.session.isEmpty() ? 1 : 0, 0, 0, binary + " ended" + (said.isEmpty() ? "" : ": " + said));
      p.forget();
    }
  }

  private void event(String session, String method, JSONObject params) {
    if (session.isEmpty()) {
      JSONObject info = params.optJSONObject("targetInfo");
      Page p = info == null ? null : targets.get(info.optString("targetId"));
      if (p != null && method.equals("Target.targetInfoChanged")) p.titled();
      return;
    }
    Page p = sessions.get(session);
    if (p != null) p.event(method, params);
  }

  // ---------------------------------------------------------------- Engine

  @Override public Event next() throws InterruptedException {
    return events.take();
  }

  /** Chromium cuts a dialog's message at 10,240 characters. */
  @Override public int longestPrompt() {
    return 8000;
  }

  private void with(long id, Consumer<Page> then) {
    run(() -> {
      Page p = pages.get(id);
      if (p != null) p.ready(() -> then.accept(p));
    });
  }

  @Override public void create(long id, int width, int height, int openWidth, boolean openHeight, float density, String userAgent, boolean dark) {
    run(() -> {
      Page p = new Page(id);
      p.size(width, height, openWidth, openHeight, density);
      p.userAgent = userAgent;
      p.dark = dark;
      pages.put(id, p);
      idle++;
      try {
        p.open(browser(p.density));
      } catch (IOException e) {
        p.forget();
        emit(Mac.EV_CRASHED, id, 1, 0, 0, binary + " did not start: " + e.getMessage());
      }
    });
  }

  @Override public void destroy(long id) {
    run(() -> {
      Page p = pages.get(id);
      if (p == null) return;
      p.forget();
      if (browser != null && p.target != null) browser.send("", "Target.closeTarget", json("targetId", p.target), null);
      if (!pages.isEmpty()) return;
      long now = ++idle;
      after(IDLE_SECONDS * 1000L, () -> {
        if (idle != now || browser == null) return;
        browser.close();
        browser = null;
      });
    });
  }

  @Override public void resize(long id, int width, int height, int openWidth, boolean openHeight, float density) {
    with(id, p -> {
      p.size(width, height, openWidth, openHeight, density);
      p.layout();
      p.force = true;
      p.measure();
      p.changed();
    });
  }

  @Override public void shown(long id, boolean shown) {
    with(id, p -> {
      p.shown = shown;
      p.force = true;
      p.changed();
    });
  }

  @Override public void transparent(long id, boolean transparent) {
    with(id, p -> {
      p.send("Emulation.setDefaultBackgroundColorOverride", transparent ? json("color", json("r", 0, "g", 0, "b", 0, "a", 0)) : null, null);
      p.changed();
    });
  }

  @Override public void frameDone(long id) {
    with(id, p -> p.frameOut = false);
  }

  @Override public void load(long id, long token, byte[] data, String mime, String base, String userAgent, String script, boolean javaScript, boolean dark) {
    with(id, p -> {
      p.userAgent = userAgent;
      p.dark = dark;
      p.load(new Load(token, base == null ? null : data, mime, base == null ? new String(data, StandardCharsets.US_ASCII) : base, script, javaScript));
    });
  }

  @Override public void stop(long id, long token, boolean say) {
    with(id, p -> p.stop(token, say));
  }

  @Override public void decide(long id, long decision, boolean allow) {
    with(id, p -> p.decide(decision, allow));
  }

  @Override public void evaluate(long id, String script, long callback) {
    with(id, p -> {
      p.appScripts++;
      p.evaluate(script, false, false, r -> {
        p.appScripts--;
        p.changed();
        if (callback != 0) emit(Mac.EV_EVAL, id, callback, 0, 0, r.json());
      });
    });
  }

  @Override public void answer(long call, String result) {
    run(() -> {
      Page p = calls.remove(call);
      if (p == null || p.bridgeCall != call) return;  // its page has gone, and its dialog with it: another page's may be open
      p.bridgeCall = 0;
      p.dialog(result);
    });
  }

  @Override public void call(long id, long token, String script, boolean watch, boolean touch) {
    with(id, p -> p.input(token, done -> {
      if (!touch) {
        p.evaluate(script, watch, false, r -> done.accept(r.text()));
        return;
      }
      // As webview.m: a swipe's end is no touch to the page once the page scrolls by it.
      p.evaluate("window." + PageScripts.KEY + "?" + PageScripts.KEY + ".own():''", watch, false,
          own -> p.evaluate(script, watch, p.gesture(own.text().equals("true")), r -> done.accept(r.text())));
    }));
  }

  @Override public void tap(long id, long token, String script, float x, float y) {
    with(id, p -> p.input(token, done -> p.evaluate(script, false, p.gesture(true), r -> {
      String answer = r.text();
      if (!answer.isEmpty() && !answer.contains("\"click\":true")) done.accept(answer);
      else p.click(x, y, () -> done.accept(answer));
    })));
  }

  @Override public void text(long id, long token, int what, String text, int start, int length) {
    with(id, p -> p.input(token, done -> p.text(what, text, start, length, () -> p.reported("false,true", () -> done.accept("")))));
  }

  @Override public void command(long id, long token, String name, String clip) {
    with(id, p -> {
      long asOf = copies;
      p.input(token, done -> p.command(name, asOf == copies || clip == null ? clip : copied, () -> done.accept("")));
    });
  }

  @Override public void key(long id, long token, boolean down, int code, String types, int modifiers, boolean repeat, String command, String clip) {
    with(id, p -> {
      long asOf = copies;
      p.input(token, done -> p.key(down, code, types, modifiers, repeat, left -> {
        if (left && down && command.length() > 1 && command.startsWith("!")) {
          p.command(command.substring(1), asOf == copies || clip == null ? clip : copied, () -> done.accept(""));
        } else {
          p.reported("", () -> done.accept(left ? "unhandled" : ""));
        }
      }));
    });
  }

  @Override public void focus(long id, boolean focused) {
    with(id, p -> p.focus(focused));
  }

  // ---------------------------------------------------------------- addresses

  /** apksim-test: pages (webview.m, TestPages) are of a scheme no Chromium loads, so they have a server's address there. */
  private static final String[][] TEST = {{"apksim-test://", "https://apksim-test.invalid/"}, {"apksim-test-hang://", "https://apksim-test-hang.invalid/"}};

  private static String there(String address) {
    if (Mac.TEST_PAGES) for (String[] t : TEST) if (address.startsWith(t[0])) return t[1] + address.substring(t[0].length());
    return address;
  }

  private static String here(String url) {
    if (Mac.TEST_PAGES) for (String[] t : TEST) if (url.startsWith(t[1])) return t[0] + url.substring(t[1].length());
    return url;
  }

  private static String withoutPlace(String url) {
    int hash = url.indexOf('#');
    return hash < 0 ? url : url.substring(0, hash);
  }

  private static String scheme(String url) {
    int colon = url.indexOf(':');
    return colon < 0 ? "" : url.substring(0, colon).toLowerCase(Locale.ROOT);
  }

  /** What Chromium asks Fetch about, and so holds until it is answered. */
  private static boolean held(String url) {
    return switch (scheme(url)) {
      case "http", "https", "file" -> true;
      default -> false;
    };
  }

  /** The app's own file at file:///android_asset/ or file:///android_res/, or null. */
  private static byte[] file(String url) {
    String path = android.net.Uri.decode(url.replaceFirst("[?#].*", "").substring("file:///".length()));
    Context app = ActivityThread.currentApplication();
    if (app == null) return null;
    try (InputStream in = path.startsWith("android_asset/") ? app.getAssets().open(path.substring("android_asset/".length())) : resource(app, path)) {
      return in == null ? null : in.readAllBytes();
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  private static InputStream resource(Context app, String path) {
    String[] parts = path.split("/");  // android_res, type, name.ext
    if (parts.length != 3) return null;
    int id = app.getResources().getIdentifier(parts[2].replaceFirst("\\..*", ""), parts[1], app.getPackageName());
    return id == 0 ? null : app.getResources().openRawResource(id);
  }

  private static final Map<String, String> TYPES = Map.ofEntries(Map.entry("html", "text/html"), Map.entry("htm", "text/html"), Map.entry("xhtml", "application/xhtml+xml"),
      Map.entry("js", "text/javascript"), Map.entry("mjs", "text/javascript"), Map.entry("css", "text/css"), Map.entry("json", "application/json"), Map.entry("map", "application/json"),
      Map.entry("svg", "image/svg+xml"), Map.entry("png", "image/png"), Map.entry("jpg", "image/jpeg"), Map.entry("jpeg", "image/jpeg"), Map.entry("gif", "image/gif"),
      Map.entry("webp", "image/webp"), Map.entry("ico", "image/x-icon"), Map.entry("woff", "font/woff"), Map.entry("woff2", "font/woff2"), Map.entry("ttf", "font/ttf"),
      Map.entry("otf", "font/otf"), Map.entry("wasm", "application/wasm"), Map.entry("txt", "text/plain"), Map.entry("md", "text/plain"), Map.entry("xml", "text/xml"),
      Map.entry("mp3", "audio/mpeg"), Map.entry("ogg", "audio/ogg"), Map.entry("wav", "audio/wav"), Map.entry("mp4", "video/mp4"), Map.entry("webm", "video/webm"),
      Map.entry("pdf", "application/pdf"));

  private static String type(String url) {
    String path = url.replaceFirst("[?#].*", "");
    return TYPES.getOrDefault(path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT), "application/octet-stream");
  }

  static boolean ownFile(String url) {
    return url.startsWith("file:///android_asset/") || url.startsWith("file:///android_res/");
  }

  // ---------------------------------------------------------------- scripts

  /** What a script came to. */
  private record Result(Object value, boolean failed) {
    String text() {
      return value instanceof String s ? s : "";
    }

    String json() {
      StringBuilder b = new StringBuilder();
      append(b, failed ? null : value);
      return b.toString();
    }
  }

  /** As JSON.stringify writes it: org.json escapes '/', and has no short way to write a double. */
  private static void append(StringBuilder b, Object v) {
    if (v instanceof String s) {
      b.append('"');
      for (int i = 0; i < s.length(); i++) {
        char c = s.charAt(i);
        switch (c) {
          case '"', '\\' -> b.append('\\').append(c);
          case '\n' -> b.append("\\n");
          case '\r' -> b.append("\\r");
          case '\t' -> b.append("\\t");
          case '\b' -> b.append("\\b");
          case '\f' -> b.append("\\f");
          default -> {
            if (c < ' ') b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
          }
        }
      }
      b.append('"');
    } else if (v instanceof Number n) {
      double d = n.doubleValue();
      if (d == Math.rint(d) && Math.abs(d) < 1e15) b.append((long) d);
      else b.append(d);
    } else if (v instanceof JSONArray a) {
      b.append('[');
      for (int i = 0; i < a.length(); i++) {
        if (i > 0) b.append(',');
        append(b, a.opt(i));
      }
      b.append(']');
    } else if (v instanceof JSONObject o) {
      b.append('{');
      for (Iterator<String> i = o.keys(); i.hasNext();) {
        String k = i.next();
        if (b.charAt(b.length() - 1) != '{') b.append(',');
        append(b, k);
        b.append(':');
        append(b, o.opt(k));
      }
      b.append('}');
    } else {
      b.append(v instanceof Boolean ? v.toString() : "null");
    }
  }

  private static String quoted(String s) {
    StringBuilder b = new StringBuilder();
    append(b, s);
    return b.toString();
  }

  // ---------------------------------------------------------------- a page

  /** A load of the app's. `text`: the document, at `address`; null: what is there. */
  private static final class Load {
    final long token;
    final byte[] text;
    final String mime;
    final String address;
    final String script;
    final boolean javaScript;
    String url;      // what Chromium is asked for
    String loader;   // Chromium's name for it, once it has begun
    boolean written; // about:blank's text is in it
    int tries;

    Load(long token, byte[] text, String mime, String address, String script, boolean javaScript) {
      this.token = token;
      this.text = text;
      this.mime = mime;
      this.address = address;
      this.script = script;
      this.javaScript = javaScript;
    }

    /** Text at about:blank, which is no request of Chromium's to answer: written into the empty document. So is that of a scheme it does not know. */
    boolean writes() {
      return text != null && !held(address);
    }
  }

  /** The page on its way to another document, or the document there. */
  private static final class Nav {
    String loader;
    String url;          // the app's name for it
    Load app;            // of the app's
    long decision;       // of the page's: Java's number for it
    List<Event> unsaid;  // what came of it while Java has not answered yet (about:, which Chromium does not hold)
    String request;      // Chromium holds it at this one
    boolean replace;     // in the page's history
    boolean put;         // Java has the question
    Nav before;          // the page left that one, which Java had let go, for this one
    Reply reply;         // what Chromium gets at its address
    boolean ready;       // Chromium is told to go there
    boolean redirected;
    boolean allowed;
    boolean loaded;
    boolean old;         // the app has asked for another since, and hears of that one

    long of() {
      return app != null ? 0 : decision;
    }
  }

  /** null type: nothing is served (blob:, about:, data:). */
  private record Reply(String type, byte[] body) {}

  private final class Page {
    final long id;
    String target;
    String session = "";
    private List<Runnable> before = new ArrayList<>();  // until it has its session
    private boolean gone;

    int width, height, openWidth;
    boolean openHeight;
    float density;
    String userAgent;
    boolean dark;

    private String world;        // WATCH's in the main frame: its execution context
    private Load newest;         // the app's last load, until it is stopped
    private Nav coming;
    private Nav there;
    private String url = "about:blank";
    private boolean asked;       // the page itself has asked to go somewhere, which begins next
    private String askedMethod = "GET";
    private Nav asking;          // the page's last wish, until Java has answered
    private boolean replaces;
    private final Map<Long, Nav> decisions = new HashMap<>();
    private final Map<Long, String> frames = new HashMap<>();  // the same of frames in it: their requests
    private String[] late;       // a page that came although its load had been given up: address, of:, whether of the app's
    private final List<String> scripts = new ArrayList<>();  // those of `dressed`, added for each new document
    private Load dressed;
    private int contentWidth, contentHeight;

    private final ArrayDeque<Runnable> inputs = new ArrayDeque<>();
    private boolean inputRunning;
    private long inputDone, inputShown;
    private long touchedAt = Long.MIN_VALUE / 2;
    private String composed = "";
    private final StringBuilder bridged = new StringBuilder();  // the first pieces of a long call
    private long bridgeCall;  // the one whose dialog is open, 0: none

    boolean shown, force, frameOut;
    private boolean armed;
    private long looking, looks;  // 0: no look is on its way
    private long changedAt, turn, frame;
    private byte[] last;
    private boolean focused = true;
    private int appScripts;    // on their way
    private int askedByTouch;
    private boolean tall;      // a view that asks the page for its height has less than that: the page has the view's
    private boolean blank;     // stopped before its body: Chromium draws nothing of it
    private final List<Runnable> afterLook = new ArrayList<>();
    private boolean relayout;  // in afterLook: the page still has its old size

    Page(long id) {
      this.id = id;
    }

    void ready(Runnable r) {
      if (before != null) before.add(r);
      else r.run();
    }

    void forget() {
      gone = true;
      pages.remove(id, this);
      sessions.remove(session, this);
      targets.remove(target, this);
      calls.values().removeIf(p -> p == this);
      inputs.clear();
      decisions.clear();
    }

    void send(String method, JSONObject params, Browser.Then then) {
      send(method, params, false, then);
    }

    private void send(String method, JSONObject params, boolean data, Browser.Then then) {
      if (gone || browser == null) return;
      browser.send(session, method, params, data, then == null ? null : a -> {
        if (!gone) then.answer(a);
      });
    }

    void size(int w, int h, int openWidth, boolean openHeight, float density) {
      width = w;
      height = h;
      this.openWidth = openWidth;
      this.openHeight = openHeight;
      this.density = density > 0 ? density : 1;
    }

    void open(Browser b) {
      b.send("", "Target.createTarget", json("url", "about:blank", "width", css(width), "height", css(height), "newWindow", true), made -> {
        target = made.result().optString("targetId");
        if (gone) {
          if (!target.isEmpty()) b.send("", "Target.closeTarget", json("targetId", target), null);
          return;
        }
        b.send("", "Target.attachToTarget", json("targetId", target, "flatten", true), at -> {
          if (gone) {
            b.send("", "Target.closeTarget", json("targetId", target), null);
            return;
          }
          session = at.result().optString("sessionId");
          if (session.isEmpty()) {
            forget();
            emit(Mac.EV_CRASHED, id, 1, 0, 0, binary + " opened no page: " + made.error() + at.error());
            return;
          }
          sessions.put(session, this);
          targets.put(target, this);
          b.send("", "Target.setDiscoverTargets", json("discover", true), null);
          b.send("", "Browser.setDownloadBehavior", json("behavior", "deny"), null);
          send("Page.enable", null, null);
          send("Runtime.enable", null, null);
          send("Network.enable", null, null);
          send("Runtime.addBinding", json("name", POST, "executionContextName", WORLD), null);
          send("Page.setInterceptFileChooserDialog", json("enabled", true), null);
          send("Fetch.enable", json("patterns", new JSONArray().put(json("urlPattern", "*"))), null);
          dress();
          layout();
          // Answered by the page's process once it has done all that: a load sent before would come to a page that tells nothing yet.
          send("Runtime.evaluate", json("expression", "0"), done -> {
            List<Runnable> now = before;
            before = null;
            now.forEach(Runnable::run);
          });
        });
      });
    }

    private int css(int pixels) {
      return Math.max(1, (int) Math.ceil(pixels / density));
    }

    /** What a page can read of the app: its user agent and its theme. */
    private void dress() {
      if (userAgent != null) send("Emulation.setUserAgentOverride", json("userAgent", userAgent), null);
      send("Emulation.setEmulatedMedia", json("features", new JSONArray().put(json("name", "prefers-color-scheme", "value", dark ? "dark" : "light"))), null);
    }

    /** As webview.m's applyLayout: where the view asks the page for its size, laid out for next to no height and the display's width. */
    /**
     * Not while a picture is being taken: Chromium puts the size back that it had when it began, and all later ones have the old size.
     * After it, then, with what follows from the page's size.
     */
    void layout() {
      if (looking != 0) {
        if (!relayout) {
          afterLook.add(() -> {
            relayout = false;
            layout();
            measure();
            changed();
          });
        }
        relayout = true;
        return;
      }
      send("Emulation.setDeviceMetricsOverride", json("width", css(openWidth > 0 ? openWidth : width), "height", openHeight && !tall ? 1 : css(height),
          "deviceScaleFactor", (double) density, "mobile", false), null);
    }

    // -------------------------------------------------------------- scripts

    private boolean gesture(boolean yes) {
      if (yes) touchedAt = System.nanoTime();
      return yes;
    }

    void evaluate(String script, boolean watch, boolean touch, Consumer<Result> then) {
      JSONObject p = json("expression", script, "returnByValue", true, "userGesture", touch);
      if (watch && world == null) {
        send("Page.createIsolatedWorld", json("frameId", target, "worldName", WORLD), a -> {
          Browser.put(p, "contextId", a.result().optInt("executionContextId"));
          evaluate(p, then);
        });
        return;
      }
      if (watch) Browser.put(p, "uniqueContextId", world);
      evaluate(p, then);
    }

    private void evaluate(JSONObject p, Consumer<Result> then) {
      send("Runtime.evaluate", p, a -> {
        JSONObject r = a.result().optJSONObject("result");
        then.accept(new Result(r == null || r.isNull("value") ? null : r.opt("value"), a.error() != null || r == null || a.result().has("exceptionDetails")));
      });
    }

    private interface Facts {
      void are(String title, int width, int height);
    }

    /** webview.m's PAGE_FACTS. */
    private void facts(Facts then) {
      evaluate("(function(){var d=document.documentElement,b=document.body;if(!d)return[document.title,0,0];var y=window.scrollY,h=d.scrollHeight;"
          + "if(h<=" + (openHeight && !tall ? "0" : "window.innerHeight") + ")h=Math.max(d.getBoundingClientRect().bottom,b?b.getBoundingClientRect().bottom:0)+y;"
          + "window.apksimSeen=" + (openHeight && !tall ? css(height) : 0) + ";if(window.apksimScrolled)apksimScrolled();return[document.title,d.scrollWidth,Math.ceil(h)]})()", true, false, r -> {
            JSONArray a = r.value() instanceof JSONArray all ? all : new JSONArray();
            then.are(a.optString(0), a.optInt(1), a.optInt(2));
          });
    }

    void measure() {
      if (relayout) return;
      facts((t, w, h) -> {
        if (openHeight && tall != h > css(height)) {  // from the size it has with next to no height, which is what the view asks for
          tall = !tall;
          layout();
          if (!tall) {
            measure();
            return;
          }
        }
        if (w == contentWidth && h == contentHeight) return;
        contentWidth = w;
        contentHeight = h;
        emit(Mac.EV_SIZE, id, w, h, 0);
      });
    }

    /** The browser has another name for the tab, or WATCH_FIRST has seen the title change, which the browser is late to tell. */
    void titled() {
      evaluate("document.title", true, false, r -> emit(Mac.EV_STATE, id, 0, 0, 0, r.text()));
      changed();
    }

    // -------------------------------------------------------------- loads

    void load(Load l) {
      refuseAll();
      leave();
      newest = l;
      late = null;
      if (l.text != null && scheme(l.address).equals("javascript")) {
        failed(null, -1, 0, true, l.address, "net", "net::ERR_FAILED");
        return;
      }
      String to = there(l.address);
      l.url = l.writes() ? "about:blank" : to;
      // An address that differs from the page's behind the '#' only is a move in that page: a new text there is loaded without it,
      // which a script then adds.
      String place = null;
      if (l.text != null && !l.writes() && to.contains("#") || l.text == null && there != null && there.app != null && there.app.text != null && to.contains("#")
          && withoutPlace(to).equals(withoutPlace(there(url)))) {
        place = "try{if(window===top&&location.href===" + quoted(android.net.Uri.parse(withoutPlace(to)).toString()) + ")history.replaceState(null,''," + quoted(to.substring(to.indexOf('#'))) + ")}catch(e){}";
        l.url = withoutPlace(to);
      }
      for (String s : scripts) send("Page.removeScriptToEvaluateOnNewDocument", json("identifier", s), null);
      scripts.clear();
      dressed = l;
      if (place != null) add(l, place, false);
      // The document that is written into has its scripts from write(): document.open() takes the listeners of those that ran before.
      String not = l.writes() ? "if(window!==top||location.href!=='about:blank')" : "";
      add(l, not + "{" + PageScripts.PAGE + PAGE_TOO + "}", false);
      add(l, not + "{" + WATCH_FIRST + PageScripts.WATCH + "}", true);
      if (l.script != null) add(l, not + "{" + l.script + "}", false);
      dress();
      // Its process has the scripts once it answers. One that is busy for good gets another document all the same.
      boolean[] gone = {false};
      Runnable go = () -> {
        if (!gone[0] && l == newest) {
          if (l.text != null || !held(l.url)) go(l);
          else {
            Nav n = coming = new Nav();
            n.app = l;
            n.url = l.address;
            n.allowed = true;
            emit(Mac.EV_STARTED, id, 0, l.token, 0, n.url);
            fetch(n);
          }
        }
        gone[0] = true;
      };
      send("Emulation.setScriptExecutionDisabled", json("value", !l.javaScript), a -> go.run());
      after(2000, go);
      changed();
    }

    private void add(Load l, String source, boolean watch) {
      JSONObject p = json("source", source);
      if (watch) Browser.put(p, "worldName", WORLD);
      send("Page.addScriptToEvaluateOnNewDocument", p, a -> {
        String made = a.result().optString("identifier");
        if (l == dressed) scripts.add(made);
        else send("Page.removeScriptToEvaluateOnNewDocument", json("identifier", made), null);
      });
    }

    private void go(Load l) {
      // The address of the page there, place and all, is that page once more, which Chromium takes for a move in it.
      boolean again = l.text == null && l.url.contains("#") && there != null && !there.old && l.url.equals(there(url));
      send(again ? "Page.reload" : "Page.navigate", again ? null : json("url", l.url), a -> {
        if (l != newest || again) return;
        String error = a.error() != null ? a.error() : a.result().optString("errorText");
        if (a.error() != null) {
          failed(null, -1000, 0, true, l.address, "NSURLErrorDomain", error);
        } else if (!error.isEmpty()) {
          // The page went elsewhere in the milliseconds in which Chromium decided on the load.
          if (error.equals("net::ERR_ABORTED") && !a.result().optBoolean("isDownload") && held(l.url) && ++l.tries < 100 && System.nanoTime() - pageWent < 1_000_000_000L) {
            l.loader = null;
            go(l);
            return;
          }
          if (coming != null && coming.app == l) coming = null;
          if (error.equals("net::ERR_ABORTED")) failed(null, -999, 0, true, l.address, "NSURLErrorDomain", error);
          else failed(null, -1, 0, true, l.address, "net", error);
        } else if (!a.result().has("loaderId")) {
          newest = null;
          emit(Mac.EV_PLACE, id, l.token, 0, 0, l.address);
          force = true;
          changed();
        }
      });
    }

    private long pageWent = Long.MIN_VALUE / 2;

    private void say(Nav n, int type, long a, long b, long c, String... strings) {
      if (n != null && n.unsaid != null) n.unsaid.add(new Event(type, id, a, b, c, strings, null));
      else emit(type, id, a, b, c, strings);
    }

    /** `before` its page was there. */
    private void failed(Nav n, long code, long of, boolean before, String url, String domain, String description) {
      say(n, Mac.EV_ERROR, code, of, before ? 1 : 0, url, domain, description);
      force = true;
      changed();
    }

    void stop(long token, boolean say) {
      refuseAll();
      leave();
      newest = null;
      Nav at = there;
      send("Page.stopLoading", null, a -> facts((t, w, h) -> {  // the page's answer: what had come by then has come
        if (say && late != null) {
          emit(Mac.EV_STARTED, id, Long.parseLong(late[1]), token, 0, late[0]);
          emit(Mac.EV_COMMITTED, id, Long.parseLong(late[2]), 0, 0, late[0]);
        }
        late = null;
        if (at != null) at.loaded = true;
        emit(Mac.EV_STOPPED, id, token, 0, 0, url);
        emit(Mac.EV_STATE, id, 0, 0, 0, t);
        contentWidth = w;
        contentHeight = h;
        emit(Mac.EV_SIZE, id, w, h, 0);
        measure();
        force = true;
        changed();
      }));
    }

    /** What is on its way is not wanted any more: Chromium may still say that it is there. */
    private void leave() {
      if (coming == null) return;
      coming.old = true;
      if (!coming.ready && coming.loader == null) coming = null;
    }

    /**
     * Where the page there wants to go: WATCH_FIRST or Fetch has kept it from going. While Chromium waits for a document it answers no
     * script and opens no window, however long that takes: so Java is asked first, then the document is fetched, and only then
     * Chromium is sent there.
     */
    private void wants(String to, boolean replace, int touch, String method) {
      if (newest != null && (there == null || there.app != newest) && touch == 0) return;  // the app's load is about to have its place
      Nav n = new Nav();
      n.url = here(to);
      n.replace = replace;
      if (asking != null) {
        asking.old = true;
        n.before = asking.put ? null : asking.before;
      }
      asking = n;
      send("Runtime.evaluate", json("expression", "0"), a -> {  // the script that wants it may still want another
        if (asking != n) return;
        n.put = true;
        ask(n, Mac.GOES_MAIN | touch, method);
      });
    }

    /** The page has called window.stop(). */
    private void stops() {
      if (asking != null && asking.put) asking.old = true;
      Nav n = coming;
      if (n == null || n.app != null || n.ready || n.loader != null) return;
      coming = null;
      failed(null, -999, n.of(), true, n.url, "NSURLErrorDomain", "net::ERR_ABORTED");
    }

    /** The document of a navigation that Java or the app wants, and then Chromium goes to it. */
    private void fetch(Nav n) {
      String to = there(n.url);
      if (ownFile(to)) {
        byte[] body = file(to);
        if (body == null) lost(n, "net", "net::ERR_FAILED");
        else had(n, new Reply(type(to), body));
      } else if (Mac.TEST_PAGES && to.startsWith(TEST[1][1])) {
        return;  // never
      } else if (Mac.TEST_PAGES && to.startsWith(TEST[0][1])) {
        test(n, to);
      } else if (held(to)) {
        lost(n, "net", "net::ERR_INTERNET_DISCONNECTED");
      } else if (scheme(to).equals("data") && n.app == null) {
        coming = null;
        failed(null, -999, n.of(), true, n.url, "NSURLErrorDomain", "net::ERR_ABORTED");  // no browser lets a page go to one
      } else {
        had(n, new Reply(null, null));
      }
    }

    private void lost(Nav n, String domain, String error) {
      if (coming != n) return;
      coming = null;
      failed(null, -1, n.of(), true, n.url, domain, error);
    }

    private void had(Nav n, Reply reply) {
      if (coming != n || n.old) return;
      n.reply = reply;
      n.ready = true;
      if (n.app != null) {
        n.app.url = there(n.url);
        go(n.app);
        return;
      }
      evaluate("window.apksimGo?(apksimGo(" + quoted(there(n.url)) + "," + n.replace + "),1):0", true, false, a -> {
        if (coming == n && !(a.value() instanceof Number done && done.intValue() == 1)) send("Page.navigate", json("url", there(n.url)), null);
      });
    }

    private void test(Nav n, String url) {
      String to = url.substring(TEST[0][1].length()), query = to.contains("?") ? to.substring(to.indexOf('?') + 1) : "";
      if (to.startsWith("to")) {
        n.redirected = true;
        n.url = query;
        ask(n, Mac.GOES_MAIN | Mac.GOES_REDIRECT, "GET");
      } else if (to.startsWith("page")) {
        long ms = 0;
        for (String part : query.split("&")) if (part.startsWith("ms=")) ms = Long.parseLong(part.substring(3).replaceFirst("#.*", ""));
        String body = "<title>" + android.net.Uri.parse(here(url)).getPath() + "</title><p>" + here(url) + "</p>";
        after(ms, () -> had(n, new Reply("text/html;charset=utf-8", body.getBytes(StandardCharsets.UTF_8))));
      }
    }

    /** Where the page wants to go, for Java, until {@link #decide}. */
    private void ask(Nav n, int flags, String method) {
      n.decision = n.decision == 0 ? next++ : n.decision;
      long decision = n.redirected ? next++ : n.decision;
      decisions.put(decision, n);
      emit(Mac.EV_POLICY, id, decision, flags, 0, n.url, method);
    }

    void decide(long decision, boolean allow) {
      String frame = frames.remove(decision);
      if (frame != null) {
        if (allow) proceed(frame, frame.substring(frame.indexOf(' ') + 1));
        else refuse(frame.substring(0, frame.indexOf(' ')));
        return;
      }
      Nav n = decisions.remove(decision);
      if (n == null) return;
      if (asking == n) asking = null;
      String request = n.request;
      n.request = null;
      if (!allow) {
        n.unsaid = null;
        n.old = true;
        if (coming == n) coming = null;
        if (request != null) refuse(request);
        if (n.redirected) failed(null, 102, n.of(), true, n.url, "WebKitErrorDomain", "taken by the app");
        if (n.before != null) left(n.before);
        return;
      }
      if (n.old && n.put) {  // the page has stopped, or wants to go elsewhere, which Java is about to hear: this one ends if it may not
        if (asking != null) asking.before = n;
        else left(n);
        return;
      }
      n.allowed = true;
      if (n.redirected) {
        fetch(n);
        return;
      }
      if (newest != null && (there == null || there.app != newest)) newest = null;  // the touch that got ahead of the app's load
      late = null;
      if (coming != null && coming != n) {
        coming.old = true;
        if (coming.app == null) left(coming);
      }
      if (there != n) coming = n;
      if (n.put) {
        emit(Mac.EV_STARTED, id, n.of(), 0, 0, n.url);
        fetch(n);
        return;
      }
      List<Event> said = n.unsaid;
      n.unsaid = null;
      if (said != null) events.addAll(said);
      if (request != null) serve(n, request);
    }

    private void left(Nav n) {
      failed(null, -999, n.of(), true, n.url, "NSURLErrorDomain", "net::ERR_ABORTED");
    }

    private void refuseAll() {
      asking = null;
      for (Long k : new ArrayList<>(decisions.keySet())) decide(k, false);
      for (Long k : new ArrayList<>(frames.keySet())) decide(k, false);
    }

    private void refuse(String request) {
      send("Fetch.failRequest", json("requestId", request, "errorReason", "Aborted"), null);
    }

    private void fulfil(String request, int status, String type, byte[] body) {
      send("Fetch.fulfillRequest", json("requestId", request, "responseCode", status, "responseHeaders",
          new JSONArray().put(json("name", "Content-Type", "value", type)), "body", Base64.getEncoder().encodeToString(body)), null);
    }

    /** The document of a navigation that Chromium waits for. */
    private void serve(Nav n, String request) {
      if (n.app != null && n.app.text != null) fulfil(request, 200, n.app.mime + ";charset=utf-8", n.app.text);
      else if (n.reply != null && n.reply.type() != null) fulfil(request, 200, n.reply.type(), n.reply.body());
      else proceed(request + " ", there(n.url));
    }

    private void proceed(String request, String url) {
      String at = request.substring(0, request.indexOf(' '));
      if (ownFile(url)) {
        byte[] body = file(url);
        if (body == null) send("Fetch.failRequest", json("requestId", at, "errorReason", "Failed"), null);
        else fulfil(at, 200, type(url), body);
      } else if (held(url)) {
        refuse(at);
      } else {
        send("Fetch.continueRequest", json("requestId", at), null);
      }
    }

    // -------------------------------------------------------------- what Chromium reports

    void event(String method, JSONObject p) {
      boolean main = p.optString("frameId").equals(target);
      switch (method) {
        case "Runtime.executionContextCreated" -> {
          JSONObject c = p.optJSONObject("context"), data = c == null ? null : c.optJSONObject("auxData");
          if (data != null && c.optString("name").equals(WORLD) && data.optString("frameId").equals(target)) world = c.optString("uniqueId");
        }
        case "Runtime.executionContextsCleared" -> world = null;
        case "Runtime.executionContextDestroyed" -> {
          if (p.optString("executionContextUniqueId").equals(world)) world = null;
        }
        case "Runtime.bindingCalled" -> heard(p.optString("payload"));
        case "Page.frameRequestedNavigation" -> {
          String to = p.optString("url");
          if (!p.optString("disposition", "currentTab").equals("currentTab")) return;  // a download, or Page.windowOpen
          if (main) {
            asked = true;
            askedByTouch = byTouch();
            askedMethod = p.optString("reason").equals("formSubmissionPost") ? "POST" : "GET";
          } else if (!held(to) && !scheme(to).equals("about") && !scheme(to).equals("javascript")) {
            frames.put(next, "- ");  // Chromium holds none of these; an app may only take one it would not load
            emit(Mac.EV_POLICY, id, next++, byTouch(), 0, to, "GET");
          }
        }
        case "Page.frameStartedNavigating" -> {
          if (main) begins(p.optString("loaderId"), p.optString("url"), p.optString("navigationType"));
        }
        case "Fetch.requestPaused" -> paused(p);
        case "Page.frameNavigated" -> {
          JSONObject f = p.optJSONObject("frame");
          if (f == null || !f.optString("id").equals(target)) return;
          bridged.setLength(0);
          committed(f.optString("loaderId"), f.optString("url") + f.optString("urlFragment"));
        }
        case "Page.navigatedWithinDocument" -> {
          if (main) {
            url = here(p.optString("url"));
            changed();
          }
        }
        case "Page.domContentEventFired" -> {
          if (there != null && !there.old) say(there, Mac.EV_STATE, 80, 0, 0, "");
        }
        case "Page.loadEventFired" -> loaded();
        case "Page.frameStoppedLoading" -> {
          if (main) stopped();
        }
        case "Page.windowOpen" -> {
          Nav n = new Nav();
          n.url = here(p.optString("url"));
          if (n.url.isEmpty() || n.url.equals("about:blank")) return;
          n.old = true;
          ask(n, Mac.GOES_MAIN | Mac.GOES_NEW_WINDOW | (p.optBoolean("userGesture") ? Mac.GOES_GESTURE : 0), "GET");
        }
        case "Network.webSocketCreated" -> emit(Mac.EV_BLOCKED, id, 0, 0, 0, p.optString("url"));
        case "Page.javascriptDialogOpening" -> dialog(p);
        case "Page.javascriptDialogClosed" -> bridgeCall = 0;
        case "Inspector.targetCrashed" -> {
          forget();
          browser.send("", "Target.closeTarget", json("targetId", target), null);
          emit(Mac.EV_CRASHED, id, 0, 0, 0);
        }
        default -> {}
      }
    }

    /** A script of the app's, which answers after the navigation it asked for, is no touch. */
    private int byTouch() {
      return appScripts > 0 && !inputRunning ? 0 : System.nanoTime() - touchedAt < 1_000_000_000L ? Mac.GOES_GESTURE : 0;
    }

    private void begins(String loader, String to, String type) {
      if (type.contains("ameDocument")) return;
      Nav n = new Nav();
      n.loader = loader;
      if (coming != null && coming.ready && coming.loader == null && (coming.app != null || !type.startsWith("history"))) {
        asked = false;
        coming.loader = loader;
        if (coming.app != null) coming.app.loader = loader;
        return;
      }
      if (!asked && newest != null && newest.loader == null) {
        newest.loader = loader;
        n.app = newest;
        n.url = newest.address;
        n.allowed = true;
        coming = n;
        emit(Mac.EV_STARTED, id, 0, newest.token, 0, n.url);
        return;
      }
      pageWent = System.nanoTime();
      if (held(to) && !type.startsWith("history") && !type.equals("reload")) return;  // paused() has it next, and keeps it from going
      boolean mine = asked;
      asked = false;
      n.url = here(to);
      int touch = mine ? askedByTouch : 0;
      // With a load of the app's on its way the page there was goes nowhere by itself, only by a touch.
      if (newest != null && (there == null || there.app != newest) && touch == 0 && newest.loader == null) {
        n.old = true;
        return;
      }
      if (!held(to) && !scheme(to).equals("about") && !scheme(to).equals("blob") && !scheme(to).equals("data")) {  // Chromium gives it up
        wants(to, false, touch, mine ? askedMethod : "GET");
        askedMethod = "GET";
        return;
      }
      n.unsaid = new ArrayList<>();
      if (!n.old) {
        n.unsaid.add(new Event(Mac.EV_STARTED, id, next, 0, 0, new String[] {n.url}, null));  // `next`: its decision, see ask
        pending = n;
      }
      ask(n, Mac.GOES_MAIN | touch | (type.startsWith("history") ? Mac.GOES_HISTORY : 0), mine ? askedMethod : "GET");
      askedMethod = "GET";
    }

    private Nav pending;  // the page's last, by its loader, whether Java has answered or not

    private void paused(JSONObject p) {
      String request = p.optString("requestId"), loader = p.optString("networkId");
      JSONObject r = p.optJSONObject("request");
      String to = r == null ? "" : r.optString("url") + r.optString("urlFragment");
      if (p.optString("resourceType").equals("Document")) {
        if (!p.optString("frameId").equals(target)) {
          if (ownFile(to)) {
            proceed(request + " ", to);
            return;
          }
          frames.put(next, request + " " + to);
          emit(Mac.EV_POLICY, id, next++, byTouch(), 0, here(to), r == null ? "GET" : r.optString("method", "GET"));
          return;
        }
        Nav n = coming != null && loader.equals(coming.loader) ? coming : pending != null && loader.equals(pending.loader) ? pending : null;
        if (n == null || n.old && !n.allowed) {
          refuse(request);
          if (n == null) wants(to, replaces, asked ? askedByTouch : 0, r == null ? "GET" : r.optString("method", "GET"));
          replaces = asked = false;
          return;
        }
        n.request = request;
        if (n.allowed) {
          n.request = null;
          serve(n, request);
        }
        return;
      }
      if (Mac.TEST_PAGES && to.startsWith(TEST[0][1] + "crash")) {
        send("Page.crash", null, null);
        return;
      }
      if (ownFile(to) || !held(to)) {
        proceed(request + " ", to);
        return;
      }
      send("Fetch.failRequest", json("requestId", request, "errorReason", "InternetDisconnected"), null);
      if (!to.endsWith("/favicon.ico")) emit(Mac.EV_BLOCKED, id, 0, 0, 0, to);
    }

    private void committed(String loader, String at) {
      Nav n = coming != null && loader.equals(coming.loader) ? coming : pending != null && loader.equals(pending.loader) ? pending : null;
      if (n == null) {  // a reload of what there was, say
        n = new Nav();
        n.loader = loader;
        n.old = coming != null;
      }
      if (n.app != null && n.app != newest) n.old = true;
      n.url = n.app != null && !n.redirected ? n.app.address : here(at);
      url = n.url;
      if (coming == n) coming = null;
      pending = null;
      there = n;
      composed = "";
      blank = false;
      looked();
      bridged.setLength(0);
      if (openWidth > 0 || openHeight) layout();
      if (n.old) {
        late = new String[] {n.url, String.valueOf(n.of()), n.app != null ? "1" : "0"};
      } else {
        late = null;
        say(n, Mac.EV_COMMITTED, n.app != null ? 1 : 0, 0, 0, n.url);
        say(n, Mac.EV_STATE, 10, 0, 0, "");
      }
      if (n.app != null && n.app.writes()) write(n.app);
      changed();
    }

    /** The text of a load at about:blank into the document there, after the scripts every page starts with. */
    private void write(Load l) {
      l.written = false;
      evaluate("document.open();" + WATCH_FIRST + PageScripts.WATCH + ";0", true, false, a ->
          evaluate("(function(){" + PageScripts.PAGE + PAGE_TOO + "})();" + (l.script == null ? "" : l.script) + ";0", false, false, b -> {
            if (there == null || there.app != l) return;
            l.written = true;
            String html = new String(l.text, StandardCharsets.UTF_8);
            if (!l.mime.contains("html") && !l.mime.contains("xml")) html = "<pre>" + html.replace("&", "&amp;").replace("<", "&lt;") + "</pre>";
            evaluate("document.write(" + quoted(html) + ");document.close();0", false, false, c -> {});
          }));
    }

    private void loaded() {
      Nav n = there;
      if (n == null || n.loaded || n.app != null && n.app.writes() && !n.app.written) return;
      n.loaded = true;
      if (n.old) return;
      facts((t, w, h) -> {
        if (there != n || n.old || n.app != null && n.app != newest) return;  // stopped or replaced meanwhile
        contentWidth = w;
        contentHeight = h;
        say(n, Mac.EV_FINISHED, w, h, 0, url, t);
        force = true;
        changed();
      });
    }

    /** Nothing loads any more: if no page came of it, or not all of it, that was its end. */
    private void stopped() {
      if (coming != null) {
        if (!coming.ready || coming.loader == null || coming.app != null || !coming.allowed || coming.old || coming.request != null) return;  // Page.navigate's answer says it
        Nav n = coming;
        coming = null;
        failed(null, -999, n.of(), true, n.url, "NSURLErrorDomain", "net::ERR_ABORTED");
        return;
      }
      Nav n = there;
      if (n == null || n.loaded || n.old || n.app != null && n.app.writes()) return;
      n.loaded = true;
      evaluate("!document.body", true, false, r -> blank |= there == n && Boolean.TRUE.equals(r.value()));
      failed(n, -999, n.of(), false, n.url, "NSURLErrorDomain", "net::ERR_ABORTED");
    }

    // -------------------------------------------------------------- dialogs, one of which is the bridge

    private void dialog(JSONObject p) {
      String message = p.optString("message"), type = p.optString("type");
      if (!message.startsWith(Mac.BRIDGE)) {
        if (!type.equals("beforeunload")) emit(Mac.EV_DIALOG, id, 0, 0, 0, type);
        send("Page.handleJavaScriptDialog", json("accept", type.equals("beforeunload")), null);
        return;
      }
      String said = message.substring(Mac.BRIDGE.length());
      if (said.startsWith("+")) {
        bridged.append(said, 1, said.length());
        dialog("+");
        return;
      }
      long call = next++;
      bridgeCall = call;
      calls.put(call, this);
      emit(Mac.EV_BRIDGE, id, call, 0, 0, bridged + said);
      bridged.setLength(0);
    }

    void dialog(String answer) {
      JSONObject p = json("accept", answer != null);
      if (answer != null) Browser.put(p, "promptText", answer);
      send("Page.handleJavaScriptDialog", p, null);
    }

    private void goes(String message) {
      try {
        JSONObject m = new JSONObject(message);
        switch (m.getString("k")) {
          case "goes" -> {
            asked = false;
            wants(m.getString("url"), m.optBoolean("replace"), byTouch(), "GET");
          }
          case "gopast" -> send("Page.navigate", json("url", m.getString("url")), null);
          case "going" -> replaces = m.optBoolean("replace");
          default -> stops();
        }
      } catch (org.json.JSONException e) {
        // not WATCH_FIRST's
      }
    }

    private void heard(String message) {
      if (message.startsWith("{\"k\":\"title\"")) {
        titled();
        return;
      }
      if (message.startsWith("{\"k\":\"go")) {
        goes(message);
        return;
      }
      if (!message.startsWith("{\"k\":\"copied\"")) {
        emit(Mac.EV_PAGE, id, 0, 0, 0, message);
        return;
      }
      try {
        copied = new JSONObject(message).getString("text");
      } catch (org.json.JSONException e) {
        return;
      }
      copies++;
      emit(Mac.EV_COPIED, id, 0, 0, 0, copied);
    }

    // -------------------------------------------------------------- input

    /** One after another, in the order Java sent them; `go` answers once. */
    void input(long token, Consumer<Consumer<String>> go) {
      inputs.add(() -> {
        boolean[] answered = {false};
        go.accept(answer -> {
          if (gone || answered[0]) return;
          answered[0] = true;
          inputRunning = false;
          emit(Mac.EV_INPUT, id, token, inputs.isEmpty() ? ++inputDone : 0, 0, answer);
          changed();
          nextInput();
        });
      });
      nextInput();
    }

    private void nextInput() {
      if (inputRunning || inputs.isEmpty()) return;
      inputRunning = true;
      inputs.poll().run();
    }

    /** Once Java has heard which field has the focus since: webview.m's afterPage. */
    void reported(String how, Runnable then) {
      evaluate("window.apksimReport&&apksimReport(" + how + ");0", true, false, r -> then.run());
    }

    void click(float x, float y, Runnable then) {
      if (looking != 0 && density != browser.density) {  // see Browser.density
        afterLook.add(() -> click(x, y, then));
        return;
      }
      touchedAt = System.nanoTime();
      mouse("mouseMoved", x, y, null);
      mouse("mousePressed", x, y, null);
      mouse("mouseReleased", x, y, a -> reported("true", then));
    }

    private void mouse(String type, float x, float y, Browser.Then then) {
      boolean moved = type.equals("mouseMoved");
      send("Input.dispatchMouseEvent", json("type", type, "x", (double) x, "y", (double) y, "button", moved ? "none" : "left",
          "buttons", type.equals("mousePressed") ? 1 : 0, "clickCount", moved ? 0 : 1), then);
    }

    void text(int what, String text, int start, int length, Runnable then) {
      if (what == SimWebView.KEEP) {
        if (composed.isEmpty()) then.run();
        else send("Input.insertText", json("text", composed), a -> then.run());
        composed = "";
        return;
      }
      // One by one: the browser hands text to the page past the scripts that wait there.
      composing("keydown", () -> {
        Browser.Then after = a -> composing("keyup", then);
        if (what == SimWebView.INSERT) {
          composed = "";
          send("Input.insertText", json("text", text), after);
          return;
        }
        composed = text;
        JSONObject p = json("text", text, "selectionStart", text.length(), "selectionEnd", text.length());
        if (start >= 0) {
          Browser.put(p, "replacementStart", start);
          Browser.put(p, "replacementEnd", start + length);
        }
        send("Input.imeSetComposition", p, after);
      });
    }

    private void composing(String type, Runnable then) {
      evaluate("window." + PageScripts.KEY + "&&" + PageScripts.KEY + ".composing('" + type + "');0", false, false, r -> then.run());
    }

    void command(String name, String clip, Runnable then) {
      evaluate("apksimDo(" + quoted(name) + "," + (clip == null ? "null" : quoted(clip)) + ")", true, gesture(true), r -> {
        if (r.text().equals("insert") && clip != null && !clip.isEmpty()) send("Input.insertText", json("text", clip), null);
        reported("", then);
      });
    }

    /** `then` hears whether the page had no use for it. */
    void key(boolean down, int code, String types, int modifiers, boolean repeat, Consumer<Boolean> then) {
      Keys.Key k = Keys.of(code, types);
      int m = Keys.modifiers(modifiers);
      boolean types1 = down && !k.text().isEmpty() && (m & (Keys.CTRL | Keys.META)) == 0 && (m & Keys.ALT) == 0;
      JSONObject p = json("type", down ? types1 ? "keyDown" : "rawKeyDown" : "keyUp", "modifiers", m, "key", k.key(), "code", k.code(),
          "windowsVirtualKeyCode", k.number(), "autoRepeat", repeat, "isKeypad", k.pad(), "location", k.location());
      if (types1) {
        Browser.put(p, "text", k.text());
        Browser.put(p, "unmodifiedText", k.text());
      }
      touchedAt = System.nanoTime();
      if (!down) {
        send("Input.dispatchKeyEvent", p, a -> evaluate("window.apksimKeyUp?apksimKeyUp():''", true, false, r -> then.accept(r.text().equals("left"))));
        return;
      }
      evaluate("window.apksimKey&&apksimKey(true);0", true, false, x -> {});
      send("Input.dispatchKeyEvent", p, a -> evaluate("window.apksimKey?apksimKey(false):''", true, false, r -> {
        String what = r.text();
        if (what.startsWith("out")) emit(Mac.EV_TAKE_FOCUS, id, what.equals("outBack") ? 1 : 0, 0, 0);
        then.accept(what.equals("left"));
      }));
    }

    void focus(boolean on) {
      send("Emulation.setFocusEmulationEnabled", json("enabled", on), null);
      focused = on;
      tellFocus();
      changed();
    }

    /** A page without a window of its own never loses the browser's focus: PAGE_TOO says so to the page. */
    private void tellFocus() {
      evaluate("document.dispatchEvent(new CustomEvent('" + PageScripts.KEY + "-focus',{detail:" + focused + "}));0", true, false, r -> {});
    }

    // -------------------------------------------------------------- the picture

    /** The page may look different: webview.m's rule for when to look at it. */
    void changed() {
      changedAt = System.nanoTime();
      armed = false;
      schedule();
    }

    private void schedule() {
      if (gone || !shown || armed) return;
      armed = true;
      long still = (System.nanoTime() - changedAt) / 1_000_000, mine = ++turn;
      after(still < 600 ? 16 : still < 5000 ? 250 : 1000, () -> {
        if (gone || turn != mine) return;
        armed = false;
        look();
      });
    }

    /** No look is on its way any more: what waited for that goes on. */
    private void looked() {
      looking = 0;
      List<Runnable> now = new ArrayList<>(afterLook);
      afterLook.clear();
      now.forEach(Runnable::run);
    }

    private void look() {
      if (!shown) return;
      if (looking != 0 || inputRunning || frameOut || width < 1 || height < 1) {
        schedule();
        return;
      }
      boolean forced = force;
      force = false;
      int w = width, h = height;
      long input = inputDone;
      if (blank) {
        picture(NOTHING, w, h, forced, input);
        schedule();
        return;
      }
      long mine = looking = ++looks;
      if (openWidth > 0 || openHeight && !tall) {  // laid out for another size than the view's
        send("Page.getLayoutMetrics", null, at -> {
          if (looking != mine) return;
          JSONObject seen = at.result().optJSONObject("cssVisualViewport");
          boolean scrolls = seen != null && (!openHeight || tall);  // without a height of its own the page is all in the view
          shoot(mine, w, h, json("x", seen == null ? 0 : seen.optDouble("pageX", 0), "y", scrolls ? seen.optDouble("pageY", 0) : 0,
              "width", css(w), "height", css(h), "scale", 1), forced, input);
        });
      } else {
        shoot(mine, w, h, null, forced, input);
      }
      // Chromium forgets one that another document or size comes in between, and a page whose script waits for Java cannot be drawn.
      after(3000, () -> {
        if (looking != mine) return;
        looked();
        force |= forced;
        schedule();
      });
    }

    /** `clip`: what of the document, where that is not the page's own window. */
    private void shoot(long mine, int w, int h, JSONObject clip, boolean forced, long input) {
      JSONObject p = json("format", "png", "optimizeForSpeed", true);
      if (clip != null) {
        Browser.put(p, "captureBeyondViewport", true);
        Browser.put(p, "clip", clip);
      }
      send("Page.captureScreenshot", p, true, a -> {
        if (looking != mine) return;
        looked();
        if (a.data() != null && w == width && h == height) picture(a.data(), w, h, forced, input);
        else if (forced) force = true;
        schedule();
      });
    }

    private void picture(byte[] png, int w, int h, boolean forced, long input) {
      boolean same = Arrays.equals(png, last);
      if (same && !forced) {
        if (input != inputShown) emit(Mac.EV_SAME, id, input, 0, 0);
        inputShown = input;
        return;
      }
      inputShown = input;
      last = png;
      frameOut = true;
      events.add(new Event(Mac.EV_FRAME, id, w, h, input, new String[0], spare -> decode(png, spare, w, h)));
      long mine = ++frame;
      after(1000, () -> {
        if (!gone && frame == mine) emit(Mac.EV_STILL, id, 0, 0, 0);
      });
      if (same) return;
      changedAt = System.nanoTime();
      measure();
    }
  }

  /** A transparent pixel. */
  private static final byte[] NOTHING = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGNgAAIAAAUAAXpeqz8AAAAASUVORK5CYII=");

  /** Into a bitmap of the view's size: a page is a whole number of CSS pixels wide, so its picture may be a few pixels larger. */
  private static Bitmap decode(byte[] png, Bitmap spare, int w, int h) {
    BitmapFactory.Options o = new BitmapFactory.Options();
    o.inMutable = true;
    o.inScaled = false;
    Bitmap b = BitmapFactory.decodeByteArray(png, 0, png.length, o);
    if (b == null || b.getWidth() == w && b.getHeight() == h) return b;
    Bitmap to = spare != null ? spare : Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
    to.eraseColor(0);
    new android.graphics.Canvas(to).drawBitmap(b, 0, 0, null);
    b.recycle();
    return to;
  }

  // ---------------------------------------------------------------- scripts of its own

  /**
   * After PageScripts.PAGE, beside the page's own scripts: what a page writes to the clipboard by itself is the simulated device's. And
   * without what could reach the network past the proxy, or runs apart from the page (webview.m, offFeatures).
   */
  private static final String PAGE_TOO = """
      ;for (const k of ['RTCPeerConnection', 'webkitRTCPeerConnection', 'WebTransport', 'SharedWorker']) delete window[k];
      ;(function(KEY) {
        const D = document, has = Document.prototype.hasFocus;
        let there = true, e = null;
        const own = {hasFocus() { return there && has.call(this); }}.hasFocus;
        Object.defineProperty(Document.prototype, 'hasFocus', {value: own, writable: true, enumerable: true, configurable: true});
        // What a browser tells a page whose window loses the focus, and has it again: its element keeps its place.
        D.addEventListener(KEY + '-focus', x => {
          x.stopImmediatePropagation();
          if (x.detail === there) return;
          const say = (to, type, bubbles) => to.dispatchEvent(new FocusEvent(type, {bubbles, composed: to !== window}));
          if (!x.detail) {
            e = D.activeElement;
            there = false;
            if (e && e !== D.body) { say(e, 'blur'); say(e, 'focusout', true); }
            say(window, 'blur');
          } else {
            there = true;
            say(window, 'focus');
            if (e && e !== D.body && e === D.activeElement) { say(e, 'focus'); say(e, 'focusin', true); }
          }
        });
      })('@KEY@');
      ;(function(KEY) {
        const real = window.stop, D = document;
        window.stop = {stop() { real.call(window); D.dispatchEvent(new CustomEvent(KEY + '-stop')); }}.stop;
      })('@KEY@');
      ;(function(KEY) {
        if (!window.Clipboard) return;
        const D = document;
        // Chromium's rule: the page has just been touched. Its own lets no page write where there is nobody to ask (chrome-headless-shell).
        const own = {writeText(text) {
          text = String(text);
          if (!navigator.userActivation.isActive) return Promise.reject(new DOMException('Write permission denied.', 'NotAllowedError'));
          D.dispatchEvent(new CustomEvent(KEY + '-copied', {detail: text}));
          return Promise.resolve();
        }}.writeText;
        Object.defineProperty(Clipboard.prototype, 'writeText', {value: own, writable: true, enumerable: true, configurable: true});
      })('@KEY@');
      """.replace("@KEY@", PageScripts.KEY);

  /**
   * Before PageScripts.WATCH, in its world: WebKit's message handler, on Chromium's binding; what a key came to, which WebKit says
   * and Chromium does not (apksimKey(true) before it, apksimKey(false) after: "left" for one the page had no use for, "out" or
   * "outBack" for a Tab past the page's last element or its first); the editing commands; and what is copied.
   */
  private static final String WATCH_FIRST = """
      ;(function(KEY) {
        const post = m => { try { @POST@(m); } catch (e) {} };
        window.webkit = {messageHandlers: {apksim: {postMessage: post}}};
        const inner = () => {  // the frame that has the focus, as far as a script may see it
          let w = window;
          for (;;) {
            const e = w.document.activeElement;
            let c = null;
            try { c = e && (e.localName === 'iframe' || e.localName === 'frame') && e.contentWindow.apksimState ? e.contentWindow : null; } catch (x) {}
            if (!c) return w;
            w = c;
          }
        };
        const active = () => {
          let e = document.activeElement;
          while (e && e.shadowRoot && e.shadowRoot.activeElement) e = e.shadowRoot.activeElement;
          return e;
        };
        let key = null, shortcut = false;
        addEventListener('keydown', e => {
          key = e;
          shortcut = e.isTrusted && !e.defaultPrevented && (e.ctrlKey || e.metaKey) && !e.altKey && /^[acvxyz]$/i.test(e.key);
          if (shortcut) e.preventDefault();  // apksimDo does it: the browser's clipboard is not the device's
        });
        addEventListener('keyup', e => { key = e; });
        const typing = e => !!e && (e.isContentEditable || e.localName === 'textarea' ||
          e.localName === 'input' && !/^(button|checkbox|color|file|hidden|image|radio|range|reset|submit)$/.test(e.type));
        window.apksimState = () => {
          const e = active(), s = getSelection();
          let at = '';
          try { at = e.selectionStart + ':' + e.selectionEnd; } catch (x) {}
          let scroll = scrollX + ':' + scrollY;
          for (let n = e; n; n = n.parentElement) scroll += ':' + n.scrollLeft + ':' + n.scrollTop;
          return {e, w: window, v: [e && 'value' in e ? e.value : '', e && e.checked, at, scroll, s.anchorNode, s.anchorOffset, s.focusNode, s.focusOffset]};
        };
        window.apksimPressed = () => ({key, shortcut, typing: typing(active()), at: active()});
        let was = null;
        window.apksimKey = before => {
          const w = inner();
          if (before) {
            const k = w.apksimState();
            was = k;
            return '';
          }
          const now = w.apksimState(), old = was, p = (old ? old.w : w).apksimPressed();
          was = null;
          const e = p.key;
          if (!e || !old) return '';
          if (e.defaultPrevented && !p.shortcut) return '';
          if (p.shortcut) return 'left';
          const root = n => !n || n.localName === 'body' || n.localName === 'html';
          if (e.key === 'Tab' && !e.ctrlKey && !e.altKey) {
            if (root(now.e) || !document.hasFocus()) return e.shiftKey ? 'outBack' : 'out';
            return '';
          }
          if (now.w !== old.w || now.e !== old.e || now.v.some((v, i) => v !== old.v[i])) return '';
          if (/^(Shift|Control|Alt|Meta|CapsLock)$/.test(e.key)) return 'left';
          if (p.typing && !e.ctrlKey && !e.metaKey && !e.altKey && (e.key.length === 1 || e.key === 'Enter' || e.key === 'Backspace' || e.key === 'Delete')) return '';
          if ((e.key === 'Enter' || e.key === ' ') && p.at && p.at.matches('a[href],button,summary,select,input')) return '';
          return 'left';
        };
        window.apksimKeyUp = () => {
          const e = inner().apksimPressed().key, t = inner().apksimPressed();
          return !e || e.defaultPrevented || t.typing && e.key.length === 1 ? '' : 'left';
        };
        window.apksimDo = (name, clip) => {
          const w = inner();
          if (w !== window) return w.apksimDo(name, clip);
          if (name !== 'Paste') return document.execCommand(name), '';
          const e = active() || document.body, d = new DataTransfer();
          d.setData('text/plain', clip || '');
          const go = e.dispatchEvent(new ClipboardEvent('paste', {clipboardData: d, bubbles: true, cancelable: true, composed: true}));
          return go && typing(e) ? 'insert' : '';
        };
        const copied = text => { if (text) post(JSON.stringify({k: 'copied', text})); };
        for (const type of ['copy', 'cut']) addEventListener(type, e => {
          if (e.defaultPrevented) return copied(e.clipboardData.getData('text/plain'));
          const f = active();
          copied(typing(f) && 'value' in f ? f.type === 'password' ? '' : f.value.slice(f.selectionStart, f.selectionEnd) : String(getSelection()));
        });
        if (window === window.top) {
          const seen = new MutationObserver(() => look());
          let said = '';
          const look = () => {
            seen.disconnect();
            const h = document.head, t = h && h.querySelector('title');
            if (h) seen.observe(h, {childList: true});
            if (t) seen.observe(t, {childList: true, characterData: true, subtree: true});
            if (document.title !== said) {
              said = document.title;
              post(JSON.stringify({k: 'title'}));
            }
          };
          if (document.readyState === 'loading') addEventListener('DOMContentLoaded', look);
          look();
        }
        document.addEventListener(KEY + '-copied', e => copied(e.detail));
        if (window !== window.top || !window.navigation) return;
        // Chromium lets no page at a data: address go to any, so not to a place in itself either: the browser may.
        if (location.protocol === 'data:') addEventListener('click', e => {
          const a = e.composedPath().find(n => n.localName === 'a' && n.hasAttribute('href'));
          if (!e.defaultPrevented && a && a.getAttribute('href').startsWith('#')) post(JSON.stringify({k: 'gopast', url: location.href.replace(/#.*/, '') + a.getAttribute('href')}));
        });
        // Where the page wants to go. What it could answer itself (NavigateEvent.intercept) is left to it, and to Fetch if it does not;
        // so are forms, back and forward, and reloading.
        let pass = null;
        window.apksimGo = (url, replace) => { pass = url; if (replace) location.replace(url); else location.href = url; pass = null; };
        navigation.addEventListener('navigate', e => {
          if (pass !== null || e.hashChange || e.formData || e.downloadRequest !== null || !e.cancelable || e.destination.sameDocument) return;
          if (e.navigationType !== 'push' && e.navigationType !== 'replace') return;
          const replace = e.navigationType === 'replace';
          if (e.canIntercept) return post(JSON.stringify({k: 'going', replace}));
          e.preventDefault();
          post(JSON.stringify({k: 'goes', url: e.destination.url, replace}));
        });
        document.addEventListener(KEY + '-stop', () => post(JSON.stringify({k: 'gone'})));
      })('@KEY@');
      """.replace("@KEY@", PageScripts.KEY).replace("@POST@", POST);
}
