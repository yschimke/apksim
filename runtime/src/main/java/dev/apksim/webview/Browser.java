package dev.apksim.webview;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * A headless Chromium of its own for {@link Chromium}, driven over its DevTools protocol on a pipe
 * (--remote-debugging-pipe): no port that another process could connect to, and it ends by itself when this process does.
 * Its profile is a folder in the run's scratch, the caller's, so that the next browser has what pages kept. Answers and events are handed to one thread, the caller's `on`.
 */
final class Browser {
  /** An event of the page whose session it is ("" for the browser's own). */
  interface Events {
    void event(String session, String method, JSONObject params);
  }

  /** What a command was answered. `error` is null when it was done; `data` is the result's "data", decoded, if it was asked for as such. */
  record Answer(JSONObject result, String error, byte[] data) {}

  interface Then {
    void answer(Answer a);
  }

  /** -Dapksim.webview.trace=true: all that is said to the browser and by it, on stderr. */
  private static final boolean TRACE = Boolean.getBoolean("apksim.webview.trace");

  private static void trace(String way, String message) {
    System.err.println("[webview] " + System.nanoTime() / 1_000_000 % 1_000_000 + way + message.substring(0, Math.min(400, message.length())));
  }

  private record Asked(Then then, boolean data) {}

  /**
   * Of the screen it believes to have. To take a picture of a page with another density it scales the page for a moment, and a click
   * meanwhile comes to the wrong place in it.
   */
  final float density;
  private final Process process;
  private final OutputStream out;
  private final Path log;
  private final Map<Integer, Asked> asked = new ConcurrentHashMap<>();
  private final AtomicInteger ids = new AtomicInteger();
  private final Executor on;
  private final Events events;
  private final Runnable gone;
  private volatile boolean closed;

  /** Its way to the web: PageProxy's port, and the key of that one's certificates, as Chromium wants it named. */
  record Way(int port, String key) {
    static final Way NONE = new Way(1, "");  // nothing listens there
  }

  static Path profile() throws IOException {
    String scratch = System.getenv("APKSIM_SCRATCH");
    if (scratch == null || scratch.isEmpty()) scratch = System.getProperty("java.io.tmpdir");
    return Files.createTempDirectory(Files.createDirectories(Path.of(scratch)), "webview-");
  }

  /** `gone`: it has ended by itself. */
  Browser(File binary, float density, Path profile, Way way, Executor on, Events events, Runnable gone) throws IOException {
    this.density = density;
    this.on = on;
    this.events = events;
    this.gone = gone;
    log = profile.resolve("browser.log");
    List<String> command = new ArrayList<>(List.of("/bin/sh", "-c", "exec \"$0\" \"$@\" 3<&0 4>&1 </dev/null >&2"));
    command.addAll(command(binary, density, profile, way, System.getProperty("user.name", "").equals("root")));
    ProcessBuilder b = new ProcessBuilder(command).redirectError(log.toFile());
    for (String own : List.of("LD_LIBRARY_PATH", "LD_PRELOAD", "JAVA_TOOL_OPTIONS")) b.environment().remove(own);
    process = b.start();
    out = process.getOutputStream();
    Thread t = new Thread(this::read, "apksim-webview-browser");
    t.setDaemon(true);
    t.start();
  }

  /**
   * One process for all pages of an origin's (no site isolation, as in Android's WebView), which also keeps each page's frames in
   * its one session. It looks no name up and goes to PageProxy for every address, this machine's own too. That one wants a password, which
   * {@link Chromium} gives once the app's pages have the web: until then whatever does not come through Fetch, where it is refused, ends there
   * (sockets, prefetching). A certificate is good if the machine's roots say so, or if its key is the proxy's.
   */
  private static List<String> command(File binary, float density, Path profile, Way way, boolean root) {
    List<String> c = new ArrayList<>(List.of(binary.getPath(), "--headless", "--remote-debugging-pipe", "--user-data-dir=" + profile,
        "--no-first-run", "--no-default-browser-check", "--disable-background-networking", "--disable-sync", "--disable-component-update", "--disable-default-apps",
        "--disable-extensions", "--disable-dev-shm-usage", "--password-store=basic", "--mute-audio", "--hide-scrollbars", "--disable-smooth-scrolling",
        "--touch-events=enabled", "--disable-background-timer-throttling", "--disable-renderer-backgrounding", "--disable-backgrounding-occluded-windows",
        "--force-color-profile=srgb", "--force-device-scale-factor=" + density, "--block-new-web-contents", "--disable-site-isolation-trials",
        "--disable-features=BackForwardCache,IsolateOrigins,site-per-process,IsolateSandboxedIframes,SuppressDifferentOriginSubframeJSDialogs,Translate,MediaRouter,OptimizationHints",
        "--proxy-server=http://127.0.0.1:" + way.port(), "--proxy-bypass-list=<-loopback>", "--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE 127.0.0.1",
        "--ignore-certificate-errors-spki-list=" + way.key(), "--webrtc-ip-handling-policy=disable_non_proxied_udp",
        "--force-webrtc-ip-handling-policy=disable_non_proxied_udp", "--test-third-party-cookie-phaseout",  // no cookies of other sites, as Android has it by default
        "--allow-file-access-from-files", "--blink-settings=defaultTextEncodingName=UTF-8"));  // PageScripts.NO_READING takes the first back
    if (root || "1".equals(System.getenv("APKSIM_CHROMIUM_NO_SANDBOX"))) c.add("--no-sandbox");  // it does not start as root with it
    c.add("about:blank");
    return c;
  }

  void send(String session, String method, JSONObject params, Then then) {
    send(session, method, params, false, then);
  }

  /** `data`: the result is one string of base64, which may be long: decoded without making a JSON object of it. */
  void send(String session, String method, JSONObject params, boolean data, Then then) {
    int id = ids.incrementAndGet();
    JSONObject m = json("id", id, "method", method, "params", params == null ? new JSONObject() : params);
    if (!session.isEmpty()) put(m, "sessionId", session);
    if (then != null) asked.put(id, new Asked(then, data));
    if (TRACE) trace(" > ", m.toString());
    byte[] bytes = (m + "\0").getBytes(StandardCharsets.UTF_8);
    try {
      synchronized (out) {
        out.write(bytes);
        out.flush();
      }
    } catch (IOException e) {
      asked.remove(id);
      if (then != null) on.execute(() -> then.answer(new Answer(new JSONObject(), "the browser has ended", null)));
    }
  }

  /** With `body` as its "body", in base64: written as it is encoded, as it may be of many megabytes. */
  void send(String session, String method, JSONObject params, Body body, Then then) {
    int id = ids.incrementAndGet();
    JSONObject m = json("id", id, "method", method, "sessionId", session);
    if (then != null) asked.put(id, new Asked(then, false));
    if (TRACE) trace(" > ", m + " " + params + " and " + body.length() + " bytes");
    String all = m.toString(), first = all.substring(0, all.length() - 1) + ",\"params\":", with = params.toString();
    try {
      synchronized (out) {
        out.write((first + with.substring(0, with.length() - 1) + ",\"body\":\"").getBytes(StandardCharsets.UTF_8));
        try (OutputStream base64 = Base64.getEncoder().wrap(new FilterOutputStream(out) {
          @Override public void write(byte[] b, int from, int length) throws IOException {
            out.write(b, from, length);
          }

          @Override public void close() {}  // the end of this body, not of the pipe
        })) {
          body.writeTo(base64);
        }
        out.write("\"}}\0".getBytes(StandardCharsets.UTF_8));
        out.flush();
      }
    } catch (IOException e) {
      asked.remove(id);
      if (then != null) on.execute(() -> then.answer(new Answer(new JSONObject(), "the browser has ended", null)));
    }
  }

  private void read() {
    try (InputStream in = process.getInputStream()) {
      ByteArrayOutputStream message = new ByteArrayOutputStream(1 << 16);
      byte[] buffer = new byte[1 << 16];
      for (int n; (n = in.read(buffer)) > 0;) {
        int from = 0;
        for (int i = 0; i < n; i++) {
          if (buffer[i] != 0) continue;
          message.write(buffer, from, i - from);
          from = i + 1;
          receive(message.toByteArray());
          message.reset();
        }
        message.write(buffer, from, n - from);
      }
    } catch (IOException e) {
      // it has ended
    }
    boolean own = closed;
    closed = true;
    for (Integer id : asked.keySet()) {
      Asked a = asked.remove(id);
      if (a != null) on.execute(() -> a.then().answer(new Answer(new JSONObject(), "the browser has ended", null)));
    }
    if (!own) on.execute(gone);
  }

  private static final byte[] DATA = "\"data\":\"".getBytes(StandardCharsets.US_ASCII);

  private void receive(byte[] message) {
    if (TRACE) trace(" < ", new String(message, 0, Math.min(message.length, 400), StandardCharsets.UTF_8));
    try {
      // {"id":12,"result":{"data":"...: an answer always begins with its id.
      if (message.length > 6 && message[1] == '"' && message[2] == 'i' && message[3] == 'd') {
        int id = 0;
        for (int i = 6; i < message.length && message[i] >= '0' && message[i] <= '9'; i++) id = id * 10 + message[i] - '0';
        Asked a = asked.get(id);
        if (a != null && a.data()) {
          int at = -1;
          for (int i = 6; i < Math.min(80, message.length - DATA.length) && at < 0; i++) {
            if (java.util.Arrays.equals(message, i, i + DATA.length, DATA, 0, DATA.length)) at = i + DATA.length;
          }
          if (at > 0) {
            int end = at;
            while (message[end] != '"') end++;
            byte[] data = java.util.Base64.getDecoder().decode(java.nio.ByteBuffer.wrap(message, at, end - at).slice()).array();
            asked.remove(id);
            on.execute(() -> a.then().answer(new Answer(new JSONObject(), null, data)));
            return;
          }
        }
      }
      JSONObject m = new JSONObject(new String(message, StandardCharsets.UTF_8));
      if (m.has("id")) {
        Asked a = asked.remove(m.getInt("id"));
        if (a == null) return;
        JSONObject error = m.optJSONObject("error"), result = m.optJSONObject("result");
        on.execute(() -> a.then().answer(new Answer(result == null ? new JSONObject() : result, error == null ? null : error.optString("message", "error"), null)));
      } else {
        JSONObject params = m.optJSONObject("params");
        on.execute(() -> events.event(m.optString("sessionId"), m.optString("method"), params == null ? new JSONObject() : params));
      }
    } catch (JSONException | IllegalArgumentException e) {
      System.err.println("[apksim] webview: a message of the browser's could not be read: " + e);
    }
  }

  /** Ends it, once it has written what pages keep. */
  void close() {
    closed = true;
    send("", "Browser.close", null, null);
    try {
      if (process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) return;
      process.destroy();
      if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly().waitFor(2, java.util.concurrent.TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      process.destroyForcibly();
    }
  }

  /** The end of what it wrote, for one that ended. */
  String said() {
    try {
      String all = Files.readString(log, StandardCharsets.ISO_8859_1).strip();
      return all.substring(Math.max(0, all.length() - 600));
    } catch (IOException e) {
      return "";
    }
  }

  // ---------------------------------------------------------------- org.json without its checked exception

  static JSONObject json(Object... keysAndValues) {
    JSONObject o = new JSONObject();
    for (int i = 0; i < keysAndValues.length; i += 2) put(o, (String) keysAndValues[i], keysAndValues[i + 1]);
    return o;
  }

  static void put(JSONObject o, String key, Object value) {
    try {
      o.put(key, value);
    } catch (JSONException e) {
      throw new IllegalArgumentException(e);
    }
  }
}
