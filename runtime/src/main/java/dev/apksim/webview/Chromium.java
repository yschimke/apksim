package dev.apksim.webview;

import static dev.apksim.webview.Browser.json;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import apksim.relocated.com.google.common.net.InternetDomainName;
import dev.apksim.ShadowSimCookieManager;
import dev.apksim.ShadowSimCookieManager.Cookie;
import dev.apksim.net.PageProxy;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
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
  private final Map<String, Scout> scouts = new HashMap<>();
  private final ArrayDeque<Scout> idleScouts = new ArrayDeque<>();
  private long next = 1, idle;
  private boolean webOpen;                 // pages have the web
  private List<Runnable> waiting;          // what is asked of pages while it opens
  private final Jar jar = new Jar();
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
      browser = new Browser(binary, density, profile, way(), this::run, this::event, this::ended);
      jar.into(browser);
      if (webOpen && waiting == null) {
        waiting = new ArrayList<>();
        hello(this::goOn);
      }
    }
    return browser;
  }

  private static Browser.Way way() {
    try {
      PageProxy p = Mac.startProxy(true);
      byte[] key = java.security.MessageDigest.getInstance("SHA-256").digest(p.leafKey().getEncoded());
      return new Browser.Way(p.port(), Base64.getEncoder().encodeToString(key));
    } catch (IOException | java.security.GeneralSecurityException e) {
      System.err.println("[apksim] webview: pages have no network: " + e);
      return Browser.Way.NONE;
    }
  }

  /** The proxy's password, which only a request that comes through Fetch is asked for: so that sockets and workers have it from the start. */
  private void hello(Runnable then) {
    boolean[] done = {false};
    Runnable once = () -> {
      if (!done[0]) then.run();
      done[0] = true;
    };
    after(3000, once);
    scout().hello(once);
  }

  private void credentials(String session, JSONObject p) {
    JSONObject challenge = p.optJSONObject("authChallenge");
    PageProxy proxy = Mac.proxy;
    boolean ours = webOpen && proxy != null && challenge != null && challenge.optString("source").equals("Proxy");
    browser.send(session, "Fetch.continueWithAuth", json("requestId", p.optString("requestId"), "authChallengeResponse",
        ours ? json("response", "ProvideCredentials", "username", proxy.user(), "password", proxy.password()) : json("response", "CancelAuth")), null);
  }

  /** The browser ended by itself: every page with it. */
  private void ended() {
    if (browser == null) return;
    forgetScouts();
    jar.lost = true;
    String said = browser.said();
    browser.close();
    browser = null;
    for (Page p : new ArrayList<>(pages.values())) {
      p.forget();
      emit(Mac.EV_CRASHED, p.id, p.session.isEmpty() ? 1 : 0, 0, 0, binary + " ended" + (said.isEmpty() ? "" : ": " + said));
    }
  }

  private void event(String session, String method, JSONObject params) {
    if (session.isEmpty()) {
      JSONObject info = params.optJSONObject("targetInfo");
      Page p = info == null ? null : targets.get(info.optString("targetId"));
      if (p != null && method.equals("Target.targetInfoChanged")) p.titled();
      return;
    }
    if (method.equals("Fetch.authRequired") && browser != null) {
      credentials(session, params);
      return;
    }
    if (method.equals("Network.responseReceivedExtraInfo")) {
      jar.answered(params);
      return;
    }
    Scout s = scouts.get(session);
    if (s != null) s.event(method, params);
    Page p = sessions.get(session);
    if (p != null) p.event(method, params);
  }

  private Scout scout() {
    Scout s = idleScouts.poll();
    return s != null ? s : new Scout();
  }

  private void forgetScouts() {
    scouts.clear();
    idleScouts.clear();
  }

  private void closeBrowser() {
    forgetScouts();
    browser.close();
    browser = null;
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
      Runnable r = () -> {
        Page p = pages.get(id);
        if (p != null) p.ready(() -> then.accept(p));
      };
      if (waiting != null) waiting.add(r);
      else r.run();
    });
  }

  @Override public void opening() {
    run(() -> waiting = new ArrayList<>());
  }

  @Override public void open(PageProxy proxy, boolean internet, String why) {
    run(() -> {
      webOpen = why == null;
      if (why != null) System.err.println("[apksim] webview: pages have no network: " + why);
      if (webOpen && browser != null) hello(this::goOn);
      else goOn();
    });
  }

  /** What has been asked for since pages had to wait for the web. */
  private void goOn() {
    List<Runnable> now = waiting;
    waiting = null;
    if (now != null) now.forEach(Chromium::guarded);
  }

  @Override public void reset() {
    run(() -> {
      jar.clear();
      if (browser != null) closeBrowser();
      if (profile != null) deleted(profile);
      profile = null;
    });
  }

  private static void deleted(java.nio.file.Path folder) {
    try (java.util.stream.Stream<java.nio.file.Path> all = java.nio.file.Files.walk(folder)) {
      all.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
    } catch (IOException | java.io.UncheckedIOException e) {
      // it is in the run's scratch folder, which goes too
    }
  }

  @Override public ShadowSimCookieManager.Pages cookies() {
    return jar;
  }

  @Override public void create(long id, int width, int height, int openWidth, boolean openHeight, float density, String userAgent, boolean dark,
      java.util.Set<String> handled, long before) {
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
        jar.from(browser, () -> {
          if (idle == now && browser != null) closeBrowser();
        });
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

  @Override public void load(long id, long token, byte[] data, String mime, String base, String userAgent, String script, boolean javaScript, boolean dark, long form,
      long item, boolean anew, String[] headers, String encoding) {
    with(id, p -> {
      p.userAgent = userAgent;
      p.dark = dark;
      Load l = new Load(token, base == null ? null : data, mime, base != null ? base : data == null ? p.url : spelled(new String(data, StandardCharsets.UTF_8)), script, javaScript);
      l.anew = anew;
      l.item = item;
      l.post = p.forms.get(form);
      l.lacks = data != null && form != 0 && l.post == null;
      if (data != null) l.with = headers == null || headers.length == 0 ? null : headers;
      else if (p.there != null) l.with = p.there.with;
      p.load(l);
    });
  }

  @Override public void post(long id, long form, byte[] url, byte[] body) {
    with(id, p -> p.posts(form, new Posted(body, "application/x-www-form-urlencoded", "")));
  }

  @Override public void clearHistory(long id) {
    with(id, p -> p.send("Page.resetNavigationHistory", null, null));
  }

  @Override public void stop(long id, long token, boolean say) {
    with(id, p -> p.stop(token, say));
  }

  @Override public void decide(long id, long decision, boolean allow) {
    with(id, p -> p.decide(decision, allow));
  }

  @Override public void evaluate(long id, String script, long callback, boolean watch) {
    with(id, p -> {
      if (watch) {  // it changes nothing: no picture is due for it
        p.evaluate(script, true, false, r -> p.emit(Mac.EV_EVAL, id, callback, 0, 0, r.json()));
        return;
      }
      p.appScripts++;
      p.evaluate(script, false, false, r -> {
        p.appScripts--;
        p.changed();
        if (callback != 0) p.emit(Mac.EV_EVAL, id, callback, 0, 0, r.json());
        if (p.newest == null) p.titled();  // the browser's own first page has no WATCH_FIRST
      });
    });
  }

  /** What Java has for a request that Chromium holds (EV_TASK, EV_INTERCEPT), as it comes: Fetch takes it whole. */
  private static final class Task {
    final Page page;
    final BiConsumer<Integer, Reply> then;  // `failed`, or 0 and the answer
    final Body body = new Body();
    final JSONArray headers = new JSONArray();
    int status;

    Task(Page page, BiConsumer<Integer, Reply> then) {
      this.page = page;
      this.then = then;
    }
  }

  private final Map<Long, Task> tasks = new ConcurrentHashMap<>();

  @Override public void ask(long id) {
    with(id, p -> p.intercepts = true);
  }

  @Override public boolean taskResponse(long key, String type, long length, String part) {
    return taskAnswer(key, part == null ? 200 : 206, part == null ? new String[] {"Content-Type", type, "Accept-Ranges", "bytes"}
        : new String[] {"Content-Type", type, "Accept-Ranges", "bytes", "Content-Range", part});
  }

  /** Without what is the connection's business: the body comes whole. Only CookieManager sets an app's cookies. */
  @Override public boolean taskAnswer(long key, int status, String[] headers) {
    Task t = tasks.get(key);
    if (t == null) return false;
    t.status = status;
    for (int i = 0; i + 1 < headers.length; i += 2) {
      if (!headers[i].matches("(?i)content-length|transfer-encoding|content-encoding|set-cookie")) t.headers.put(json("name", headers[i], "value", headers[i + 1]));
    }
    return true;
  }

  @Override public boolean taskData(long key, byte[] data, int length) {
    Task t = tasks.get(key);
    if (t == null) return false;
    t.body.add(data, length);
    return true;
  }

  @Override public void taskEnd(long key, int failed) {
    run(() -> {
      Task t = tasks.remove(key);
      if (t != null && !t.page.gone) t.then.accept(failed, failed != 0 ? null : new Reply(t.status, t.headers, t.body));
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
    with(id, p -> p.input(token, !watch, done -> {
      // A click in the accessibility tree is a gesture of its own, independent of the last swipe.
      if (!touch || watch) {
        p.evaluate(script, watch, p.gesture(touch), r -> done.accept(r.text()));
        return;
      }
      // As webview.m: a swipe's end is no touch to the page once the page scrolls by it.
      p.evaluate("window." + PageScripts.KEY + "?" + PageScripts.KEY + ".own():''", watch, false,
          own -> p.evaluate(script, watch, p.gesture(own.text().equals("true")), r -> done.accept(r.text())));
    }));
  }

  @Override public void tap(long id, long token, String script, float x, float y) {
    with(id, p -> p.input(token, true, done -> p.evaluate(script, false, p.gesture(true), r -> {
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

  /** Chromium hands an address of content: to the desktop and loads no page of it, so a page there has a file's. */
  private static final String CONTENT = "file:///.apksim-content/";

  private static String there(String address) {
    if (address.regionMatches(true, 0, "content://", 0, 10)) return CONTENT + address.substring(10);
    if (Mac.TEST_PAGES) for (String[] t : TEST) if (address.startsWith(t[0])) return t[1] + address.substring(t[0].length());
    return address;
  }

  private static String here(String url) {
    if (url.startsWith(CONTENT)) return "content://" + url.substring(CONTENT.length());
    if (Mac.TEST_PAGES) for (String[] t : TEST) if (url.startsWith(t[1])) return t[0] + url.substring(t[1].length());
    return url;
  }

  /** A web address with the two slashes that a browser reads into https:host, https:/host and https:\\host. */
  private static String spelled(String url) {
    return url.replaceFirst("^(?i)(https?):[/\\\\]*", "$1://");
  }

  private static String withoutPlace(String url) {
    int hash = url.indexOf('#');
    return hash < 0 ? url : url.substring(0, hash);
  }

  private static String scheme(String url) {
    int colon = url.indexOf(':');
    return colon < 0 ? "" : url.substring(0, colon).toLowerCase(Locale.ROOT);
  }

  private static boolean web(String url) {
    return url.regionMatches(true, 0, "http://", 0, 7) || url.regionMatches(true, 0, "https://", 0, 8);
  }

  /** What Chromium asks Fetch about, and so holds until it is answered. */
  private static boolean held(String url) {
    return switch (scheme(url)) {
      case "http", "https", "file" -> true;
      default -> false;
    };
  }

  private static String header(JSONObject request, String name) {
    JSONObject h = request == null ? null : request.optJSONObject("headers");
    if (h != null) for (Iterator<String> i = h.keys(); i.hasNext();) {
      String k = i.next();
      if (k.equalsIgnoreCase(name)) return h.optString(k);
    }
    return "";
  }

  /** Those of a request, without those `drop` names and with `add`: names and values each, or null. */
  private static JSONArray headers(JSONObject request, String[] drop, String[] add) {
    JSONArray all = new JSONArray();
    JSONObject h = request.optJSONObject("headers");
    if (h != null) for (Iterator<String> i = h.keys(); i.hasNext();) {
      String k = i.next();
      boolean stays = true;
      for (int n = 0; drop != null && n < drop.length; n += 2) stays &= !drop[n].equalsIgnoreCase(k);
      if (stays) all.put(json("name", k, "value", h.optString(k)));
    }
    for (int n = 0; add != null && n + 1 < add.length; n += 2) all.put(json("name", add[n], "value", add[n + 1]));
    return all;
  }

  /** Whether one owner has both: headers the app gave go to no other. */
  private static boolean sameSite(String a, String b) {
    String one = site(a), other = site(b);
    return !one.isEmpty() && one.equals(other);
  }

  /** "example.co.uk" of https://www.example.co.uk/, or all of an IP address. */
  private static String site(String url) {
    String host = android.net.Uri.parse(url).getHost();
    if (host == null) return "";
    host = host.toLowerCase(Locale.ROOT);
    if (host.contains(":") || host.startsWith("[") || host.matches("[\\d.]+")) return host;
    try {
      InternetDomainName name = InternetDomainName.from(host);
      if (name.isUnderPublicSuffix()) return name.topPrivateDomain().toString();
      List<String> parts = name.parts();
      return name.isPublicSuffix() || parts.size() < 3 ? host : String.join(".", parts.subList(parts.size() - 2, parts.size()));
    } catch (IllegalArgumentException | IllegalStateException e) {
      return host;
    }
  }

  private static Posted posted(JSONObject r) {
    if (r == null || !r.optString("method").equals("POST")) return null;
    java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
    JSONArray parts = r.optJSONArray("postDataEntries");
    for (int i = 0; parts != null && i < parts.length(); i++) {
      String part = parts.optJSONObject(i) == null ? "" : parts.optJSONObject(i).optString("bytes");
      body.writeBytes(Base64.getDecoder().decode(part));
    }
    if (parts == null) body.writeBytes(r.optString("postData").getBytes(StandardCharsets.UTF_8));
    return new Posted(body.toByteArray(), header(r, "Content-Type"), header(r, "Origin"));
  }

  private static boolean local(String url) {
    return PageFiles.local(scheme(url));
  }

  /** Asked for by its address, and not from memory. */
  private static boolean fetched(String url) {
    return web(url) || local(url);
  }

  /** As Chromium says it of an app's own file. */
  private static String error(int failed) {
    return failed == PageFiles.DENIED ? "net::ERR_ACCESS_DENIED" : failed == PageFiles.NOT_FOUND ? "net::ERR_FILE_NOT_FOUND" : "net::ERR_FAILED";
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
    boolean anew;    // the page there is gone to the app: this is no move in it
    boolean placed;  // the '#' and what follows it is put back by a script
    boolean within;  // it is a move in the page there
    long item;       // of the browser's list, to go to; 0: none
    Posted post;
    boolean lacks;   // what is to be posted is not known any more
    String[] with;   // headers the app gave: names and values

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
    List<Event[]> unsaid;  // what came of it while Java has not answered yet (about:, which Chromium does not hold)
    String request;      // Chromium holds it at this one
    boolean replace;     // in the page's history
    boolean put;         // Java has the question
    Nav before;          // the page left that one, which Java had let go, for this one
    Reply reply;         // what Chromium gets at its address
    boolean ready;       // Chromium is told to go there
    boolean redirected;
    boolean allowed;
    boolean loaded;
    Scout scout;         // it is out for the document
    long task;           // what the app or a file has for it, before Chromium is sent there
    Runnable resume;     // what a redirect waits for
    Posted post;
    String referrer = "";
    boolean validate;    // the server is asked whether what is in the cache still holds
    boolean old;         // the app has asked for another since, and hears of that one
    boolean back;        // through the page's history, which Java has not been asked about yet
    int touch;
    boolean appAsked;            // whether it has an answer of its own
    boolean file;        // for the app's DownloadListener, not for the page
    String[] with;       // headers the app gave, for the site it gave them for; null once a redirect has left that
    JSONObject asks;     // the request that Chromium holds

    long of() {
      return app != null ? 0 : decision;
    }
  }

  /** null body: nothing is served, Chromium gets it itself (blob:, about:, data:). */
  private record Reply(int status, JSONArray headers, Body body) {
    static final Reply NONE = new Reply(0, null, null);

    static Reply of(String type, byte[] body) {
      return new Reply(200, new JSONArray().put(json("name", "Content-Type", "value", type)), Body.of(body));
    }
  }

  /** What a form sends. */
  private record Posted(byte[] body, String type, String origin) {}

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
    private final Map<Long, Posted> forms = new java.util.LinkedHashMap<>();  // what was posted, by Java's number for the decision on it
    private final Map<String, String[]> requests = new HashMap<>();  // those of parts, on their way: address, method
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
    private boolean asksPerson;  // and it is one of the page's own
    private boolean intercepts;  // the app may have an answer of its own for what is asked for
    private final Map<String, JSONObject> framesAsk = new HashMap<>();  // of the requests in `frames`: what they are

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
    private boolean standing;  // `looking` is no picture but stand()
    private boolean relayout;  // in afterLook: the page still has its old size

    Page(long id) {
      this.id = id;
    }

    // What Java is told, in order: {event}, or {null, event} for one that waits for where the page is in the browser's list.
    private final ArrayDeque<Event[]> tells = new ArrayDeque<>();

    private void emit(int type, long view, long a, long b, long c, String... strings) {
      tell(new Event[] {new Event(type, view, a, b, c, strings, null)});
    }

    private void tell(Event[] e) {
      tells.add(e);
      told();
    }

    private void told() {
      while (!tells.isEmpty() && tells.peek()[0] != null) events.add(tells.poll()[0]);
    }

    /** One with the `item` of the page there, or of the place in it (webview.m, `item`). `at`: its address as Chromium writes it. */
    private Event[] placed(int type, long a, long b, String at, String url) {
      Event e = new Event(type, id, a, b, 0, new String[] {url}, null);
      Event[] waits = {null, e};
      Nav of = there;
      where(at, of, 0, item -> {
        waits[0] = new Event(type, id, a, b, item, e.strings(), null);
        told();
      });
      return waits;
    }

    private void where(String at, Nav of, int tries, java.util.function.LongConsumer then) {
      send("Page.getNavigationHistory", null, r -> {
        if (r.error() == null || tries == 100) then.accept(r.error() != null ? 0 : item(r.result(), at, of));
        else after(5, () -> where(at, of, tries + 1, then));  // "Not attached to an active page": one document is making way for the next
      });
    }

    private static final long MADE_UP = 1L << 40;
    private final Map<Long, Nav> documents = new HashMap<>();  // of the items of the browser's list
    private final Map<Long, Long> names = new HashMap<>();  // Java's number of an item that has another there: one the app has loaded once more in its place
    private long newestItem, atItem, madeUp = MADE_UP;

    /**
     * Twice the number of that page's item, and one more if the item before has gone from the list. 0 for a text, as WebKit has none for it.
     * Chromium may be further by now, as a page may well go on to another place while it loads: a new item with the address is it, else the
     * current one. If that has been replaced already it gets a number of its own, and the next one finds it gone.
     */
    private long item(JSONObject list, String at, Nav of) {
      JSONArray all = list.optJSONArray("entries");
      if (all == null || all.length() == 0) return 0;
      JSONObject now = all.optJSONObject(list.optInt("currentIndex"));
      long found = 0, loose = 0;
      boolean gone = atItem != 0;
      for (int i = 0; i < all.length(); i++) {
        JSONObject e = all.optJSONObject(i);
        long n = e.optLong("id");
        if (n == atItem) gone = false;
        if (n <= newestItem) continue;
        if (found == 0 && e.optString("url").equals(at)) found = n;
        if (loose == 0 && withoutPlace(e.optString("url")).equals(withoutPlace(at))) loose = n;
      }
      if (found == 0 && now != null && now.optString("url").equals(at)) found = now.optLong("id");
      if (found == 0) found = loose;
      if (found == 0 && now != null && withoutPlace(now.optString("url")).equals(withoutPlace(at))) found = now.optLong("id");
      if (found == 0) found = ++madeUp;
      else newestItem = Math.max(newestItem, found);
      if (atItem == 0 && all.length() == 2 && list.optInt("currentIndex") == 1) send("Page.resetNavigationHistory", null, null);  // no way back to the tab's own first page
      Nav before = documents.get(atItem);
      if (gone && of != null && of.app != null && before != null && before.url.equals(of.url)) {
        names.put(found, names.getOrDefault(atItem, atItem));
        gone = false;
      }
      atItem = found;
      documents.put(found, of);
      Set<Long> there = new java.util.HashSet<>(List.of(found));  // what has gone from the list goes here too, documents and all
      for (int i = 0; i < all.length(); i++) there.add(all.optJSONObject(i).optLong("id"));
      documents.keySet().retainAll(there);
      long name = names.getOrDefault(found, found);
      names.keySet().retainAll(there);
      return of != null && of.app != null && of.app.text != null ? 0 : name << 1 | (gone ? 1 : 0);
    }

    /** The browser's number of one that Java names. */
    private long named(long item) {
      long now = item;
      for (Map.Entry<Long, Long> e : names.entrySet()) if (e.getValue() == item) now = Math.max(now, e.getKey());
      return now;
    }

    /** Whether a form's answer was there, which came by a load of ours: Chromium would ask for it as for any page. */
    private boolean answersForm(String url) {
      boolean form = false;
      for (Nav n : documents.values()) {
        if (n == null || !n.url.equals(url)) continue;
        if (n.post == null) return false;
        form = true;
      }
      return form;
    }

    void posts(long form, Posted what) {
      forms.put(form, what);
      if (forms.size() > 50) forms.remove(forms.keySet().iterator().next());
    }

    void ready(Runnable r) {
      if (before != null) before.add(r);
      else r.run();
    }

    void forget() {
      gone = true;
      if (coming != null && coming.scout != null) coming.scout.back();
      pages.remove(id, this);
      sessions.remove(session, this);
      targets.remove(target, this);
      calls.values().removeIf(p -> p == this);
      inputs.clear();
      decisions.clear();
      sent.clear();
      tasks.values().removeIf(t -> t.page == this);  // who reads for one is told at the next piece
      for (Event[] e : tells) events.add(e[0] != null ? e[0] : e[1]);
      tells.clear();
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
      if (h != height || !openHeight) tall = false;  // measured again: the view may only have been late to grow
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
          send("Fetch.enable", json("patterns", new JSONArray().put(json("urlPattern", "*")), "handleAuthRequests", true), null);
          if (jar.none) cookies(false);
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

    void cookies(boolean accept) {
      send("Emulation.setDocumentCookieDisabled", json("disabled", !accept), null);
    }

    private int css(int pixels) {
      return Math.max(1, (int) Math.ceil(pixels / density));
    }

    /** What a page can read of the app: its user agent and its theme. */
    private void dress() {
      if (userAgent != null) send("Emulation.setUserAgentOverride", json("userAgent", userAgent), null);
      send("Emulation.setEmulatedMedia", json("features", new JSONArray().put(json("name", "prefers-color-scheme", "value", dark ? "dark" : "light"))), null);
    }

    /**
     * As webview.m's applyLayout: where the view asks the page for its size, laid out for next to no height and the display's width.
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
      metrics(openHeight && !tall ? 1 : css(height));
    }

    private void metrics(int high) {
      send("Emulation.setDeviceMetricsOverride", json("width", css(openWidth > 0 ? openWidth : width), "height", high,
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

    /** webview.m's PAGE_FACTS. While Chromium takes a picture of a page laid out for another size, the page has the picture's: a 100vh grew by it. */
    private void facts(Facts then) {
      if (looking != 0 && (openWidth > 0 || openHeight && !tall)) {
        afterLook.add(() -> facts(then));
        return;
      }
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
      if (bridgeCall != 0 && asksPerson) dialog((String) null);  // Chromium would wait for it with the page before
      refuseAll();
      leave();
      newest = l;
      late = null;
      if (l.text != null && scheme(l.address).equals("javascript")) {
        failed(null, -1, 0, true, l.address, "net", "net::ERR_FAILED");
        return;
      }
      if (l.item != 0) l.item = named(l.item);
      if (l.lacks) {
        failed(null, -1000, 0, true, l.address, "NSURLErrorDomain", "net::ERR_INVALID_URL");
        return;
      }
      if (l.item != 0 && there != null && !there.old && documents.get(l.item) == there) {
        if (l.item != atItem) {
          l.within = true;
          l.url = there(l.address);
          go(l);
          return;
        }
        if (!l.anew) {  // it is there
          newest = null;
          send("Page.stopLoading", null, null);
          tell(placed(Mac.EV_PLACE, l.token, 3, there(l.address), l.address));
          return;
        }
      }
      if (l.item == atItem || l.item > MADE_UP) l.item = 0;
      String to = there(l.address);
      l.url = l.writes() ? "about:blank" : to;
      // An address that differs from the page's behind the '#' only is a move in that page: a new text there is loaded without it,
      // which a script then adds.
      boolean moves = l.text == null && l.item == 0 && l.post == null && fetched(to) && to.contains("#") && there != null && fetched(there(url)) && withoutPlace(to).equals(withoutPlace(there(url)));
      if (moves && !l.anew && l.with == null && fromWeb(there) && !to.equals(there(url))) {
        l.within = true;
        go(l);
        return;
      }
      l.placed = moves;
      if (moves || l.text != null && !l.writes() && to.contains("#") || l.text == null && there != null && there.app != null && there.app.text != null && to.contains("#")
          && withoutPlace(to).equals(withoutPlace(there(url)))) {
        l.url = withoutPlace(to);
      }
      for (String s : scripts) send("Page.removeScriptToEvaluateOnNewDocument", json("identifier", s), null);
      scripts.clear();
      dressed = l;
      placed(l.url.equals(to) ? null : to);
      // The document that is written into has its scripts from write(): document.open() takes the listeners of those that ran before.
      String not = l.writes() ? "if(window!==top||location.href!=='about:blank')" : "";
      add(l, not + "{" + PageScripts.PAGE + PAGE_TOO + "}", false);
      add(l, not + "{" + WATCH_FIRST + PageScripts.WATCH + "}", true);
      if (l.script != null) add(l, not + "{" + l.script + "}", false);
      dress();
      // Its process has the scripts once it answers. One that is busy for good gets another document all the same.
      boolean[] begun = {false};
      Runnable go = () -> {
        if (!begun[0] && l == newest && !gone) {
          if (l.text != null || !held(l.url)) go(l);
          else {
            Nav n = coming = new Nav();
            n.app = l;
            n.url = l.address;
            n.allowed = true;
            n.post = l.post;
            n.with = l.with;
            n.validate = l.item == 0 && l.address.equals(url);
            if (!scouted(there(n.url))) emit(Mac.EV_STARTED, id, 0, l.token, 0, n.url);  // else Scout.sends says it, as Chromium writes the address
            fetch(n);
          }
        }
        begun[0] = true;
      };
      send("Emulation.setScriptExecutionDisabled", json("value", !l.javaScript), a -> go.run());
      after(2000, go);
      changed();
    }

    /** The next document is asked for without its place, which a script adds. */
    private void placed(String to) {
      if (placeScript != null) send("Page.removeScriptToEvaluateOnNewDocument", json("identifier", placeScript), null);
      placeScript = null;
      if (to == null || !to.contains("#")) return;
      String source = "try{if(window===top&&location.href===" + quoted(withoutPlace(to)) + ")history.replaceState(null,''," + quoted(to.substring(to.indexOf('#'))) + ")}catch(e){}";
      send("Page.addScriptToEvaluateOnNewDocument", json("source", source), a -> placeScript = a.result().optString("identifier"));
    }

    private String placeScript;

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
      if (l.item != 0) {
        send("Page.navigateToHistoryEntry", json("entryId", l.item), a -> {
          if (a.error() == null || l != newest) return;
          l.item = 0;  // it is in the list no more
          l.within = false;
          if (coming != null && coming.app == l) go(l);
          else load(l);
        });
        return;
      }
      // The address of the page there, place and all, is that page once more, which Chromium takes for a move in it.
      boolean again = l.text == null && l.url.contains("#") && there != null && !there.old && l.url.equals(there(url));
      if (!again) sent.add(l);
      send(again ? "Page.reload" : "Page.navigate", again ? null : json("url", l.url), a -> {
        sent.remove(l);
        if (l != newest || again) return;
        String error = a.error() != null ? a.error() : a.result().optString("errorText");
        if (a.error() != null) {
          failed(null, -1000, 0, true, l.address, "NSURLErrorDomain", error);
        } else if (!error.isEmpty()) {
          // The page went elsewhere in the milliseconds in which Chromium decided on the load. Or a load before this one, of the same
          // address, is still on its way: Chromium takes this for the same and gives it no loader.
          boolean same = !a.result().has("loaderId");
          if (error.equals("net::ERR_ABORTED") && !a.result().optBoolean("isDownload") && held(l.url) && ++l.tries < 100 && (same || System.nanoTime() - pageWent < 1_000_000_000L)) {
            l.loader = null;
            if (!same) go(l);
            else after(Math.min(l.tries, 50), () -> {
              if (l == newest && !gone) go(l);
            });
            return;
          }
          if (coming != null && coming.app == l) coming = null;
          if (error.equals("net::ERR_ABORTED")) failed(null, -999, 0, true, l.address, "NSURLErrorDomain", error);
          else failed(null, -1, 0, true, l.address, "net", error);
        } else if (!a.result().has("loaderId")) {
          newest = null;
          url = here(l.url);
          tell(placed(Mac.EV_PLACE, l.token, 0, l.url, l.address));
          force = true;
          changed();
        }
      });
    }

    private final List<Load> sent = new ArrayList<>();  // to Chromium, which has not answered: it says first that one begins

    private long pageWent = Long.MIN_VALUE / 2;

    private void say(Nav n, int type, long a, long b, long c, String... strings) {
      say(n, new Event[] {new Event(type, id, a, b, c, strings, null)});
    }

    private void say(Nav n, Event[] e) {
      if (n != null && n.unsaid != null) n.unsaid.add(e);
      else tell(e);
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
          tell(placed(Mac.EV_COMMITTED, Long.parseLong(late[2]), 0, there(late[0]), late[0]));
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

    private boolean fromWeb(Nav n) {
      return n != null && (n.app == null || n.app.text == null) && fetched(n.url);
    }

    private void old(Nav n) {
      n.old = true;
      if (n.task != 0) tasks.remove(n.task);  // who reads for it is told at the next piece
      if (n.scout != null) n.scout.back();
    }

    /** What is on its way is not wanted any more: Chromium may still say that it is there. */
    private void leave() {
      if (coming == null) return;
      old(coming);
      if (!coming.ready && coming.loader == null) coming = null;
    }

    /**
     * Where the page there wants to go: WATCH_FIRST or Fetch has kept it from going. While Chromium waits for a document it answers no
     * script and opens no window, however long that takes: so Java is asked first, then the document is fetched, and only then
     * Chromium is sent there.
     */
    private void wants(String to, boolean replace, int touch, String method, Posted post, String referrer) {
      if (newest != null && (there == null || there.app != newest) && touch == 0) return;  // the app's load is about to have its place
      Nav n = new Nav();
      n.url = here(to);
      n.replace = replace;
      n.post = post;
      n.referrer = referrer;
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

    /** A file for the app's DownloadListener, which hears what the server says of it. */
    private void wantsFile(String to) {
      if (newest != null && (there == null || there.app != newest) && byTouch() == 0) return;  // the app's load is about to have its place
      if (!web(to)) return;
      Nav n = new Nav();
      n.url = to;
      n.file = true;
      n.scout = scout();
      if (webOpen) n.scout.go(this, n);
      else ask(n, Mac.GOES_FILE, "GET");  // Java opens the web first
    }

    /** The page has called window.stop(). */
    private void stops() {
      if (asking != null && asking.put) asking.old = true;
      Nav n = coming;
      if (n == null || n.app != null || n.ready || n.loader != null) return;
      old(n);
      coming = null;
      failed(null, -999, n.of(), true, n.url, "NSURLErrorDomain", "net::ERR_ABORTED");
    }

    private boolean scouted(String to) {
      return webOpen && web(to) && !(Mac.TEST_PAGES && (to.startsWith(TEST[0][1]) || to.startsWith(TEST[1][1])));
    }

    /** The document of a navigation that Java or the app wants, and then Chromium goes to it. */
    private void fetch(Nav n) {
      String to = there(n.url);
      if (local(to)) {
        n.task = task(to, null, true, (failed, reply) -> {
          if (failed != 0) lost(n, "net", error(failed));
          else given(n, reply);
        });
      } else if (Mac.TEST_PAGES && to.startsWith(TEST[1][1])) {
        return;  // never
      } else if (Mac.TEST_PAGES && to.startsWith(TEST[0][1])) {
        test(n, to);
      } else if (scouted(to)) {
        n.scout = scout();
        n.scout.go(this, n);
      } else if (intercepts && web(to)) {  // without the web there is only what the app has
        JSONObject r = json("headers", json("User-Agent", userAgent == null ? "" : userAgent, "Accept", DOCUMENT, "Upgrade-Insecure-Requests", "1"));
        n.task = intercept(r, n.with, to, n.post != null ? "POST" : "GET", true, reply -> given(n, reply), () -> lost(n, "net", "net::ERR_INTERNET_DISCONNECTED"));
      } else if (held(to)) {
        lost(n, "net", "net::ERR_INTERNET_DISCONNECTED");
      } else if (scheme(to).equals("data") && n.app == null) {
        coming = null;
        failed(null, -999, n.of(), true, n.url, "NSURLErrorDomain", "net::ERR_ABORTED");  // no browser lets a page go to one
      } else {
        had(n, Reply.NONE);
      }
    }

    private void lost(Nav n, String domain, String error) {
      if (coming != n) return;
      coming = null;
      failed(null, -1, n.of(), true, n.url, domain, error);
    }

    /** No page comes of it, and that is no error: the one there stays. */
    private void nothing(Nav n, String domain) {
      if (coming != n) return;
      coming = null;
      if (n.app != null && n.app == newest) newest = null;  // the page there may go where it wants again
      failed(null, -999, n.of(), true, n.url, domain, "net::ERR_ABORTED");
    }

    private void had(Nav n, Reply reply) {
      if (coming != n || n.old) return;
      n.reply = reply;
      n.ready = true;
      // A redirect may lead to a place in the page there is, which is loaded anew all the same.
      boolean anew = n.redirected && (n.app == null || !n.app.placed) && n.url.contains("#") && withoutPlace(n.url).equals(withoutPlace(url));
      if (anew) placed(there(n.url));
      String to = anew ? withoutPlace(there(n.url)) : there(n.url);
      if (n.app != null) {
        n.app.url = n.app.placed ? withoutPlace(n.url) : to;
        go(n.app);
        return;
      }
      evaluate("window.apksimGo?(apksimGo(" + quoted(to) + "," + n.replace + "),1):0", true, false, a -> {
        if (coming == n && !(a.value() instanceof Number done && done.intValue() == 1)) send("Page.navigate", json("url", to), null);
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
        after(ms, () -> had(n, Reply.of("text/html;charset=utf-8", body.getBytes(StandardCharsets.UTF_8))));
      }
    }

    /** Where the page wants to go, for Java, until {@link #decide}. */
    private void ask(Nav n, int flags, String method) {
      n.decision = n.decision == 0 ? next++ : n.decision;
      long decision = n.redirected ? next++ : n.decision;
      decisions.put(decision, n);
      if (n.post != null && !method.equals("GET")) posts(decision, n.post);
      emit(Mac.EV_POLICY, id, decision, flags, 0, n.url, method, scheme(url));
    }

    void decide(long decision, boolean allow) {
      String frame = frames.remove(decision);
      if (frame != null) {
        if (allow) proceed(frame.substring(0, frame.indexOf(' ')), frame.substring(frame.indexOf(' ') + 1));
        else refuse(frame.substring(0, frame.indexOf(' ')));
        return;
      }
      Nav n = decisions.remove(decision);
      if (n == null) return;
      if (asking == n) asking = null;
      if (n.file) {
        if (allow && webOpen) n.scout.go(this, n);
        else if (allow) emit(Mac.EV_BLOCKED, id, 0, 0, 0, n.url);
        return;
      }
      String request = n.request;
      n.request = null;
      if (!allow) {
        n.unsaid = null;
        n.resume = null;
        old(n);
        if (coming == n) coming = null;
        if (n.redirected && n.app != null && n.app == newest) newest = null;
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
        Runnable go = n.resume;
        n.resume = null;
        if (go != null) go.run();
        else fetch(n);
        return;
      }
      if (newest != null && (there == null || there.app != newest)) newest = null;  // the touch that got ahead of the app's load
      late = null;
      if (coming != null && coming != n) {
        old(coming);
        if (coming.app == null) left(coming);
      }
      if (there != n) coming = n;
      if (n.put) {
        emit(Mac.EV_STARTED, id, n.of(), 0, 0, n.url);
        fetch(n);
        return;
      }
      List<Event[]> said = n.unsaid;
      n.unsaid = null;
      if (said != null) said.forEach(this::tell);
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
      framesAsk.remove(request);
      send("Fetch.failRequest", json("requestId", request, "errorReason", "Aborted"), null);
    }

    /** The app's own answer (shouldInterceptRequest) goes to `has`; `not` is what comes of the request where it has none. The app hears of it by then, unless `r` is null. The task's key, or 0. */
    private long intercept(JSONObject r, String[] with, String url, String method, boolean main, Consumer<Reply> has, Runnable not) {
      if (!intercepts || r == null) {
        not.run();
        return 0;
      }
      List<String> s = new ArrayList<>(List.of(withoutPlace(here(url)), method));
      JSONArray headers = headers(r, with, with);
      for (int i = 0; i < headers.length(); i++) {
        JSONObject h = headers.optJSONObject(i);
        s.addAll(List.of(h.optString("name"), h.optString("value")));
      }
      long key = next++;
      tasks.put(key, new Task(this, (failed, reply) -> {
        if (failed == PageFiles.NOT_THE_APPS) not.run();
        else has.accept(reply == null ? Reply.NONE : reply);
      }));
      Chromium.this.emit(Mac.EV_INTERCEPT, id, key, main ? 1 : 0, 0, s.toArray(String[]::new));
      return key;
    }

    private static final java.util.regex.Pattern REST = java.util.regex.Pattern.compile("bytes=(\\d{1,17})-");
    private static final int PART = 8 << 20;
    /** DevTools' pipe ends, and the browser with it, at a message of 100 MB, which is 75 MB before base64. */
    private static final int MOST = 72 << 20;

    /** One of the app's files, or what a provider has. */
    private long task(String url, JSONObject r, boolean main, BiConsumer<Integer, Reply> then) {
      String of = here(withoutPlace(url));
      long key = next++;
      tasks.put(key, new Task(this, then));
      emit(Mac.EV_RESOURCE, id, 0, 0, 0, of);
      // A video asks for all that is left, and goes on from where its answer ended.
      java.util.regex.Matcher rest = REST.matcher(header(r, "Range"));
      Chromium.this.emit(Mac.EV_TASK, id, key, main ? 1 : 0, 0, of, rest.matches() ? "bytes=" + rest.group(1) + "-" + (Long.parseLong(rest.group(1)) + PART - 1) : header(r, "Range"));
      return key;
    }

    /** One that a page or a frame of it has asked for. */
    private void file(String request, String url, JSONObject r) {
      task(url, r, false, (failed, reply) -> {
        if (failed == 0) {
          had(request, reply);
          return;
        }
        send("Fetch.failRequest", json("requestId", request, "errorReason", failed == PageFiles.DENIED ? "AccessDenied" : "Failed"), null);
        emit(Mac.EV_FAILED_PART, id, -1, 0, 0, here(withoutPlace(url)), "GET", error(failed));
      });
    }

    /** The app's answer to a request of the page's. */
    private void had(String request, Reply r) {
      if (r.body() == null) send("Fetch.failRequest", json("requestId", request, "errorReason", "Failed"), null);
      else {
        fulfil(request, r);
        r.body().free();
      }
    }

    /** The app's answer to a navigation, before Chromium has been sent there. */
    private void given(Nav n, Reply r) {
      if (coming != n || n.old) return;
      if (r.body() == null) lost(n, "net", "net::ERR_FAILED");
      else if (!instead(n, r.status(), r.headers(), r.body().length())) had(n, r);
    }

    /** Whether no page comes of what a server or the app has answered, but a file or nothing. The app hears of that, and of an error's page. */
    private boolean instead(Nav n, int status, JSONArray headers, long length) {
      String type = value(headers, "Content-Type"), mime = type.replaceFirst(";.*", "").trim().toLowerCase(Locale.ROOT);
      boolean file = value(headers, "Content-Disposition").trim().toLowerCase(Locale.ROOT).startsWith("attachment") || !shows(mime);
      if (n.file || file && status != 204 && status != 205) {
        nothing(n, "apksim.download");
        if (n.file && status >= 400) return true;
        emit(Mac.EV_DOWNLOAD, id, length, 0, 0, withoutPlace(n.url), value(headers, "Content-Disposition"), mime);
        return true;
      }
      if (status == 204 || status == 205) {
        nothing(n, "NSURLErrorDomain");
        return true;
      }
      if (status >= 400) {
        JSONObject all = new JSONObject();
        for (int i = 0; headers != null && i < headers.length(); i++) {
          JSONObject h = headers.optJSONObject(i);
          Browser.put(all, h.optString("name"), h.optString("value"));
        }
        java.util.regex.Matcher charset = java.util.regex.Pattern.compile("(?i)charset=\"?([^\\s;\"]+)").matcher(type);
        httpError(true, status, withoutPlace(n.url), n.post != null ? "POST" : "GET", mime, charset.find() ? charset.group(1) : "", all);
      }
      return false;
    }

    private void fulfil(String request, Reply r) {
      if (r.body().length() > MOST) {
        System.err.println("[apksim] webview: an answer of " + r.body().length() + " bytes is more than Chromium takes from apksim at once (" + MOST + "): the page's request fails");
        send("Fetch.failRequest", json("requestId", request, "errorReason", "Failed"), null);
        return;
      }
      browser.send(session, "Fetch.fulfillRequest", json("requestId", request, "responseCode", r.status(), "responsePhrase", "-", "responseHeaders", r.headers()), r.body(), a -> {  // without a phrase it takes no 999
        if (a.error() != null) send("Fetch.failRequest", json("requestId", request, "errorReason", "Failed"), null);  // a header of the app's that is none, say
      });
    }

    /** The document of a navigation that Chromium waits for. */
    private void serve(Nav n, String request) {
      if (n.app != null && n.app.text != null) fulfil(request, Reply.of(n.app.mime + ";charset=utf-8", n.app.text));
      else if (n.reply != null && n.reply.body() != null) fulfil(request, n.reply);
      else {
        String to = there(n.url);
        if (local(to)) {  // back to it
          task(to, n.asks, true, (failed, reply) -> {
            if (failed == 0) {
              fulfil(request, reply);
              return;
            }
            refuse(request);
            lost(n, "net", error(failed));
          });
          return;
        }
        String[] with = n.with != null && n.asks != null && sameSite(to, n.asks.optString("url")) ? n.with : null;
        JSONObject r = web(to) && !n.appAsked ? n.asks : null;
        intercept(r, with, to, r == null ? "GET" : r.optString("method", "GET"), true, reply -> {
          if (reply.body() != null && instead(n, reply.status(), reply.headers(), reply.body().length())) refuse(request);
          else had(request, reply);
        }, () -> {
          if (with != null && webOpen) send("Fetch.continueRequest", json("requestId", request, "headers", headers(n.asks, with, with)), null);
          else proceed(request, to, (r != null || n.appAsked) && intercepts);
        });
      }
    }

    /** What a frame goes to, or a part of the page without a server. */
    private void proceed(String request, String url) {
      JSONObject r = framesAsk.remove(request);
      if (local(url)) file(request, url, r);
      else intercept(web(url) ? r : null, null, url, r == null ? "GET" : r.optString("method", "GET"), false, reply -> had(request, reply),
          () -> proceed(request, url, r != null && intercepts && web(url)));
    }

    /** `said`: the app has heard of it. */
    private void proceed(String request, String url, boolean said) {
      if (webOpen && web(url)) {
        if (!said) emit(Mac.EV_RESOURCE, id, 0, 0, 0, withoutPlace(url));
        send("Fetch.continueRequest", json("requestId", request), null);
      } else if (intercepts && web(url)) {
        blocked(request, url);
      } else if (held(url)) {
        refuse(request);
      } else {
        send("Fetch.continueRequest", json("requestId", request), null);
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
            emit(Mac.EV_POLICY, id, next++, byTouch(), 0, to, "GET", scheme(url));
          }
        }
        case "Page.frameStartedNavigating" -> {
          if (main) begins(p.optString("loaderId"), p.optString("url"), p.optString("navigationType"));
        }
        case "Fetch.requestPaused" -> paused(p);
        case "Page.frameNavigated" -> {
          JSONObject f = p.optJSONObject("frame");
          if (f != null && web(f.optString("url")) && !f.optString("id").equals(target)) webFrames.add(f.optString("id"));
          else if (f != null) webFrames.remove(f.optString("id"));
          if (f == null || !f.optString("id").equals(target)) return;
          webFrames.clear();
          bridged.setLength(0);
          if (!f.optString("unreachableUrl").isEmpty() && fetched(f.optString("unreachableUrl"))) {  // Chromium's own page of an error
            broke(f.optString("loaderId"), f.optString("unreachableUrl"));
            return;
          }
          committed(f.optString("loaderId"), f.optString("url") + f.optString("urlFragment"));
        }
        case "Page.navigatedWithinDocument" -> {
          if (main) {
            String at = p.optString("url"), to = here(at), type = p.optString("navigationType");
            if (newest != null && newest.within && at.equals(newest.url)) {
              tell(placed(Mac.EV_PLACE, newest.token, newest.item != 0 ? 3 : 0, at, to));
              newest = null;
              force = true;
            } else if (fromWeb(there) && (!to.equals(url) || type.equals("historyApi"))) {
              tell(placed(Mac.EV_PLACE, -1, type.equals("fragment") ? 0 : 1, at, to));
            }
            url = to;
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
        case "Page.downloadWillBegin" -> wantsFile(p.optString("url"));  // of a frame, or where WATCH_FIRST could not keep it
        case "Page.windowOpen" -> {
          Nav n = new Nav();
          n.url = here(p.optString("url"));
          if (n.url.isEmpty() || n.url.equals("about:blank")) return;
          n.old = true;
          ask(n, Mac.GOES_MAIN | Mac.GOES_NEW_WINDOW | (p.optBoolean("userGesture") ? Mac.GOES_GESTURE : 0), "GET");
        }
        case "Network.webSocketCreated" -> {
          if (!webOpen) emit(Mac.EV_BLOCKED, id, 0, 0, 0, p.optString("url"));
        }
        case "Network.requestWillBeSent" -> {
          JSONObject r = p.optJSONObject("request");
          if (r != null && web(r.optString("url")) && !p.optString("requestId").equals(p.optString("loaderId"))) requests.put(p.optString("requestId"), new String[] {r.optString("url"), r.optString("method")});
          else if (r != null && !main) requests.put(p.optString("requestId"), new String[] {r.optString("url"), r.optString("method")});
        }
        case "Network.responseReceived" -> {
          String[] of = requests.get(p.optString("requestId"));
          JSONObject r = p.optJSONObject("response");
          if (of != null && r != null && r.optInt("status") >= 400 && web(of[0])) {
            httpError(false, r.optInt("status"), of[0], of[1], r.optString("mimeType"), r.optString("charset"), r.optJSONObject("headers"));
          }
        }
        case "Network.loadingFinished" -> requests.remove(p.optString("requestId"));
        case "Network.loadingFailed" -> {
          String[] of = requests.remove(p.optString("requestId"));
          failure = p.optString("errorText");
          if (of == null || !webOpen || !web(of[0]) || p.optBoolean("canceled") || p.has("blockedReason") || of[0].endsWith("/favicon.ico")) return;
          emit(Mac.EV_FAILED_PART, id, -1, 0, 0, of[0], of[1], failure);
        }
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

    private String failure = "";  // of the last request that failed

    /** A document Chromium got itself (back, or a page that reloads itself) has not come. */
    private void broke(String loader, String of) {
      Nav n = coming != null && loader.equals(coming.loader) ? coming : pending != null && loader.equals(pending.loader) ? pending : null;
      if (coming == n) coming = null;
      pending = null;
      Nav gone = there = new Nav();
      gone.url = url = here(of);
      gone.loaded = true;
      looked();
      if (n == null || !n.old) failed(null, -1, n == null ? -1 : n.of(), true, here(of), "net", failure.isEmpty() ? "net::ERR_FAILED" : failure);
    }

    private void httpError(boolean main, int status, String of, String method, String mime, String charset, JSONObject headers) {
      List<String> s = new ArrayList<>(List.of(here(of), method, mime, charset));
      if (headers != null) for (Iterator<String> i = headers.keys(); i.hasNext();) {
        String k = i.next();
        s.add(k);
        s.add(headers.optString(k));
      }
      emit(Mac.EV_HTTP_ERROR, id, status, main ? 1 : 0, 0, s.toArray(String[]::new));
    }

    /** A script of the app's, which answers after the navigation it asked for, is no touch. */
    private int byTouch() {
      return appScripts > 0 && !inputRunning ? 0 : System.nanoTime() - touchedAt < 1_000_000_000L ? Mac.GOES_GESTURE : 0;
    }

    private final Set<String> loaders = new LinkedHashSet<>();  // of the app's last loads: what one still asks for once it is replaced is no wish of the page's

    private void byApp(Load l, String loader) {
      l.loader = loader;
      loaders.add(loader);
      if (loaders.size() > 50) loaders.remove(loaders.iterator().next());
    }

    private void begins(String loader, String to, String type) {
      if (type.contains("ameDocument")) return;
      Nav n = new Nav();
      n.loader = loader;
      if (coming != null && coming.ready && coming.loader == null && (coming.app != null || !type.startsWith("history"))) {
        asked = false;
        coming.loader = loader;
        if (coming.app != null) byApp(coming.app, loader);
        return;
      }
      Load first = sent.isEmpty() ? null : sent.get(0);
      if (!asked && first != null && first != newest && first.loader == null && (newest == null || to.equals(first.url) || !to.equals(newest.url))) {
        byApp(first, loader);  // one the app has replaced or stopped meanwhile, not the one that comes after it
        n.app = first;
        n.url = first.address;
        n.allowed = n.old = true;
        coming = n;
        return;
      }
      if (!asked && newest != null && newest.loader == null) {
        byApp(newest, loader);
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
      if (held(to) && type.startsWith("history")) {  // paused() has what it sends
        n.back = true;
        n.touch = touch;
        pending = n;
        return;
      }
      if (!held(to) && !scheme(to).equals("about") && !scheme(to).equals("blob") && !scheme(to).equals("data")) {  // Chromium gives it up
        wants(to, false, touch, mine ? askedMethod : "GET", null, "");
        askedMethod = "GET";
        return;
      }
      n.unsaid = new ArrayList<>();
      if (!n.old) {
        n.unsaid.add(new Event[] {new Event(Mac.EV_STARTED, id, next, 0, 0, new String[] {n.url}, null)});  // `next`: its decision, see ask
        pending = n;
      }
      ask(n, Mac.GOES_MAIN | touch | (type.startsWith("history") ? Mac.GOES_HISTORY : 0), mine ? askedMethod : "GET");
      askedMethod = "GET";
    }

    private final Set<String> webFrames = new HashSet<>();  // the page's frames with a page of the web's: they have nothing of the app's
    private Nav pending;  // the page's last, by its loader, whether Java has answered or not

    private void paused(JSONObject p) {
      String request = p.optString("requestId"), loader = p.optString("networkId");
      JSONObject r = p.optJSONObject("request");
      String to = r == null ? "" : r.optString("url") + r.optString("urlFragment");
      if (p.optString("resourceType").equals("Document")) {
        if (!p.optString("frameId").equals(target)) {
          frames.put(next, request + " " + to);
          if (r != null && !p.has("redirectedRequestId")) framesAsk.put(request, r);  // a redirect is not asked about
          emit(Mac.EV_POLICY, id, next++, byTouch(), 0, here(to), r == null ? "GET" : r.optString("method", "GET"), scheme(url));
          return;
        }
        Nav n = coming != null && loader.equals(coming.loader) ? coming : pending != null && loader.equals(pending.loader) ? pending : null;
        if (n == null || n.old && !n.allowed) {
          refuse(request);
          if (n == null && loaders.contains(loader)) return;
          if (n == null) wants(to, replaces, asked ? askedByTouch : 0, r == null ? "GET" : r.optString("method", "GET"), posted(r), header(r, "Referer"));
          replaces = asked = false;
          return;
        }
        n.request = request;
        n.asks = r;
        if (n.back) {
          n.back = false;
          n.unsaid = new ArrayList<>();
          n.unsaid.add(new Event[] {new Event(Mac.EV_STARTED, id, next, 0, 0, new String[] {n.url}, null)});
          ask(n, Mac.GOES_MAIN | Mac.GOES_HISTORY | n.touch, answersForm(here(to)) ? "POST" : r == null ? "GET" : r.optString("method", "GET"));
          return;
        }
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
      if (local(to)) {
        if (local(url) && !webFrames.contains(p.optString("frameId"))) file(request, to, r);
        else send("Fetch.failRequest", json("requestId", request, "errorReason", "AccessDenied"), null);  // as Chromium itself has it with file:
        return;
      }
      if (!held(to)) {
        proceed(request, to);
        return;
      }
      if ((webOpen || intercepts) && web(to)) {
        if (to.endsWith("/favicon.ico") && p.optString("resourceType").equals("Other")) {
          refuse(request);
          return;
        }
        boolean first = !p.has("redirectedRequestId") && r != null;
        if (first && !intercepts && !r.optString("method").equals("OPTIONS")) emit(Mac.EV_RESOURCE, id, 0, 0, 0, withoutPlace(to));
        intercept(first ? r : null, null, to, first ? r.optString("method", "GET") : "", false, reply -> had(request, reply), () -> {
          if (webOpen) send("Fetch.continueRequest", json("requestId", request), null);
          else blocked(request, to);
        });
        return;
      }
      blocked(request, to);
    }

    private void blocked(String request, String to) {
      send("Fetch.failRequest", json("requestId", request, "errorReason", "InternetDisconnected"), null);
      if (!to.endsWith("/favicon.ico")) emit(Mac.EV_BLOCKED, id, 0, 0, 0, to);
    }

    private void committed(String loader, String at) {
      Nav n = coming != null && loader.equals(coming.loader) ? coming : pending != null && loader.equals(pending.loader) ? pending : null;
      if (n == null) {  // a reload of what there was, say
        n = new Nav();
        n.loader = loader;
        n.old = coming != null || loaders.contains(loader);
      }
      if (n.app != null && n.app != newest) n.old = true;
      if (n.app == null || !fromWeb(n)) n.url = n.app != null && !n.redirected ? n.app.address : here(at);
      url = n.url;
      if (coming == n) coming = null;
      pending = null;
      if (n.app == null && there != null && there.app != null && there.app == newest) newest = null;  // the app's page has gone on by itself, and so may the next
      there = n;
      placed(null);
      composed = "";
      requests.clear();
      blank = false;
      looked();
      n.reply = null;  // Chromium has it
      bridged.setLength(0);
      if (openWidth > 0 || openHeight) layout();
      if (n.old) {
        late = new String[] {n.url, String.valueOf(n.of()), n.app != null ? "1" : "0"};
      } else {
        late = null;
        say(n, placed(Mac.EV_COMMITTED, n.app != null ? 1 : 0, 0, at, n.url));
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
        if (type.equals("beforeunload")) {
          dialog("");
          return;
        }
        asksPerson = true;
        calls.put(bridgeCall = next++, this);
        emit(Mac.EV_DIALOG, id, bridgeCall, 0, 0, type, message, p.optString("defaultPrompt"), here(p.optString("url")));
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
      asksPerson = false;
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
            wants(m.getString("url"), m.optBoolean("replace"), byTouch(), "GET", null, fromWeb(there) ? withoutPlace(url) : "");
          }
          case "gowindow" -> {
            Nav n = new Nav();
            n.url = here(m.getString("url"));
            n.old = true;
            n.post = new Posted(Base64.getDecoder().decode(m.getString("body")), m.getString("type"), m.getString("origin"));
            ask(n, Mac.GOES_MAIN | Mac.GOES_NEW_WINDOW | byTouch(), "POST");
          }
          case "gopast" -> send("Page.navigate", json("url", m.getString("url")), null);
          case "gofile" -> wantsFile(m.getString("url"));
          case "gosaved" -> emit(Mac.EV_DOWNLOAD, id, m.optLong("size", -1), 0, 0, m.getString("url"), "", m.optString("type"));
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
      input(token, false, go);
    }

    /** `at`: it is for a place in the page, which must be in the page's window: Chromium finds nothing outside it, and drops a click there. */
    private void input(long token, boolean at, Consumer<Consumer<String>> go) {
      inputs.add(() -> {
        if (at && openHeight && !tall) stand(go, token);
        else run(go, token);
      });
      nextInput();
    }

    /** With the view's height for as long as the input takes, where the page is laid out for next to none. As a look: no other size and no facts meanwhile. */
    private void stand(Consumer<Consumer<String>> go, long token) {
      if (looking != 0) {
        afterLook.add(() -> stand(go, token));
        return;
      }
      long mine = looking = ++looks;
      standing = true;
      metrics(css(height));
      run(done -> go.accept(answer -> {
        if (looking == mine) looked();
        done.accept(answer);
      }), token);
    }

    private void run(Consumer<Consumer<String>> go, long token) {
      boolean[] answered = {false};
      go.accept(answer -> {
        if (gone || answered[0]) return;
        answered[0] = true;
        inputRunning = false;
        emit(Mac.EV_INPUT, id, token, inputs.isEmpty() ? ++inputDone : 0, 0, answer);
        changed();
        nextInput();
      });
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
      if (looking != 0 && !standing && density != browser.density) {  // see Browser.density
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
      if (standing) {  // before the input's answer too: a tap may take the page to another
        standing = false;
        metrics(openHeight && !tall ? 1 : css(height));
      }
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
      tell(new Event[] {new Event(Mac.EV_FRAME, id, w, h, input, new String[0], spare -> decode(png, spare, w, h))});
      long mine = ++frame;
      after(1000, () -> {
        if (!gone && frame == mine) emit(Mac.EV_STILL, id, 0, 0, 0);
      });
      if (same) return;
      changedAt = System.nanoTime();
      measure();
    }
  }

  // ---------------------------------------------------------------- documents from the web

  /**
   * A tab nobody sees that gets a document before its page goes to it: while Chromium waits for a page's next document it answers no
   * script of the page there, and a server takes its time. As a tab it asks as a page does, with cookies, cache and referrer, and hears
   * of each redirect; its answer is stopped before it is shown. One document at a time.
   */
  private final class Scout {
    private String target, session = "";
    private List<Runnable> before = new ArrayList<>();
    private Page page;
    private Nav nav;           // null: it is told no more of it
    private boolean out, asked;
    private String held;       // the request that Chromium keeps for us
    private String from;       // the address asked for first
    private Runnable greeted;

    Scout() {
      browser.send("", "Target.createTarget", json("url", "about:blank", "background", true), made -> {
        target = made.result().optString("targetId");
        if (browser == null) return;
        browser.send("", "Target.attachToTarget", json("targetId", target, "flatten", true), at -> {
          session = at.result().optString("sessionId");
          if (browser == null || session.isEmpty()) return;
          scouts.put(session, this);
          send("Page.enable", null, null);
          send("Network.enable", null, null);
          send("Network.setBypassServiceWorker", json("bypass", true), null);
          send("Fetch.enable", json("handleAuthRequests", true, "patterns", new JSONArray().put(json("urlPattern", "*", "requestStage", "Request"))
              .put(json("urlPattern", "*", "requestStage", "Response"))), null);
          List<Runnable> now = before;
          before = null;
          now.forEach(Runnable::run);
        });
      });
    }

    private void send(String method, JSONObject params, Browser.Then then) {
      if (browser != null && scouts.get(session) == this) browser.send(session, method, params, then);
    }

    private void ready(Runnable r) {
      if (before != null) before.add(r);
      else r.run();
    }

    void hello(Runnable then) {
      greeted = then;
      ready(() -> navigate("http://" + PageProxy.HELLO + "/", ""));
    }

    void go(Page p, Nav n) {
      page = p;
      nav = n;
      asked = false;
      ready(() -> {
        if (nav == null) {
          rest();
          return;
        }
        if (p.userAgent != null) send("Emulation.setUserAgentOverride", json("userAgent", p.userAgent), null);
        navigate(n.url, n.referrer);
      });
    }

    private void navigate(String url, String referrer) {
      out = true;
      JSONObject p = json("url", url);
      if (web(referrer)) {
        Browser.put(p, "referrer", referrer);
        Browser.put(p, "referrerPolicy", "strictOriginWhenCrossOrigin");
      }
      send("Page.navigate", p, a -> {
        out = false;
        Nav n = nav;
        nav = null;
        held = null;
        if (n != null) {
          n.scout = null;
          if (a.error() != null) page.lost(n, "net", "net::ERR_INVALID_URL");
          else if (!a.result().optString("errorText").isEmpty()) page.lost(n, "net", a.result().optString("errorText"));
          else page.had(n, Reply.NONE);  // it went past us: the page gets it by itself
        }
        rest();
      });
    }

    /** Free for the next one. */
    private void rest() {
      if (greeted != null) {
        greeted.run();
        greeted = null;
      }
      page = null;
      if (scouts.get(session) == this) idleScouts.add(this);
    }

    /** What it is out for is not wanted any more. */
    void back() {
      if (nav == null) return;
      nav.scout = null;
      nav = null;
      if (held != null) give(held);
      held = null;
      if (out) send("Page.stopLoading", null, null);
    }

    private void give(String request) {
      send("Fetch.failRequest", json("requestId", request, "errorReason", "Aborted"), null);
    }

    void event(String method, JSONObject p) {
      if (!method.equals("Fetch.requestPaused")) return;
      String request = p.optString("requestId");
      if (greeted != null) {
        send("Fetch.continueRequest", json("requestId", request), null);
      } else if (nav == null || !p.optString("resourceType").equals("Document")) {
        give(request);
      } else if (p.has("responseErrorReason")) {
        send("Fetch.continueRequest", json("requestId", request), null);  // Page.navigate's answer has its name
      } else if (p.has("responseStatusCode")) {
        held = request;
        jar.settled(() -> {
          if (nav != null && request.equals(held)) answered(request, p);
        });
      } else {
        held = request;
        sends(request, p.optJSONObject("request"));
      }
    }

    private void sends(String request, JSONObject r) {
      Nav n = nav;
      String to = r.optString("url") + r.optString("urlFragment"), method = r.optString("method", "GET");
      n.url = to;
      if (n.file) {
        if (asked) {  // a server has led it there
          goOn(request, null);
          return;
        }
        asked = true;
        Page by = page;
        n.task = by.intercept(r, null, to, method, false, reply -> {
          if (nav != n) return;
          back();
          if (reply.body() == null) return;
          by.instead(n, reply.status(), reply.headers(), reply.body().length());
          reply.body().free();
        }, () -> {
          if (nav == n) goOn(request, null);
        });
        return;
      }
      if (asked) {
        String[] had = n.with;
        if (had != null && !sameSite(from, to)) n.with = null;
        JSONObject with = had == null ? null : json("headers", headers(r, had, n.with));
        redirected(n, method, () -> goOn(request, with));
        return;
      }
      asked = true;
      from = to;
      page.emit(Mac.EV_STARTED, page.id, n.of(), n.app != null ? n.app.token : 0, 0, to);  // now as a browser writes it
      if (!page.intercepts) page.emit(Mac.EV_RESOURCE, page.id, 0, 0, 0, r.optString("url"));
      Page by = page;
      n.appAsked = true;
      n.task = by.intercept(r, n.with, to, n.post != null ? "POST" : method, true, reply -> {
        if (nav != n) return;
        back();
        by.given(n, reply);
      }, () -> first(n, request, r));
    }

    private void first(Nav n, String request, JSONObject r) {
      if (nav != n) return;
      if (n.post == null && !n.validate && n.with == null) {
        goOn(request, null);
        return;
      }
      JSONArray headers = headers(r, n.with, n.with);
      if (n.validate) headers.put(json("name", "Cache-Control", "value", "max-age=0"));
      JSONObject with = json("headers", headers);
      if (n.post != null) {
        headers.put(json("name", "Content-Type", "value", n.post.type()));
        if (!n.post.origin().isEmpty()) headers.put(json("name", "Origin", "value", n.post.origin()));
        Browser.put(with, "method", "POST");
        Browser.put(with, "postData", Base64.getEncoder().encodeToString(n.post.body()));
      }
      goOn(request, with);
    }

    private void redirected(Nav n, String method, Runnable then) {
      n.redirected = true;
      n.resume = then;
      page.ask(n, Mac.GOES_MAIN | Mac.GOES_REDIRECT, method);
    }

    private void goOn(String request, JSONObject with) {
      if (!request.equals(held)) return;
      held = null;
      JSONObject p = with == null ? new JSONObject() : with;
      Browser.put(p, "requestId", request);
      send("Fetch.continueRequest", p, null);
    }

    private void answered(String request, JSONObject p) {
      Nav n = nav;
      int status = p.optInt("responseStatusCode");
      JSONArray headers = p.optJSONArray("responseHeaders");
      String to = value(headers, "Location");
      if (status >= 300 && status < 400 && status != 304 && !to.isEmpty()) {
        String scheme = scheme(to);
        if (!to.matches("(?i)[a-z][a-z0-9+.-]*:.*") || scheme.equals("http") || scheme.equals("https")) {
          goOn(request, null);
          return;
        }
        if (n.file) {
          back();
          return;
        }
        n.url = to;  // no address of the web: Chromium would only say that it failed
        redirected(n, "GET", () -> {
          Page by = page;
          back();
          by.lost(n, "net", "net::ERR_UNSAFE_REDIRECT");
        });
        return;
      }
      Page by = page;
      String length = value(headers, "Content-Length").trim();
      if (by.instead(n, status, headers, length.matches("\\d{1,18}") ? Long.parseLong(length) : -1)) {
        back();
        return;
      }
      JSONArray kept = new JSONArray();
      for (int i = 0; headers != null && i < headers.length(); i++) {
        JSONObject h = headers.optJSONObject(i);
        // The cookies are set, and the body comes as it is.
        if (!h.optString("name").matches("(?i)set-cookie|content-encoding|content-length|transfer-encoding|connection|keep-alive")) kept.put(h);
      }
      send("Fetch.takeResponseBodyAsStream", json("requestId", request), a -> {
        String stream = a.result().optString("stream");
        if (nav != n) {
          if (!stream.isEmpty()) close(stream);
          return;
        }
        if (stream.isEmpty()) {
          back();
          by.lost(n, "net", "net::ERR_FAILED");
          return;
        }
        if (n.post == null) after(ENDLESS_SECONDS * 1000L, () -> {
          if (nav != n) return;
          back();
          by.had(n, Reply.NONE);
        });
        read(n, stream, new java.io.ByteArrayOutputStream(), body -> {
          back();
          by.had(n, new Reply(status, kept, Body.of(body)));
        });
      });
    }

    private void read(Nav n, String stream, java.io.ByteArrayOutputStream so, Consumer<byte[]> then) {
      send("IO.read", json("handle", stream), a -> {
        if (nav != n) {
          close(stream);
          return;
        }
        String data = a.result().optString("data");
        so.writeBytes(a.result().optBoolean("base64Encoded") ? Base64.getDecoder().decode(data) : data.getBytes(StandardCharsets.UTF_8));
        if (a.error() == null && !a.result().optBoolean("eof")) read(n, stream, so, then);
        else {
          close(stream);
          then.accept(so.toByteArray());  // one that broke off is a page of what there is
        }
      });
    }

    /** Chromium keeps a stream until it is told, also one that has been read to its end. */
    private void close(String stream) {
      send("IO.close", json("handle", stream), null);
    }
  }

  /** A document that is still coming after this long is one that shows as it comes: its page asks for it once more, and waits for it itself. */
  private static final int ENDLESS_SECONDS = 5;

  /** What Chromium says it takes for a page. */
  private static final String DOCUMENT = "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7";

  private static String value(JSONArray headers, String name) {
    for (int i = 0; headers != null && i < headers.length(); i++) {
      JSONObject h = headers.optJSONObject(i);
      if (h != null && h.optString("name").equalsIgnoreCase(name)) return h.optString("value");
    }
    return "";
  }

  /** Whether a WebView shows it, or takes it for a file. Without a type Chromium looks for itself. */
  private static boolean shows(String mime) {
    return mime.isEmpty() || mime.startsWith("image/") || mime.startsWith("audio/") || mime.startsWith("video/") || mime.equals("multipart/related")
        || mime.startsWith("text/") && !mime.equals("text/csv") && !mime.equals("text/calendar") || mime.endsWith("+xml") || mime.endsWith("+json")
        || mime.matches("application/(xml|json|(x-)?(java|ecma)script)");
  }

  // ---------------------------------------------------------------- cookies

  /** The browser's cookies, for CookieManager. Between two browsers they are kept here. */
  private final class Jar implements ShadowSimCookieManager.Pages {
    private final List<Cookie> kept = new ArrayList<>();
    private final List<Cookie> refused = new ArrayList<>();  // by Chromium: the app's alone
    private boolean filled;
    boolean none, lost;

    void clear() {
      kept.clear();
      refused.clear();
      filled = lost = false;
    }

    void into(Browser b) {
      if (!filled && kept.isEmpty()) return;
      b.send("", "Storage.clearCookies", null, null);  // the profile has those with a date, as they were
      for (Cookie c : kept) put(b, c, false);
    }

    void from(Browser b, Runnable then) {
      b.send("", "Storage.getCookies", null, a -> {
        if (a.error() == null) {
          kept.clear();
          kept.addAll(cookies(a.result()));
        }
        then.run();
      });
    }

    private void put(Browser b, Cookie c, boolean gone) {
      JSONObject j = json("name", c.name(), "value", c.value(), "path", c.path(), "secure", c.secure(), "httpOnly", c.httpOnly(),
          "url", (c.secure() ? "https://" : "http://") + c.domain() + "/");
      if (!c.hostOnly()) Browser.put(j, "domain", "." + c.domain());
      // Chromium takes no None without Secure; Android does from an app that targets less than 12.
      if (!c.sameSite().isEmpty() && (c.secure() || !c.sameSite().equals("none"))) Browser.put(j, "sameSite", Character.toUpperCase(c.sameSite().charAt(0)) + c.sameSite().substring(1));
      if (gone) Browser.put(j, "expires", 1);
      else if (c.expiresAt() != Cookie.SESSION) Browser.put(j, "expires", c.expiresAt() / 1000.0);
      b.send("", "Storage.setCookies", json("cookies", new JSONArray().put(j)), a -> {
        if (a.error() == null || gone) return;
        refused.removeIf(c::replaces);
        refused.add(c);
      });
    }

    /** With those that only the app has, in place of the browser's older ones. */
    private void own(List<Cookie> all) {
      all.removeIf(old -> refused.stream().anyMatch(c -> c.replaces(old)));
      all.addAll(refused);
    }

    private void change(Cookie c, boolean gone) {
      run(() -> {
        refused.removeIf(c::replaces);
        if (browser != null) {
          put(browser, c, gone);
          return;
        }
        kept.removeIf(k -> k.name().equals(c.name()) && k.domain().equals(c.domain()) && k.hostOnly() == c.hostOnly() && k.path().equals(c.path()));
        if (!gone) kept.add(c);
      });
    }

    @Override public boolean set(Cookie c) {
      if (c.name().isEmpty()) return false;
      change(c, false);
      return true;
    }

    @Override public void delete(Cookie c) {
      change(c, true);
    }

    @Override public void accept(boolean accept) {
      run(() -> {
        none = !accept;
        if (none) empty();
        for (Page p : pages.values()) p.ready(() -> p.cookies(accept));
      });
    }

    private void empty() {
      kept.clear();
      if (browser != null) browser.send("", "Storage.clearCookies", null, null);
    }

    /** A server has set some, which this app's pages are not to have. */
    void answered(JSONObject p) {
      JSONObject h = none ? p.optJSONObject("headers") : null;
      if (h != null && (h.has("Set-Cookie") || h.has("set-cookie"))) empty();
    }

    /** What the last answer set is there, or gone again. */
    void settled(Runnable then) {
      if (!none || browser == null) then.run();
      else browser.send("", "Storage.clearCookies", null, a -> then.run());
    }

    @Override public void filled() {
      run(() -> filled = true);
    }

    @Override public All all() {
      java.util.concurrent.CompletableFuture<All> answer = new java.util.concurrent.CompletableFuture<>();
      run(() -> {
        if (lost) {
          lost = false;
          answer.complete(new All(List.of(), true));
        } else if (!filled) {
          answer.complete(null);
        } else if (browser == null) {
          List<Cookie> all = new ArrayList<>(kept);
          own(all);
          answer.complete(new All(all, false));
        } else {
          browser.send("", "Storage.getCookies", null, a -> {
            List<Cookie> all = a.error() != null ? null : cookies(a.result());
            if (all != null) own(all);
            answer.complete(all == null ? null : new All(all, false));
          });
        }
      });
      try {
        return answer.get(Mac.COOKIES_MS, TimeUnit.MILLISECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return null;
      } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
        return null;
      }
    }
  }

  private static List<Cookie> cookies(JSONObject result) {
    List<Cookie> all = new ArrayList<>();
    JSONArray them = result.optJSONArray("cookies");
    for (int i = 0; them != null && i < them.length(); i++) {
      JSONObject c = them.optJSONObject(i);
      String domain = c.optString("domain");
      boolean host = !domain.startsWith(".");
      double expires = c.optDouble("expires", -1);
      all.add(new Cookie(c.optString("name"), c.optString("value"), (host ? domain : domain.substring(1)).toLowerCase(Locale.ROOT), host, c.optString("path"), c.optBoolean("secure"),
          c.optBoolean("httpOnly"), c.optString("sameSite").toLowerCase(Locale.ROOT), c.optBoolean("session") || expires <= 0 ? Cookie.SESSION : (long) (expires * 1000)));
    }
    return all;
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
      // A form for a new window: Chromium opens none here, and does not say what the form sends.
      ;(function(KEY) {
        const D = document, real = HTMLFormElement.prototype.submit;
        const leaves = (f, by) => {
          const own = (name, plain) => by && by.hasAttribute('form' + name) ? by.getAttribute('form' + name) : plain;
          const base = D.querySelector('base[target]');
          const target = own('target', f.getAttribute('target') || base && base.target || '').toLowerCase();
          if (own('method', f.method).toLowerCase() !== 'post' || !target || /^_(self|top|parent)$/.test(target)) return false;
          if (target !== '_blank' && (target === window.name.toLowerCase() || [...D.querySelectorAll('iframe[name],frame[name]')].some(x => x.name.toLowerCase() === target))) return false;
          const url = new URL(own('action', f.getAttribute('action') || ''), D.baseURI).href, data = new FormData(f, by || null);
          const say = (type, bytes) => {
            let s = '';
            for (const b of new Uint8Array(bytes)) s += String.fromCharCode(b);
            D.dispatchEvent(new CustomEvent(KEY + '-form', {detail: JSON.stringify({k: 'gowindow', url, type, body: btoa(s), origin: location.origin})}));
          };
          if (own('enctype', f.enctype) === 'multipart/form-data') {
            const r = new Response(data);
            r.arrayBuffer().then(b => say(r.headers.get('content-type'), b));
          } else {
            say('application/x-www-form-urlencoded', new TextEncoder().encode(new URLSearchParams([...data].map(([k, v]) => [k, typeof v === 'string' ? v : v.name]))));
          }
          return true;
        };
        HTMLFormElement.prototype.submit = {submit() { if (!leaves(this)) real.call(this); }}.submit;
        addEventListener('submit', e => { if (!e.defaultPrevented && e.target.localName === 'form' && leaves(e.target, e.submitter)) e.preventDefault(); });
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
        const file = url => {  // the server is asked about one from here, and what the page made itself is looked at
          if (/^https?:/i.test(url)) return post(JSON.stringify({k: 'gofile', url}));
          const say = (size, type) => post(JSON.stringify({k: 'gosaved', url, size, type}));
          fetch(url).then(r => r.blob()).then(b => say(b.size, b.type), () => say(-1, ''));
        };
        navigation.addEventListener('navigate', e => {
          if (e.downloadRequest !== null && e.downloadRequest !== undefined && e.cancelable) {
            e.preventDefault();
            return file(e.destination.url);
          }
          if (pass !== null || e.hashChange || e.formData || e.downloadRequest !== null || !e.cancelable || e.destination.sameDocument) return;
          if (e.navigationType !== 'push' && e.navigationType !== 'replace') return;
          const replace = e.navigationType === 'replace';
          if (e.canIntercept) return post(JSON.stringify({k: 'going', replace}));
          e.preventDefault();
          post(JSON.stringify({k: 'goes', url: e.destination.url, replace}));
        });
        document.addEventListener(KEY + '-form', e => post(e.detail));
        document.addEventListener(KEY + '-stop', () => post(JSON.stringify({k: 'gone'})));
      })('@KEY@');
      """.replace("@KEY@", PageScripts.KEY).replace("@POST@", POST);
}
