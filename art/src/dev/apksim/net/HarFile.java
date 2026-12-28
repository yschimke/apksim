package dev.apksim.net;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** HAR data shared by the isolated test VMs. A cursor belongs to a guest, never to the recording. */
public final class HarFile {
  public record Header(String name, String value) {}
  public record Reply(int status, String reason, List<Header> headers, byte[] body) {}
  private record Key(String method, String url, String hash) {}
  private final Map<Key, List<Reply>> responses = new HashMap<>();
  private final Map<String, List<byte[]>> certificates = new HashMap<>();

  /** Match the default engine's method, URL and body policy, including repeated query parameters. */
  static String normalize(String url) {
    URI u;
    try { u = URI.create(url); } catch (IllegalArgumentException e) { return url; }
    if (u.getHost() == null || u.getScheme() == null) return url;
    String scheme = u.getScheme().toLowerCase(Locale.ROOT);
    int port = u.getPort();
    String result = scheme + "://" + u.getHost().toLowerCase(Locale.ROOT);
    if (port >= 0 && port != (scheme.equals("https") ? 443 : 80)) result += ":" + port;
    result += u.getRawPath().isEmpty() ? "/" : u.getRawPath();
    String query = u.getRawQuery();
    if (query == null || query.isEmpty()) return result;
    String[] fields = query.split("&");
    Arrays.sort(fields);
    return fields.length == 0 ? result : result + "?" + String.join("&", fields);
  }

  private static String hash(byte[] bytes) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
  }

  public final class Cursor {
    private final Map<Key, Integer> next = new HashMap<>();

    public synchronized Reply request(String method, String url, byte[] body) {
      Key key = new Key(method, normalize(url), hash(body));
      List<Reply> list = responses.get(key);
      if (list == null) {
        key = new Key(method, key.url, null); // a recorded request with redacted typed input
        list = responses.get(key);
      }
      if (list == null) return null;
      int i = next.getOrDefault(key, 0);
      if (i + 1 < list.size()) next.put(key, i + 1);
      return list.get(i);
    }
  }

  public List<byte[]> certificates(String host) {
    return certificates.getOrDefault(host.toLowerCase(Locale.ROOT), List.of());
  }

  private static byte[] body(Map<?, ?> part, String encoding) {
    if (part == null || part.get("text") == null) return new byte[0];
    String text = (String) part.get("text");
    return "base64".equals(part.get(encoding)) ? Base64.getDecoder().decode(text) : text.getBytes(StandardCharsets.UTF_8);
  }

  private static String field(Object value) {
    String s = (String) Objects.requireNonNull(value);
    if (s.contains("\r") || s.contains("\n")) throw new IllegalArgumentException("newline in HAR field");
    return s;
  }

  private HarFile(Map<?, ?> log) {
    if (log.get("_apksimCertificates") instanceof Map<?, ?> hosts) {
      hosts.forEach((host, chain) -> {
        List<byte[]> bytes = new ArrayList<>();
        for (Object data : (List<?>) chain) bytes.add(Base64.getDecoder().decode((String) data));
        certificates.put(field(host).toLowerCase(Locale.ROOT), List.copyOf(bytes));
      });
    }
    for (Object item : (List<?>) log.get("entries")) {
      Map<?, ?> entry = (Map<?, ?>) item;
      Map<?, ?> req = (Map<?, ?>) entry.get("request"), resp = (Map<?, ?>) entry.get("response");
      String method = field(req.get("method")), url = normalize(field(req.get("url")));
      if (entry.get("_apksimError") != null || Boolean.TRUE.equals(entry.get("_apksimUnfinished")) || method.equals("CONNECT")) continue;
      int status = ((Number) resp.get("status")).intValue();
      if (status < 200) continue;
      Map<?, ?> content = (Map<?, ?>) resp.get("content"), post = (Map<?, ?>) req.get("postData");
      if (content != null && Boolean.TRUE.equals(content.get("_apksimTruncated"))) continue;
      String sha = post != null && Boolean.TRUE.equals(post.get("_apksimTruncated"))
          ? field(req.get("_bodySha256")) : hash(body(post, "_encoding"));
      byte[] answer = body(content, "encoding");
      List<Header> headers = new ArrayList<>();
      if (resp.get("headers") instanceof List<?> fields) for (Object h : fields) {
        Map<?, ?> header = (Map<?, ?>) h;
        String name = field(header.get("name")), value = field(header.get("value"));
        if (value.equals("REDACTED")) continue;
        String lower = name.toLowerCase(Locale.ROOT);
        if (Set.of("connection", "transfer-encoding", "x-apksim-replay", "keep-alive", "trailer").contains(lower)) continue;
        if (lower.equals("content-length") && !method.equals("HEAD")) continue;
        // Decoded by the recorder. Serve identity bytes with the new length.
        if (lower.equals("content-encoding") && content != null && Boolean.TRUE.equals(content.get("_apksimGzip"))) continue;
        headers.add(new Header(name, value));
      }
      if (!method.equals("HEAD")) headers.add(new Header("Content-Length", String.valueOf(answer.length)));
      headers.add(new Header("X-Apksim-Replay", "recorded"));
      String reason = resp.get("statusText") == null ? "" : field(resp.get("statusText"));
      Reply reply = new Reply(status, reason, List.copyOf(headers), method.equals("HEAD") ? new byte[0] : answer);
      responses.computeIfAbsent(new Key(method, url, sha), k -> new ArrayList<>()).add(reply);
      if (Boolean.TRUE.equals(entry.get("_apksimRedactedInput")))
        responses.computeIfAbsent(new Key(method, url, null), k -> new ArrayList<>()).add(reply);
    }
  }

  public static HarFile read(Path path) throws IOException {
    try {
      Map<?, ?> root = (Map<?, ?>) Json.parse(Files.readString(path));
      return new HarFile((Map<?, ?>) root.get("log"));
    } catch (IllegalArgumentException | IllegalStateException | ClassCastException | NullPointerException | IndexOutOfBoundsException e) {
      throw new IOException("Invalid network replay HAR " + path.getFileName(), e);
    }
  }
}
