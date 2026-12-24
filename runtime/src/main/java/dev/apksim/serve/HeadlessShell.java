package dev.apksim.serve;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.Writer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * `apksim os --headless`: several apps on one device with no window, for tests, agents and CI (docs/multi-app.md
 * "Without a window"). It is the system process that native/shell.m is on a Mac, with the same protocol to the apps
 * (dev.apksim.SystemLink) and the same names on its control port, and none of the drawing: which app is in front, the
 * apps' starts and ends, and the intents, results, bindings and broadcasts between them.
 *
 * <p>All state is read and changed on {@link #main}; the apps' outputs and the control connections are read on threads of
 * their own, which hand over to it.
 */
public final class HeadlessShell {
  private static final String MARK = "[apksim] system: ";
  private static final Pattern PORT = Pattern.compile("\\[apksim] control port (\\d+)");
  private static final Pattern HTTP = Pattern.compile("\\s*\\S+\\s+\\S+\\s+HTTP/\\d.*");  // as Control.looksLikeHttp
  private static final String USAGE = "usage: apksim os --headless [--control PORT|auto] APP.apk [APP.apk...] [-- LAUNCH OPTIONS for every app]";
  /** How long a command for an app waits for it to start: a cold launch on a busy machine takes tens of seconds. */
  private static final int START_MS = 180_000;

  private enum State { STOPPED, STARTING, RUNNING }

  /** An app of the device: one instance while it runs. */
  private static final class App {
    final String key;
    final String apk;
    State state = State.STOPPED;
    boolean background;
    int port;
    Process process;
    /** The app whose intent opened this one: Back out of it, or its result, returns there. */
    App caller;
    /** Commands for it once it is up. */
    final List<String> waiting = new ArrayList<>();
    /** Sends it commands in order, on a connection of its own. */
    Sender sender;
    long resumedAt;

    App(String key, String apk) {
      this.key = key;
      this.apk = apk;
    }
  }

  private record Request(App from, String id, App to) {}

  private record Binding(App from, String id, App to, boolean provider) {}

  private final String launcher;
  private final Path logs;
  private final List<String> options;
  private final List<App> apps = new ArrayList<>();
  private final Map<Integer, Request> requests = new HashMap<>();
  private final Map<Integer, Binding> bindings = new HashMap<>();
  private final List<LinkedBlockingQueue<String>> watchers = new CopyOnWriteArrayList<>();
  private final ScheduledExecutorService main = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "shell"));
  private final ExecutorService aside = Executors.newCachedThreadPool(HeadlessShell::daemon);
  private int lastToken;
  private App front;
  private String lastState = "";
  private boolean quitting;

  private HeadlessShell(String launcher, Path logs, List<String> apks, List<String> options) {
    this.launcher = launcher;
    this.logs = logs;
    this.options = options;
    for (String apk : apks) {
      String name = Path.of(apk).getFileName().toString().replaceFirst("\\.apk$", "").replaceAll("[\\s:,=]", "-");
      String key = name;
      for (int n = 2; named(key) != null; n++) key = name + "-" + n;
      apps.add(new App(key, apk));
    }
  }

  private static Thread daemon(Runnable r) {
    Thread t = new Thread(r, "shell-io");
    t.setDaemon(true);
    return t;
  }

  public static void main(String[] args) throws IOException {
    String control = "auto";
    List<String> apks = new ArrayList<>(), options = new ArrayList<>();
    for (int i = 0; i < args.length; i++) {
      if (args[i].equals("--")) {
        options.addAll(Arrays.asList(args).subList(i + 1, args.length));
        break;
      }
      if (args[i].equals("--control") && i + 1 < args.length) control = args[++i];
      else if (args[i].startsWith("-")) fail("unknown option " + args[i] + "\n" + USAGE);
      else apks.add(args[i]);
    }
    if (apks.isEmpty() || !control.matches("auto|\\d{1,5}")) fail(USAGE);
    List<String> real = new ArrayList<>();
    for (String apk : apks) {
      if (!Files.exists(Path.of(apk))) fail("no such file: " + apk);
      real.add(Path.of(apk).toAbsolutePath().normalize().toString());
    }
    for (String o : options) {
      if (o.equals("--control") || o.equals("--window") || o.equals("--instrument")) fail(o + " is not for the apps of `os --headless`");
    }
    Path logs = Path.of(System.getProperty("apksim.state"), "cache", "shell", "headless-" + ProcessHandle.current().pid());
    Files.createDirectories(logs);
    HeadlessShell shell = new HeadlessShell(System.getProperty("apksim.root") + "/apksim", logs, real, options);
    ServerSocket server = new ServerSocket(control.equals("auto") ? 0 : Integer.parseInt(control), 16, InetAddress.getLoopbackAddress());
    Runtime.getRuntime().addShutdownHook(new Thread(shell::endAll));
    shell.main.scheduleWithFixedDelay(shell::poll, 500, 500, TimeUnit.MILLISECONDS);
    System.out.println("[apksim] control port " + server.getLocalPort());
    System.out.println("[apksim] os: " + shell.apps.size() + " apps, logs in " + logs);
    while (true) {
      Socket s = server.accept();
      daemon(() -> shell.serve(s)).start();
    }
  }

  private static void fail(String why) {
    System.err.println("apksim os: " + why);
    System.exit(2);
  }

  // ---------------------------------------------------------------------------------------------- the control port

  private void serve(Socket s) {
    try (s; BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
        PrintStream out = new PrintStream(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
      s.setTcpNoDelay(true);
      String line = in.readLine();
      if (line == null || HTTP.matcher(line).matches()) return;  // a page in a browser can POST to a loopback port
      for (; line != null; line = in.readLine()) {
        line = line.trim();
        if (line.isEmpty()) continue;
        if (line.equals("watch")) {
          watch(out);
          return;
        }
        boolean checked = line.startsWith("checked ");
        if (!checked) {
          out.println(command(line));
          continue;
        }
        String own = own(line.substring(8).trim());
        out.println(own != null ? (own.startsWith("error") ? "failed " : "ok ") + own : forward(line));
      }
    } catch (IOException e) {
      // the client went
    }
  }

  private String command(String line) {
    String own = own(line);
    return own != null ? own : forward(line);
  }

  /** The shell's own commands, or null for one that is the front app's. */
  private String own(String line) {
    String[] w = line.split("\\s+", 2);
    String rest = w.length > 1 ? w[1].trim() : "";
    return switch (w[0]) {
      case "state" -> on(this::state);
      case "home" -> on(() -> {
        goHome();
        return "ok";
      });
      case "back" -> back();
      case "open", "close" -> on(() -> {
        App a = named(rest);
        if (a == null) return "error: no app " + rest;
        if (w[0].equals("close")) {
          close(a);
        } else {
          a.caller = null;
          open(a);
        }
        return "ok";
      });
      case "app" -> {
        String[] to = rest.split("\\s+", 2);
        App a = on(() -> named(to[0]));
        yield a == null || to.length < 2 ? "error: usage: app NAME|N COMMAND; the apps are in `state`" : ask(a, to[1]);
      }
      case "quit" -> {
        daemon(() -> System.exit(0)).start();
        yield "ok";
      }
      default -> null;
    };
  }

  private <T> T on(Callable<T> work) {
    try {
      return main.submit(work).get();
    } catch (InterruptedException | ExecutionException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Any other command is the front app's: `tap`, `nodes`, `shot`, as on an instance's own port. */
  private String forward(String line) {
    App a = on(() -> front);
    if (a == null) return (line.startsWith("checked ") ? "failed " : "") + "error: no app is in front (`open NAME`, or `app NAME COMMAND`)";
    return ask(a, line);
  }

  /** An app's answer to a command, once it is up. Streams (`stream`, `logwatch`) are asked of the app's own port. */
  private String ask(App a, String line) {
    for (long end = System.nanoTime() + START_MS * 1_000_000L; ; ) {
      int port = on(() -> a.state == State.RUNNING ? a.port : a.state == State.STARTING ? 0 : -1);
      if (port < 0) return "error: " + a.key + " is not running";
      if (port > 0) {
        try {
          return ctl(port, line, 0);
        } catch (IOException e) {
          return "error: " + a.key + ": " + e.getMessage();
        }
      }
      if (System.nanoTime() > end) return "error: " + a.key + " did not start";
      sleep(50);
    }
  }

  /** `watch`: this connection gets the state now and at each change, until it closes. */
  private void watch(PrintStream out) {
    LinkedBlockingQueue<String> lines = new LinkedBlockingQueue<>();
    on(() -> {
      lines.add(state());
      return watchers.add(lines);
    });
    try {
      while (!out.checkError()) {
        String line = lines.poll(5, TimeUnit.SECONDS);
        out.println(line == null ? "" : line);  // an empty one finds out that the client went
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      watchers.remove(lines);
    }
  }

  /** As the Mac's shell answers it: `mode=app front=KEY apps=KEY:STATE:PORT:0,...`. */
  private String state() {
    List<String> out = new ArrayList<>();
    for (App a : apps) {
      String st = a.state == State.STOPPED ? "stopped" : a.state == State.STARTING ? "starting" : a.background ? "background" : "running";
      out.add(a.key + ":" + st + ":" + a.port + ":0");
    }
    return "mode=" + (front == null ? "home front=-" : "app front=" + front.key) + " apps=" + String.join(",", out) + " shade=closed";
  }

  private void changed() {
    String now = state();
    if (now.equals(lastState)) return;
    lastState = now;
    for (LinkedBlockingQueue<String> w : watchers) w.add(now);
  }

  private App named(String name) {
    if (name.matches("\\d{1,4}")) return Integer.parseInt(name) < apps.size() ? apps.get(Integer.parseInt(name)) : null;
    for (App a : apps) if (a.key.equals(name)) return a;
    return null;
  }

  // ---------------------------------------------------------------------------------------------- the front app

  private void open(App a) {
    App old = front;
    if (old != null && old != a) background(old);
    front = a;
    if (a.state == State.STOPPED) launch(a);
    else if (a.state == State.RUNNING && a.background) resume(a);
    a.background = false;
    changed();
  }

  private void goHome() {
    if (front != null) background(front);
    front = null;
    changed();
  }

  private void background(App a) {
    if (a.background) return;
    a.background = true;
    send(a, "home");  // one that is still starting is sent it once it is up (attach)
  }

  private void resume(App a) {
    a.resumedAt = System.nanoTime();
    send(a, "resume");
  }

  /** Back, and the answer once the app has taken it: out of its last activity, home or the app that opened it is there. */
  private String back() {
    App a = on(() -> front);
    if (a == null) return "ok";
    String answer = ask(a, "back");
    for (int ms = 40; ms <= 640 && on(() -> front) == a; ms *= 2) {
      sleep(ms);
      left(a);
    }
    return answer;
  }

  private void poll() {
    App a = front;
    if (a != null && a.state == State.RUNNING) aside.execute(() -> left(a));
  }

  /** Whether the front app put its own task back (Back on its root activity, moveTaskToBack): what was under it shows. */
  private void left(App a) {
    int port = on(() -> a.state == State.RUNNING ? a.port : 0);
    if (port == 0) return;
    long asked = System.nanoTime();
    String bars;
    try {
      bars = ctl(port, "sysbars", 2000);
    } catch (IOException e) {
      return;
    }
    if (!bars.contains("hidden=home")) return;
    on(() -> {
      // (One read before a `resume` had its effect says nothing: that goes on another connection.)
      if (front != a || a.background || asked - a.resumedAt < 1_000_000_000L) return null;
      a.background = true;
      App caller = a.caller;
      a.caller = null;
      front = null;
      if (caller != null && caller.state == State.RUNNING) open(caller);
      changed();
      return null;
    });
  }

  // ---------------------------------------------------------------------------------------------- starts and ends

  private void launch(App a) {
    if (quitting) return;
    a.state = State.STARTING;
    a.background = false;
    List<String> cmd = new ArrayList<>(List.of(launcher, "--headless", "--control", "auto"));
    cmd.addAll(options);
    // The other apps, known to this one from its first line (`system peer` reaches it only after its onCreate).
    for (App o : apps) if (o != a && !o.apk.equals(a.apk)) cmd.addAll(List.of("--peer", o.apk));
    cmd.add(a.apk);
    Process p;
    try {
      p = new ProcessBuilder(cmd).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null"))).redirectErrorStream(true).start();
    } catch (IOException e) {
      System.out.println("[apksim] os: cannot start " + a.key + ": " + e.getMessage());
      ended(a, null);
      return;
    }
    a.process = p;
    daemon(() -> read(a, p)).start();
  }

  /** An instance's output: to its log, and read for its control port, what it asks of the system, and its end. */
  private void read(App a, Process p) {
    try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
        Writer log = Files.newBufferedWriter(logs.resolve(a.key + ".log"))) {
      for (String line; (line = in.readLine()) != null; ) {
        log.write(line + "\n");
        log.flush();
        if (line.startsWith(MARK)) {
          String[] words = line.substring(MARK.length()).split(" ");
          main.execute(() -> guarded(() -> system(a, words)));
          continue;
        }
        Matcher m = PORT.matcher(line);
        if (m.find()) main.execute(() -> attach(a, p, Integer.parseInt(m.group(1))));
      }
    } catch (IOException e) {
      // the end of its output
    }
    try {
      int code = p.waitFor();
      if (code != 0) System.out.println("[apksim] os: " + a.key + " ended with " + code + " (" + logs.resolve(a.key + ".log") + ")");
      main.execute(() -> ended(a, p));
    } catch (InterruptedException | java.util.concurrent.RejectedExecutionException e) {
      // the shell ends
    }
  }

  private static void guarded(Runnable work) {
    try {
      work.run();
    } catch (RuntimeException e) {
      e.printStackTrace();  // one app's odd line is no reason to end the device
    }
  }

  private void attach(App a, Process p, int port) {
    if (a.process != p) return;
    if (a.sender != null) a.sender.end();  // it restarted its process: the old one's connection goes, and its bindings
    if (a.port != 0 && a.port != port) dropBindings(a);
    a.port = port;
    a.state = State.RUNNING;
    a.sender = new Sender(port);
    a.resumedAt = System.nanoTime();
    for (App o : apps) if (o != a && !o.apk.equals(a.apk)) send(a, "system peer " + o.apk);
    for (String c : a.waiting) send(a, c);
    a.waiting.clear();
    if (a.background) send(a, "home");
    changed();
  }

  private void ended(App a, Process p) {
    if (a.process != p && p != null) return;
    for (Integer t : List.copyOf(requests.keySet())) {
      Request r = requests.get(t);
      if (r.from == a) requests.remove(t);
      else if (r.to == a) answer(t, "0", "-");  // handed to it and never answered: cancelled
    }
    a.waiting.clear();
    dropBindings(a);
    for (App o : apps) if (o.caller == a) o.caller = null;
    if (a.sender != null) a.sender.end();
    a.sender = null;
    a.process = null;
    a.state = State.STOPPED;
    a.port = 0;
    App caller = a.caller;
    a.caller = null;
    if (front == a) {
      front = null;
      if (caller != null && caller.state == State.RUNNING && !quitting) open(caller);
    }
    changed();
  }

  private void close(App a) {
    Process p = a.process;
    if (p == null) return;
    send(a, "quit");
    // The launcher's client stands in for the instance: ending it ends the instance (Standby).
    main.schedule(() -> {
      if (a.process == p) p.destroy();
    }, a.state == State.RUNNING ? 3 : 0, TimeUnit.SECONDS);
  }

  private void endAll() {
    List<Process> running = on(() -> {
      quitting = true;
      List<Process> out = new ArrayList<>();
      for (App a : apps) {
        if (a.process == null) continue;
        out.add(a.process);
        close(a);
      }
      return out;
    });
    for (Process p : running) {
      try {
        if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly();
      } catch (InterruptedException e) {
        return;
      }
    }
  }

  // ---------------------------------------------------------------------------------------------- between the apps

  /** The app an APK's intent is for: another one than the asking app, a running one of several that are the same APK. */
  private App target(App from, String[] w, int at) {
    String apk = String.join(" ", Arrays.asList(w).subList(at, w.length));
    App to = null;
    for (App o : apps) {
      if (o != from && o.apk.equals(apk) && (to == null || to.state == State.STOPPED && o.state != State.STOPPED)) to = o;
    }
    return to;
  }

  /** A command for an app now, or once it is up; one that is stopped is started for it, in the background. */
  private void hand(App to, String command) {
    if (to.state == State.RUNNING) {
      send(to, command);
      return;
    }
    to.waiting.add(command);
    if (to.state == State.STOPPED) {
      launch(to);
      to.background = true;
      changed();
    }
  }

  /** What an app says to the system (SystemLink, RemoteServices, RemoteProviders, RemoteBroadcasts). */
  private void system(App a, String[] w) {
    switch (w[0]) {
      case "start" -> {
        App to = w.length < 4 ? null : target(a, w, 3);
        boolean forResult = !w[1].equals("0");
        if (to == null) {
          if (forResult) send(a, "system result " + w[1] + " 0 -");
          return;
        }
        int token = forResult ? ++lastToken : 0;
        if (forResult) requests.put(token, new Request(a, w[1], to));
        String deliver = "system deliver " + token + " " + w[2];
        // In front before it has the intent, which then starts its activity on top.
        if (to.state != State.RUNNING) to.waiting.add(deliver);
        App from = front;
        open(to);
        if (to.state == State.RUNNING) send(to, deliver);
        if (from == a) to.caller = a;
      }
      case "result" -> {
        Request r = w.length < 4 ? null : requests.get(Integer.parseInt(w[1]));
        if (r == null || r.to != a) return;  // not a request this app was given
        answer(Integer.parseInt(w[1]), w[2], w[3]);
        App caller = a.caller;
        if (caller != null && caller.state == State.RUNNING && front == a) {
          a.caller = null;
          open(caller);
        }
      }
      case "broadcast" -> {
        if (w.length < 3) return;
        String command = "system broadcast " + w[1];
        if (w[2].equals("-")) {
          for (App o : apps) if (o != a && o.state == State.RUNNING) send(o, command);
          return;
        }
        App to = target(a, w, 2);
        if (to != null) hand(to, command);
      }
      case "bind", "provider" -> {
        if (w.length < 4) return;
        boolean provider = w[0].equals("provider");
        App to = target(a, w, 3);
        if (to == null) {
          tell(a, "system unbound " + w[1], provider);
          return;
        }
        int token = ++lastToken;
        bindings.put(token, new Binding(a, w[1], to, provider));
        hand(to, "system bind " + token + " " + w[2]);
      }
      case "unbind" -> {
        for (Integer t : List.copyOf(bindings.keySet())) {
          Binding b = bindings.get(t);
          if (b.from == a && b.id.equals(w[1])) unbind(t);
        }
      }
      case "bound", "unbound" -> {
        int token = Integer.parseInt(w[1]);
        Binding b = bindings.get(token);
        if (b == null || b.to != a) return;
        if (w[0].equals("bound")) {
          tell(b.from, "system bound " + b.id + " " + w[2] + " " + w[3], b.provider);
        } else {
          tell(b.from, "system unbound " + b.id, b.provider);
          bindings.remove(token);
        }
      }
      default -> { }  // `notifications`: each app shows its own
    }
  }

  private void answer(int token, String code, String data) {
    Request r = requests.remove(token);
    if (r != null) send(r.from, "system result " + r.id + " " + code + " " + data);
  }

  private void unbind(int token) {
    Binding b = bindings.remove(token);
    if (b.to.state == State.RUNNING) send(b.to, "system unbind " + token);
    else b.to.waiting.removeIf(c -> c.startsWith("system bind " + token + " "));  // later, nobody would hold it
  }

  private void dropBindings(App a) {
    for (Integer t : List.copyOf(bindings.keySet())) {
      Binding b = bindings.get(t);
      if (b.from == a) {
        unbind(t);
      } else if (b.to == a) {
        bindings.remove(t);
        tell(b.from, "system unbound " + b.id, b.provider);
      }
    }
  }

  // ---------------------------------------------------------------------------------------------- sending

  private void send(App a, String command) {
    if (a.sender != null && a.state == State.RUNNING) a.sender.lines.add(command);
  }

  /**
   * An answer for an app. A provider's goes ASIDE, on a connection of its own: the app's main thread may be what waits
   * for it, and a command before it in {@link Sender}'s would wait for that thread.
   */
  private void tell(App a, String command, boolean alone) {
    if (!alone) {
      send(a, command);
    } else if (a.state == State.RUNNING) {
      int port = a.port;
      aside.execute(() -> {
        try {
          ctl(port, command, 5000);
        } catch (IOException e) {
          // it ended
        }
      });
    }
  }

  /** One app's commands, in order; what it answers is dropped. */
  private static final class Sender {
    private static final String END = "";
    final LinkedBlockingQueue<String> lines = new LinkedBlockingQueue<>();

    Sender(int port) {
      daemon(() -> {
        try (Socket s = connect(port); PrintWriter out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))) {
          for (String line; !(line = lines.take()).equals(END); ) {
            out.println(line);
            String answer = in.readLine();
            if (answer == null) return;
            if (answer.startsWith("error")) System.out.println("[apksim] os: " + line.split(" ")[0] + ": " + answer);
          }
        } catch (IOException | InterruptedException e) {
          // it ended
        }
      }).start();
    }

    void end() {
      lines.add(END);
    }
  }

  private static Socket connect(int port) throws IOException {
    Socket s = new Socket();
    s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
    s.setTcpNoDelay(true);
    return s;
  }

  private static String ctl(int port, String line, int timeoutMs) throws IOException {
    try (Socket s = connect(port)) {
      s.setSoTimeout(timeoutMs);
      s.getOutputStream().write((line + "\n").getBytes(StandardCharsets.UTF_8));
      String answer = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine();
      if (answer == null) throw new IOException("it ended before it answered");
      return answer;
    }
  }

  private static void sleep(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
