package dev.apksim;

import java.io.File;

/**
 * The Chromium a WebView's pages are shown with on Linux where WebKitGTK is not (dev.apksim.webview.Chromium; docs/internals/webview.md): one that is
 * on the machine already, as apksim brings none. Apart from the engine, as every launch asks whether there is one
 * (SimRunner) and a launch without a page loads nothing of dev.apksim.webview.
 *
 * <p>In this order: {@code -Dapksim.webview.chromium} or {@code APKSIM_CHROMIUM}, taken as given; chrome-headless-shell,
 * which needs less memory, then Chromium or Chrome, on the PATH; and the newest build in Playwright's folders.
 */
public final class ChromiumPath {
  private ChromiumPath() {}

  private static final String[] NAMES = {"chrome-headless-shell", "headless_shell", "chromium", "chromium-browser", "google-chrome", "google-chrome-stable", "chrome"};
  private static final String[][] PLAYWRIGHT = {
      {"chromium_headless_shell-", "chrome-headless-shell-linux64/chrome-headless-shell", "chrome-linux/headless_shell"},
      {"chromium-", "chrome-linux64/chrome", "chrome-linux/chrome"}};

  private static File found;
  private static boolean looked;

  /** Whether the user names one, whatever else could show pages. */
  public static boolean named() {
    return given() != null;
  }

  private static String given() {
    String given = System.getProperty("apksim.webview.chromium");
    if (given == null || given.isBlank()) given = System.getenv("APKSIM_CHROMIUM");
    return given == null || given.isBlank() ? null : given;
  }

  /** Null: there is none. */
  public static synchronized File find() {
    if (!looked) found = look();
    looked = true;
    return found;
  }

  private static File look() {
    String given = given();
    if (given != null) {
      File f = runs(new File(given));
      if (f == null) System.err.println("[apksim] webview: " + given + " (APKSIM_CHROMIUM) is no program that can be run: a WebView stays empty");
      return f;
    }
    String path = System.getenv("PATH");
    String[] dirs = path == null ? new String[0] : path.split(File.pathSeparator);
    for (String name : NAMES) {
      for (String dir : dirs) {
        File f = dir.isEmpty() ? null : runs(new File(dir, name));
        if (f != null) return f;
      }
    }
    String home = System.getenv("HOME");
    String[] roots = {System.getenv("PLAYWRIGHT_BROWSERS_PATH"), home == null ? null : home + "/.cache/ms-playwright", "/opt/pw-browsers"};
    for (String[] kind : PLAYWRIGHT) {
      for (String root : roots) {
        File f = root == null || root.isBlank() ? null : newest(new File(root), kind);
        if (f != null) return f;
      }
    }
    return null;
  }

  private static File runs(File f) {
    return f.isFile() && f.canExecute() ? f : null;
  }

  private static File newest(File root, String[] kind) {
    String[] names = root.list();
    File best = null;
    long most = -1;
    for (int i = 0; names != null && i < names.length; i++) {
      if (!names[i].startsWith(kind[0])) continue;
      long n;
      try {
        n = Long.parseLong(names[i].substring(kind[0].length()));
      } catch (NumberFormatException e) {
        continue;
      }
      for (int k = 1; k < kind.length && n > most; k++) {
        File f = runs(new File(root, names[i] + "/" + kind[k]));
        if (f == null) continue;
        best = f;
        most = n;
      }
    }
    return best;
  }
}
