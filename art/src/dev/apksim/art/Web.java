package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import dev.apksim.webview.Mac;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.Map;

/**
 * android.webkit.WebView. On opted-in Macs WebKit handles pages from memory. Otherwise plain markup shows
 * its text (kit's WebText). For every other page it says on the screen that it cannot, and reports the page as failed
 * to the WebViewClient, as a phone does for a page it cannot load.
 */
final class Web extends Box.Absolute {
  private static final String WEB = "Landroid/webkit/WebView;", REASON = "WebView pages are not supported by the ART engine";
  private Obj settings;
  private Obj client, chrome;
  private String url, title;
  private final Map<String, Object> scripts = new HashMap<>();
  private final java.util.List<Entry> history = new java.util.ArrayList<>();
  private int at = -1, color = 0xffffffff;
  Web(Vm vm, Obj peer) { super(vm, peer); skipDraw = false; }
  @Override void styled(Attrs a) { focusable = focusInTouch = true; super.styled(a); }

  static void hosts() {
    Hosts.host("Landroid/webkit/WebSettings;", Settings.class);
    Hosts.host(LIST, Pages.class);
    Hosts.host(ITEM, Page.class);
    Hosts.host("Landroid/webkit/WebView$HitTestResult;", Hit.class);
  }

  /** Remembers what the app sets. */
  static final class Settings implements Hosts.Attached {
    private final Vm vm;
    private final Obj peer;
    Settings(Vm vm, Obj peer) { this.vm = vm; this.peer = peer; }
    @Override public Obj peer() { return peer; }
    static String getDefaultUserAgent(Vm vm, Obj context) { return "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Mobile Safari/537.36"; }
  }

  private static final String LIST = "Landroid/webkit/WebBackForwardList;", ITEM = "Landroid/webkit/WebHistoryItem;";
  /** The pages a view has been to, as they were when asked. */
  static final class Pages implements Hosts.Attached {
    private final Vm vm;
    private final Obj peer;
    private java.util.List<String> all;
    private int at;
    Pages(Vm vm, Obj peer) { this.vm = vm; this.peer = peer; }
    @Override public Obj peer() { return peer; }
    private Obj of(java.util.List<String> all, int at) { this.all = java.util.List.copyOf(all); this.at = at; return peer; }
    int getSize() { return all.size(); }
    int getCurrentIndex() { return at; }
    Obj getCurrentItem() { return getItemAtIndex(at); }
    Obj getItemAtIndex(int i) {
      if (i < 0 || i >= all.size()) return null;
      Obj o = vm.allocate(ITEM);
      o.data = new Page(vm, o);
      ((Page) o.data).url = all.get(i);
      return o;
    }
  }
  static final class Page implements Hosts.Attached {
    private final Obj peer;
    private String url;
    Page(Vm vm, Obj peer) { this.peer = peer; }
    @Override public Obj peer() { return peer; }
    String getUrl() { return url; }
    String getOriginalUrl() { return url; }
    String getTitle() { return url; }
    Obj getFavicon() { return null; }
  }
  /** Nothing of a page is under a finger where there is no page. */
  static final class Hit implements Hosts.Attached {
    private final Obj peer;
    Hit(Vm vm, Obj peer) { this.peer = peer; }
    @Override public Obj peer() { return peer; }
    int getType() { return 0; }
    String getExtra() { return null; }
  }
  Obj getHitTestResult() { Obj o = vm.allocate("Landroid/webkit/WebView$HitTestResult;"); o.data = new Hit(vm, o); return o; }
  Obj copyBackForwardList() {
    Obj o = vm.allocate(LIST);
    Pages list = new Pages(vm, o);
    o.data = list;
    return list.of(history.stream().map(Entry::url).toList(), at);
  }
  Obj saveState(Obj out) {
    if (at < 0) return null;
    vm.call(out, "putStringArray", "(Ljava/lang/String;[Ljava/lang/String;)V", "webview.pages", (Object) history.stream().flatMap(e -> java.util.stream.Stream.of(e.url, e.base, e.html)).toArray(String[]::new));
    vm.call(out, "putInt", "(Ljava/lang/String;I)V", "webview.at", at);
    return copyBackForwardList();
  }
  Obj restoreState(Obj in) {
    Object pages = vm.call(in, "getStringArray", "(Ljava/lang/String;)[Ljava/lang/String;", "webview.pages");
    if (!(pages instanceof Object[] all) || all.length == 0) return null;
    history.clear();
    for (int i = 0; i + 2 < all.length; i += 3) history.add(new Entry((String) all[i], (String) all[i + 1], (String) all[i + 2]));
    at = Math.min(history.size() - 1, (int) vm.call(in, "getInt", "(Ljava/lang/String;)I", "webview.at"));
    go();
    return copyBackForwardList();
  }
  void findAllAsync(String text) {
    Object l = finds;
    if (l != null) vm.framework.loopers.postMain(() -> vm.call(l, "onFindResultReceived", "(IIZ)V", 0, 0, 1)); // no page holds it
  }
  int findAll(String text) { findAllAsync(text); return 0; }
  void findNext(boolean on) { findAllAsync(null); }
  void postVisualStateCallback(long id, Object callback) { vm.framework.loopers.postMain(() -> vm.call(callback, "onComplete", "(J)V", id)); }
  Obj getWebViewLooper() { return (Obj) vm.callStatic("Landroid/os/Looper;", "getMainLooper", "()Landroid/os/Looper;"); }
  Obj getWebViewRenderProcess() { return null; } // there is none
  static Obj getSafeBrowsingPrivacyPolicyUrl(Vm vm) { return GuestUri.parse("https://policies.google.com/privacy"); }
  /** No browser package is installed, so what it would add to an app is not found through this loader. */
  static Object getWebViewClassLoader(Vm vm) { return vm.call(vm.framework.app, "getClassLoader", "()Ljava/lang/ClassLoader;"); }
  static Obj getCurrentWebViewPackage(Vm vm) { return null; } // no WebView is installed

  Obj getSettings() {
    if (settings == null) { settings = vm.allocate("Landroid/webkit/WebSettings;"); settings.data = new Settings(vm, settings); }
    return settings;
  }
  /** Any setter and getter of WebSettings. */
  static Object setting(Vm vm, Obj self, String name, String desc, Object[] a) {
    if (name.startsWith("set") && a.length == 1) { Beans.set(self, name.substring(3), a[0]); return null; }
    if (name.equals("getUserAgentString")) { Object own = Beans.value(self, "UserAgentString", "Ljava/lang/String;"); return own != null ? own : Settings.getDefaultUserAgent(vm, null); }
    if ((name.startsWith("get") || name.startsWith("is")) && a.length == 0) return Beans.value(self, name.substring(name.startsWith("is") ? 2 : 3), desc.substring(desc.indexOf(')') + 1));
    return Hosts.NONE;
  }

  /** A page: its address, and its markup when that is here. */
  private record Entry(String url, String base, String html) {}
  private static final String TEXT = "Lcom/android/internal/WebText;", S = "Ljava/lang/String;";
  private View page;
  private Mac browser;
  private BufferedImage picture;
  private int progress = 100, contentHeight;
  private boolean scriptEnabled;
  private float downX, downY;

  private void closePage() {
    if (browser != null) browser.close();
    browser = null;
    picture = null;
    contentHeight = 0;
    progress = 100;
  }

  private void showHtml(String address, String html) {
    title = address;
    progress = 0;
    empty = false;
    String agent = (String) setting(vm, getSettings(), "getUserAgentString", "()" + S, new Object[0]);
    scriptEnabled = (int) Beans.value(settings, "JavaScriptEnabled", "Z") != 0;
    browser = new Mac(new Mac.Client() {
      @Override public void post(Runnable event) { vm.framework.loopers.postMain(event); }
      @Override public void picture(BufferedImage image) {
        picture = image;
        invalidate();
      }
      @Override public void finished(String name, int height) {
        contentHeight = height;
        title = name.isEmpty() ? address : name;
        progress = 100;
        if (chrome != null) {
          vm.call(chrome, "onProgressChanged", "(" + WEB + "I)V", peer, progress);
          vm.call(chrome, "onReceivedTitle", "(" + WEB + S + ")V", peer, title);
        }
        if (client != null) vm.call(client, "onPageFinished", "(" + WEB + S + ")V", peer, address);
      }
      @Override public void failed(String reason) {
        closePage();
        invalidate();
        System.err.println("[apksim] offline WebView: " + reason);
        if (client != null) {
          vm.call(client, "onReceivedError", "(" + WEB + "I" + S + S + ")V", peer, -1, reason, address);
          vm.call(client, "onPageFinished", "(" + WEB + S + ")V", peer, address);
        }
      }
    }, width > 0 ? width : vm.framework.width, height > 0 ? height : vm.framework.height, agent, html, scriptEnabled);
    invalidate();
  }

  @Override void onSizeChanged(int w, int h, int oldW, int oldH) {
    super.onSizeChanged(w, h, oldW, oldH);
    if (browser != null) browser.resize(w, h);
  }

  @Override void onDetachedFromWindow() {
    if (browser != null) browser.shown(false);
    super.onDetachedFromWindow();
  }

  @Override void onAttachedToWindow() {
    super.onAttachedToWindow();
    if (browser != null) browser.shown(isShown());
  }

  @Override void onVisibilityChanged(View changed, int visibility) {
    super.onVisibilityChanged(changed, visibility);
    if (browser != null) browser.shown(isShown());
  }

  @Override boolean onTouchEvent(Motion event) {
    if (browser == null) return super.onTouchEvent(event);
    if (event.action == 0) { downX = event.getX(); downY = event.getY(); }
    if (event.action == 1 && Math.hypot(event.getX() - downX, event.getY() - downY) < 16)
      browser.tap(event.getX(), event.getY());
    return true;
  }

  private void load(String next) {
    if (next == null) return;
    String[] parts = next.startsWith("data:text/") ? next.substring(5).split(",", 2) : null;
    String html = parts != null && parts.length == 2 ? markup(decode(parts[1]), parts[0], parts[0].endsWith(";base64") ? "base64" : null)
        : (String) vm.callStatic(TEXT, "read", "(Landroid/content/Context;" + S + ")" + S, context, next);
    load(new Entry(next, next, html));
  }
  private String markup(String data, String mime, String encoding) { return (String) vm.callStatic(TEXT, "data", "(" + S + S + S + ")" + S, data, mime, encoding); }
  /** The percent signs of a data URL. Text that is not one is left as it is. */
  private static String decode(String s) {
    if (s.indexOf('%') < 0) return s;
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    for (int i = 0; i < s.length();) {
      int code = s.charAt(i) == '%' && i + 2 < s.length() ? digits(s, i + 1) : -1;
      if (code >= 0) { out.write(code); i += 3; continue; }
      int end = s.offsetByCodePoints(i, 1);
      out.writeBytes(s.substring(i, end).getBytes(java.nio.charset.StandardCharsets.UTF_8));
      i = end;
    }
    return out.toString(java.nio.charset.StandardCharsets.UTF_8);
  }
  private static int digits(String s, int i) {
    int a = Character.digit(s.charAt(i), 16), b = Character.digit(s.charAt(i + 1), 16);
    return a < 0 || b < 0 ? -1 : a * 16 + b;
  }
  private void load(Entry next) {
    while (history.size() > at + 1) history.remove(history.size() - 1);
    history.add(next);
    at++;
    go();
  }
  private void go() {
    Entry entry = history.get(at);
    url = entry.url;
    String page = entry.base == null || entry.base.isEmpty() ? url : entry.base;
    closePage();
    if (vm.offlineWebView && entry.html != null) {
      if (client != null) vm.framework.loopers.postMain(() -> {
        if (client != null) vm.call(client, "onPageStarted", "(" + WEB + S + "Landroid/graphics/Bitmap;)V", peer, page, null);
      });
      showHtml(page, entry.html);
      return;
    }
    boolean shown = entry.html != null && (int) vm.callStatic(TEXT, "shows", "(" + S + ")Z", entry.html) != 0, blank = page.equals("about:blank") && entry.html == null;
    title = shown ? (String) vm.callStatic(TEXT, "title", "(" + S + ")" + S, entry.html) : page;
    if (title == null) title = page;
    if (this.page != null) { removeView(this.page); this.page = null; }
    if (shown) {
      this.page = (View) ((Obj) vm.callStatic(TEXT, "show", "(" + WEB + S + S + "I)Landroid/view/View;", peer, entry.html, entry.base, color)).data;
      Lp all = make();
      all.width = all.height = Lp.MATCH;
      addView(this.page, 0, all);
    } else if (!blank) System.err.println("W/apksim: " + REASON + ": " + page.substring(0, Math.min(200, page.length())));
    empty = blank;
    invalidate();
    String name = title;
    vm.framework.loopers.postMain(() -> {
      if (client != null) vm.call(client, "onPageStarted", "(" + WEB + S + "Landroid/graphics/Bitmap;)V", peer, page, null);
      if (chrome != null) vm.call(chrome, "onProgressChanged", "(" + WEB + "I)V", peer, 100);
      if (chrome != null && shown) vm.call(chrome, "onReceivedTitle", "(" + WEB + S + ")V", peer, name);
      if (client != null) {
        if (!shown && !blank) vm.call(client, "onReceivedError", "(" + WEB + "I" + S + S + ")V", peer, -1, REASON, page);
        vm.call(client, "onPageFinished", "(" + WEB + S + ")V", peer, page);
      }
    });
  }
  private boolean empty = true;
  void loadUrl(String u) {
    if (u != null && u.startsWith("javascript:")) evaluateJavascript(u.substring(11), null);
    else load(u);
  }
  void loadUrl(String u, Object headers) { loadUrl(u); }
  void postUrl(String u, byte[] body) { load(u); }
  void loadData(String data, String mime, String encoding) { load(new Entry("data:" + mime + "," + data, null, markup("base64".equals(encoding) ? data : decode(data), mime, encoding))); }
  void loadDataWithBaseURL(String base, String data, String mime, String encoding, String was) { load(new Entry(was == null || was.isEmpty() ? "about:blank" : was, base, markup(data, mime, null))); }
  void evaluateJavascript(String script, Object callback) {
    if (browser != null && scriptEnabled && script != null) {
      browser.evaluate(script, callback == null ? null : json -> vm.call(callback, "onReceiveValue", "(Ljava/lang/Object;)V", json));
      return;
    }
    if (callback != null) vm.framework.loopers.postMain(() -> vm.call(callback, "onReceiveValue", "(Ljava/lang/Object;)V", "null"));
  }
  void addJavascriptInterface(Object o, String name) {
    if (vm.offlineWebView) System.err.println("[apksim] offline WebView: JavaScript interfaces are unsupported");
    else scripts.put(name, o);
  }
  void removeJavascriptInterface(String name) { scripts.remove(name); }
  void setWebViewClient(Obj v) { client = v; }
  Obj getWebViewClient() { return client; }
  void setWebChromeClient(Obj v) { chrome = v; }
  Obj getWebChromeClient() { return chrome; }
  void setDownloadListener(Object v) {}
  private Object finds;
  void setFindListener(Object v) { finds = v; }
  String getUrl() { return url; }
  String getOriginalUrl() { return url; }
  String getTitle() { return title; }
  Obj getFavicon() { return null; }
  int getProgress() { return progress; }
  int getContentHeight() { return contentHeight; }
  float getScale() { return 2; }
  boolean canGoBack() { return at > 0; }
  boolean canGoForward() { return at < history.size() - 1; }
  boolean canGoBackOrForward(int n) { return at + n >= 0 && at + n < history.size(); }
  void goBack() { if (canGoBack()) { at--; go(); } }
  void goForward() { if (canGoForward()) { at++; go(); } }
  void goBackOrForward(int n) { if (canGoBackOrForward(n)) { at += n; go(); } }
  void reload() { if (at >= 0) go(); }
  void stopLoading() {}
  void clearCache(boolean files) {}
  void clearHistory() { if (at >= 0) { Entry now = history.get(at); history.clear(); history.add(now); at = 0; } }
  void clearFormData() {}
  void clearMatches() {}
  void clearSslPreferences() {}
  void freeMemory() {}
  void destroy() { closePage(); client = chrome = null; }
  void onPause() {}
  void onResume() {}
  void pauseTimers() {}
  void resumeTimers() {}
  void flingScroll(int x, int y) {}
  boolean pageUp(boolean top) { return false; }
  boolean pageDown(boolean bottom) { return false; }
  boolean zoomIn() { return false; }
  boolean zoomOut() { return false; }
  void setInitialScale(int v) {}
  void setNetworkAvailable(boolean v) {}
  void setRendererPriorityPolicy(int p, boolean waive) {}
  void setHorizontalScrollbarOverlay(boolean v) {}
  void setVerticalScrollbarOverlay(boolean v) {}
  static void setWebContentsDebuggingEnabled(boolean v) {}
  static void setDataDirectorySuffix(String v) {}
  @Override void setBackgroundColor(int c) { color = c; invalidate(); }
  @Override void onDraw(Obj canvas) {
    GuestCanvas c = (GuestCanvas) canvas.data;
    if (c.dry) return;
    c.draw(new java.awt.Rectangle(0, 0, width, height), new GuestCanvas.Ink(color));
    if (browser != null) {
      if (picture != null) c.host(g -> g.drawImage(picture, 0, 0, width, height, null));
      return;
    }
    if (empty || page != null) return;
    c.host(g -> {
      g.setColor(new java.awt.Color(0x757575));
      g.setFont(new java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.PLAIN, 28));
      var m = g.getFontMetrics();
      int y = Math.min(height / 2, 240);
      for (String line : new String[]{"Web page (not shown: no WebView in this engine)", url}) {
        while (line.length() > 8 && m.stringWidth(line) > width - 48) line = line.substring(0, line.length() - 4) + "\u2026";
        g.drawString(line, Math.max(24, (width - m.stringWidth(line)) / 2), y);
        y += 48;
      }
    });
  }
  @Override Object getAccessibilityClassName() { return "android.webkit.WebView"; }
}
