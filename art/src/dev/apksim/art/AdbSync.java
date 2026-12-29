package dev.apksim.art;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.UUID;
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.UTF_8;

/** The v1 adb sync service, confined to the simulated shared volume. No translation to host paths. */
final class AdbSync {
  private static final int MAX = 64 << 10;
  private AdbSync() {}

  static String shared(String raw) throws IOException {
    if (raw.length() > 1024 || raw.indexOf(0) >= 0) throw new IOException("invalid path");
    String path = raw.replaceAll("/+", "/");
    if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
    if (!path.equals("/sdcard") && !path.startsWith("/sdcard/")
        && !path.equals("/storage/emulated/0") && !path.startsWith("/storage/emulated/0/"))
      throw new IOException("only /sdcard is shared");
    for (String part : path.split("/"))
      if (part.equals("..") || part.equals(".")) throw new IOException("invalid path component");
    return path;
  }

  private static byte[] message(String id, int... fields) {
    ByteBuffer buf = ByteBuffer.allocate(4 + fields.length * 4).order(LITTLE_ENDIAN);
    buf.put(id.getBytes(UTF_8));
    for (int field : fields) buf.putInt(field);
    return buf.array();
  }

  private static int mode(GuestFiles.Info info) { return (info.folder() ? 0040000 : 0100000) | info.mode(); }
  private static int time(GuestFiles.Info info) { return (int) (info.modified() / 1000); }
  private static String id(DataInputStream in) throws IOException {
    byte[] id = new byte[4];
    in.readFully(id);
    return new String(id, UTF_8);
  }

  static void serve(GuestFiles files, InputStream input, OutputStream out) throws IOException {
    DataInputStream in = new DataInputStream(input);
    byte[] bytes = new byte[MAX];
    try {
      while (true) {
        String cmd = id(in);
        int length = Integer.reverseBytes(in.readInt());
        if (cmd.equals("QUIT")) return;
        if (length < 0 || length > 1024) throw new IOException("invalid sync path length");
        in.readFully(bytes, 0, length);
        String arg = new String(bytes, 0, length, UTF_8);
        switch (cmd) {
          case "STAT" -> {
            GuestFiles.Info info = files.info(shared(arg));
            out.write(info == null ? message("STAT", 0, 0, 0)
                : message("STAT", mode(info), (int) info.size(), time(info)));
          }
          case "LIST" -> {
            String path = shared(arg);
            String[] names = files.children(path);
            if (names == null) throw new IOException("not a directory");
            for (String name : names) {
              GuestFiles.Info info = files.info(path + "/" + name);
              if (info == null) continue;
              byte[] encoded = name.getBytes(UTF_8);
              out.write(message("DENT", mode(info), (int) info.size(), time(info), encoded.length));
              out.write(encoded);
            }
            out.write(message("DONE", 0, 0, 0, 0));
          }
          case "RECV" -> {
            try (InputStream from = files.open(shared(arg))) {
              int n;
              while ((n = from.readNBytes(bytes, 0, bytes.length)) > 0) {
                out.write(message("DATA", n));
                out.write(bytes, 0, n);
              }
            }
            out.write(message("DONE", 0));
          }
          case "SEND" -> {
            int comma = arg.lastIndexOf(',');
            String path = shared(comma == -1 ? arg : arg.substring(0, comma));
            if (!files.mayWrite(path)) throw new IOException("read-only path");
            for (int i = path.indexOf('/', 1); i >= 0; i = path.indexOf('/', i + 1)) {
              String dir = path.substring(0, i);
              if (files.info(dir) == null && !files.create(dir, true)) throw new IOException("cannot create directory");
            }
            // Interrupted or malformed pushes leave the old contents intact.
            String tmp = "/sdcard/." + UUID.randomUUID() + ".adbpush";
            if (!files.create(tmp, false)) throw new IOException("cannot create temporary file");
            try {
              try (OutputStream file = files.create(tmp)) {
                while (true) {
                  String key = id(in);
                  int n = Integer.reverseBytes(in.readInt());
                  if (key.equals("DONE")) {
                    files.modified(tmp, Integer.toUnsignedLong(n) * 1000);
                    break;
                  }
                  if (!key.equals("DATA") || n < 0 || n > MAX) throw new IOException("invalid sync block");
                  in.readFully(bytes, 0, n);
                  file.write(bytes, 0, n);
                }
              }
              if (!files.move(tmp, path)) throw new IOException("cannot replace destination");
            } finally { files.remove(tmp); }
            out.write(message("OKAY", 0));
          }
          default -> throw new IOException("unknown sync request");
        }
      }
    } catch (EOFException ignored) { // client disconnected
    } catch (IOException failure) {
      byte[] error = String.valueOf(failure.getMessage()).getBytes(UTF_8);
      out.write(message("FAIL", error.length));
      out.write(error);
    }
  }
}
