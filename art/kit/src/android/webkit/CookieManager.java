package android.webkit;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** The cookies of an app's WebViews, kept for this launch. */
public class CookieManager {
  private static final CookieManager ONE = new CookieManager();
  private static boolean files;

  private static final class Cookie {
    String name, value, domain, path;
    boolean whole, secure; // whole: only the host that set it
    long until = Long.MAX_VALUE;
    boolean session = true;
  }
  private final List<Cookie> all = new ArrayList<>();
  private boolean accept = true;
  private final java.util.Map<WebView, Boolean> others = new java.util.WeakHashMap<>();

  public CookieManager() {}
  public static CookieManager getInstance() { return ONE; }
  @Override protected Object clone() throws CloneNotSupportedException { throw new CloneNotSupportedException("doesn't implement Cloneable"); }

  public void setAcceptCookie(boolean value) { accept = value; }
  public boolean acceptCookie() { return accept; }
  public void setAcceptThirdPartyCookies(WebView view, boolean value) { others.put(view, value); }
  public boolean acceptThirdPartyCookies(WebView view) { return Boolean.TRUE.equals(others.get(view)); }
  public static boolean allowFileSchemeCookies() { return files; }
  public static void setAcceptFileSchemeCookies(boolean value) { files = value; }

  private static Uri address(String url) { return Uri.parse(url.contains("://") ? url : "http://" + url); }
  private static String host(Uri url) { return url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT); }

  public void setCookie(String url, String text) { put(url, text); }
  public void setCookie(String url, String text, ValueCallback<Boolean> done) { tell(done, put(url, text)); }

  private static void tell(ValueCallback<Boolean> done, boolean value) {
    if (done == null) return;
    Looper mine = Looper.myLooper();
    if (mine == null) throw new IllegalStateException("CookieManager.setCookie with a callback needs a thread with a Looper");
    new Handler(mine).post(() -> done.onReceiveValue(value));
  }

  private synchronized boolean put(String url, String text) {
    if (url == null || text == null) return false;
    Uri from = address(url);
    String host = host(from);
    String[] parts = text.split(";");
    Cookie c = new Cookie();
    int eq = parts[0].indexOf('=');
    c.name = eq < 0 ? "" : parts[0].substring(0, eq).trim();
    c.value = parts[0].substring(eq + 1).trim();
    if (host.isEmpty() || c.name.isEmpty() && c.value.isEmpty()) return false;
    c.domain = host;
    c.whole = true;
    String path = from.getPath() == null ? "" : from.getPath();
    c.path = path.lastIndexOf('/') <= 0 ? "/" : path.substring(0, path.lastIndexOf('/'));
    boolean aged = false;
    for (int i = 1; i < parts.length; i++) {
      eq = parts[i].indexOf('=');
      String key = (eq < 0 ? parts[i] : parts[i].substring(0, eq)).trim().toLowerCase(Locale.ROOT), value = eq < 0 ? "" : parts[i].substring(eq + 1).trim();
      switch (key) {
        case "domain":
          String domain = value.toLowerCase(Locale.ROOT);
          if (domain.startsWith(".")) domain = domain.substring(1);
          if (domain.isEmpty()) break;
          if (!host.equals(domain) && !host.endsWith("." + domain)) return false;
          c.domain = domain;
          c.whole = false;
          break;
        case "path": if (value.startsWith("/")) c.path = value; break;
        case "secure": c.secure = true; break;
        case "max-age":
          try {
            long seconds = Long.parseLong(value);
            c.until = seconds <= 0 ? 0 : System.currentTimeMillis() + Math.min(seconds, 400L * 86400) * 1000;
            c.session = false;
            aged = true;
          } catch (NumberFormatException e) { /* a bad attribute is ignored */ }
          break;
        case "expires":
          Date at = aged ? null : date(value);
          if (at != null) { c.until = at.getTime(); c.session = false; }
          break;
        default: // HttpOnly and SameSite say who may read it, and here only the app does
      }
    }
    if (c.secure && !"https".equalsIgnoreCase(from.getScheme())) return false;
    int at = all.size();
    for (int i = 0; i < all.size(); i++) {
      Cookie old = all.get(i);
      if (old.name.equals(c.name) && old.domain.equals(c.domain) && old.whole == c.whole && old.path.equals(c.path)) { all.remove(i); at = i; break; }
    }
    if (c.until > System.currentTimeMillis()) all.add(at, c);
    return true;
  }
  private static Date date(String text) {
    for (String format : new String[]{"EEE, dd MMM yyyy HH:mm:ss zzz", "EEE, dd-MMM-yy HH:mm:ss zzz", "EEE, dd-MMM-yyyy HH:mm:ss zzz", "EEE MMM dd HH:mm:ss yyyy"}) {
      SimpleDateFormat f = new SimpleDateFormat(format, Locale.US);
      f.setTimeZone(TimeZone.getTimeZone("GMT"));
      Date at = f.parse(text, new ParsePosition(0));
      if (at != null) return at;
    }
    return null;
  }

  public synchronized String getCookie(String url) {
    Uri to = address(url);
    String host = host(to), path = to.getPath() == null || to.getPath().isEmpty() ? "/" : to.getPath();
    removeExpiredCookie();
    List<Cookie> found = new ArrayList<>();
    for (Cookie c : all) {
      if (c.whole ? !host.equals(c.domain) : !host.equals(c.domain) && !host.endsWith("." + c.domain)) continue;
      if (!path.equals(c.path) && !path.startsWith(c.path.endsWith("/") ? c.path : c.path + "/")) continue;
      if (c.secure && !"https".equalsIgnoreCase(to.getScheme())) continue;
      int at = found.size();
      while (at > 0 && found.get(at - 1).path.length() < c.path.length()) at--; // the most specific first
      found.add(at, c);
    }
    if (found.isEmpty()) return null;
    StringBuilder out = new StringBuilder();
    for (Cookie c : found) out.append(out.length() == 0 ? "" : "; ").append(c.name.isEmpty() ? "" : c.name + "=").append(c.value);
    return out.toString();
  }
  public synchronized boolean hasCookies() { return !all.isEmpty(); }
  public synchronized void removeSessionCookie() { all.removeIf(c -> c.session); }
  public synchronized void removeSessionCookies(ValueCallback<Boolean> done) {
    boolean some = all.removeIf(c -> c.session);
    tell(done, some);
  }
  public synchronized void removeAllCookie() { all.clear(); }
  public synchronized void removeAllCookies(ValueCallback<Boolean> done) {
    boolean some = !all.isEmpty();
    all.clear();
    tell(done, some);
  }
  public synchronized void removeExpiredCookie() {
    long now = System.currentTimeMillis();
    all.removeIf(c -> c.until <= now);
  }
  public void flush() {} // there is no file to write them to
}
