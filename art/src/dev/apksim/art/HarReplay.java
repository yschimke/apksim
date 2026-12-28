package dev.apksim.art;

import dev.apksim.net.HarFile;
import dev.apksim.net.HarFile.Header;
import dev.apksim.net.HarFile.Reply;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLPeerUnverifiedException;

/** An immutable recording can start many guests. Requests, counters and test failures are local to one. */
final class HarReplay {
  private final HarFile file;
  private final HarFile.Cursor cursor;
  private final List<String> misses = new ArrayList<>();
  private int served, missed;

  private HarReplay(HarFile file) {
    this.file = file;
    cursor = file.new Cursor();
  }

  static HarReplay load(Path path) throws IOException { return new HarReplay(HarFile.read(path)); }

  static void install(Vm vm, HarReplay template) {
    if (template == null) return;
    // Freeze the initial radio profile before disabling every physical socket (including ARM64).
    Connectivity.radios(vm);
    vm.network = false;
    vm.replay = new HarReplay(template.file);
  }

  static String takeUnmatched(Vm vm) {
    if (vm.replay == null) return null;
    String result = vm.replay.unmatched(true);
    return result.isEmpty() ? null : result;
  }

  synchronized String status() { return "replay, " + served + " replayed, " + missed + " unmatched"; }

  synchronized String unmatched(boolean clear) {
    String result = String.join(" | ", misses);
    if (clear) misses.clear();
    return result;
  }

  synchronized Reply request(String method, String url, byte[] bytes) {
    Reply reply = cursor.request(method, url, bytes);
    if (reply != null) { served++; return reply; }
    String message = "no recorded response for " + method + " " + url;
    System.err.println("[apksim] network replay: " + message);
    missed++;
    if (misses.size() < 500) misses.add(message);
    byte[] body = message.getBytes(StandardCharsets.UTF_8);
    return new Reply(599, "No Recorded Response", List.of(new Header("X-Apksim-Replay", "unmatched"),
        new Header("Content-Type", "text/plain; charset=utf-8"), new Header("Content-Length", Integer.toString(body.length))), body);
  }

  Certificate[] certificates(String host) throws SSLPeerUnverifiedException {
    try {
      var factory = CertificateFactory.getInstance("X.509");
      var data = file.certificates(host);
      if (data.isEmpty()) throw new SSLPeerUnverifiedException("No recorded certificate for " + host);
      Certificate[] chain = new Certificate[data.size()];
      for (int i = 0; i < chain.length; i++) chain[i] = factory.generateCertificate(new ByteArrayInputStream(data.get(i)));
      return chain;
    } catch (CertificateException bad) { throw new SSLPeerUnverifiedException(bad.getMessage()); }
  }

  HttpURLConnection open(Vm vm, URL url) {
    Exchange exchange = new Exchange(vm, url);
    return url.getProtocol().equals("https") ? new Secure(exchange) : new Plain(exchange);
  }

  private static final class Exchange {
    final Vm vm;
    final URL url;
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    Reply reply;
    Traffic traffic;
    InputStream in;
    volatile boolean closed;

    Exchange(Vm vm, URL url) { this.vm = vm; this.url = url; }

    void check() throws IOException {
      if (closed) throw new IOException("disconnected");
      if (!Connectivity.online(vm)) throw new UnknownHostException(url.getHost());
    }
    void connect(HttpURLConnection connection) throws IOException {
      check();
      if (!Connectivity.track(vm, connection)) throw new UnknownHostException(url.getHost());
      traffic = Connectivity.traffic(vm, connection);
      if (traffic != null) traffic.connect(connection.getConnectTimeout());
      check();
    }

    OutputStream upload() { return traffic == null ? out : traffic.output(out); }

    synchronized Reply answer(HttpURLConnection connection) throws IOException {
      check();
      if (reply == null) {
        connection.connect();
        if (traffic != null) traffic.reply(connection.getReadTimeout());
        check();
        reply = vm.replay.request(connection.getRequestMethod(), url.toExternalForm(), out.toByteArray());
        in = new ByteArrayInputStream(reply.body());
        if (traffic != null) in = traffic.input(in, connection.getReadTimeout());
      }
      return reply;
    }
    String header(HttpURLConnection connection, String name) {
      try {
        Reply r = answer(connection);
        if (name == null) return "HTTP/1.1 " + r.status() + " " + r.reason();
        for (int i = r.headers().size() - 1; i >= 0; i--) {
          Header h = r.headers().get(i);
          if (name.equalsIgnoreCase(h.name())) return h.value();
        }
      } catch (IOException e) { return null; }
      return null;
    }
    String indexed(HttpURLConnection connection, int i, boolean key) {
      if (i == 0) return key ? null : header(connection, null);
      try {
        var headers = answer(connection).headers();
        if (i < 1 || i > headers.size()) return null;
        Header h = headers.get(i - 1);
        return key ? h.name() : h.value();
      } catch (IOException e) { return null; }
    }
    Map<String,List<String>> headers(HttpURLConnection connection) {
      try {
        Map<String,List<String>> all = new LinkedHashMap<>();
        Reply r = answer(connection);
        all.put(null, List.of("HTTP/1.1 " + r.status() + " " + r.reason()));
        for (Header h : r.headers()) all.computeIfAbsent(h.name(), k -> new ArrayList<>()).add(h.value());
        all.replaceAll((k, v) -> List.copyOf(v));
        return Collections.unmodifiableMap(all);
      } catch (IOException e) { return Map.of(); }
    }
  }

  private static final class Plain extends HttpURLConnection {
    private final Exchange x;
    Plain(Exchange x) { super(x.url); this.x = x; }
    @Override public void connect() throws IOException {
      if (connected) x.check();
      else { x.connect(this); connected = true; }
    }
    @Override public void disconnect() { x.closed = true; connected = false; }
    @Override public boolean usingProxy() { return false; }
    @Override public OutputStream getOutputStream() throws IOException {
      if (!getDoOutput() || x.reply != null) throw new ProtocolException("request does not accept output");
      if (method.equals("GET")) method = "POST";
      connect();
      return x.upload();
    }
    @Override public int getResponseCode() throws IOException { return x.answer(this).status(); }
    @Override public String getResponseMessage() throws IOException { return x.answer(this).reason(); }
    @Override public InputStream getInputStream() throws IOException {
      if (getResponseCode() >= 400) throw new FileNotFoundException(url.toString());
      return x.in;
    }
    @Override public InputStream getErrorStream() { return x.reply != null && x.reply.status() >= 400 ? x.in : null; }
    @Override public String getHeaderField(String name) { return x.header(this, name); }
    @Override public String getHeaderFieldKey(int i) { return x.indexed(this, i, true); }
    @Override public String getHeaderField(int i) { return x.indexed(this, i, false); }
    @Override public Map<String,List<String>> getHeaderFields() { return x.headers(this); }
  }

  private static final class Secure extends HttpsURLConnection {
    private final Exchange x;
    Secure(Exchange x) { super(x.url); this.x = x; }
    @Override public void connect() throws IOException {
      if (connected) x.check();
      else { x.connect(this); connected = true; }
    }
    @Override public void disconnect() { x.closed = true; connected = false; }
    @Override public boolean usingProxy() { return false; }
    @Override public OutputStream getOutputStream() throws IOException {
      if (!getDoOutput() || x.reply != null) throw new ProtocolException("request does not accept output");
      if (method.equals("GET")) method = "POST";
      connect();
      return x.upload();
    }
    @Override public int getResponseCode() throws IOException { return x.answer(this).status(); }
    @Override public String getResponseMessage() throws IOException { return x.answer(this).reason(); }
    @Override public InputStream getInputStream() throws IOException {
      if (getResponseCode() >= 400) throw new FileNotFoundException(url.toString());
      return x.in;
    }
    @Override public InputStream getErrorStream() { return x.reply != null && x.reply.status() >= 400 ? x.in : null; }
    @Override public String getHeaderField(String name) { return x.header(this, name); }
    @Override public String getHeaderFieldKey(int i) { return x.indexed(this, i, true); }
    @Override public String getHeaderField(int i) { return x.indexed(this, i, false); }
    @Override public Map<String,List<String>> getHeaderFields() { return x.headers(this); }
    @Override public String getCipherSuite() { throw new UnsupportedOperationException("cipher suite not stored in HAR"); }
    @Override public Certificate[] getLocalCertificates() { return null; }
    @Override public Certificate[] getServerCertificates() throws SSLPeerUnverifiedException { return x.vm.replay.certificates(url.getHost()); }
  }
}
