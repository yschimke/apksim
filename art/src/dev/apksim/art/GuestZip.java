package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.io.*;
import java.util.*;
import java.util.jar.*;
import java.util.zip.*;

/** ZipFile and JarFile over the installed APK or a file of the guest. Entries are read on demand. */
final class GuestZip implements Dynamic.Target {
  private final String path;
  private final Map<String, ZipEntry> entries = new LinkedHashMap<>();
  private final byte[] bytes; // Null for the APK, whose entries Resources reads.
  private final boolean jar;
  private volatile boolean closed;

  private GuestZip(String path, byte[] bytes, boolean jar) { this.path = path; this.bytes = bytes; this.jar = jar; }

  static void open(Vm vm, Obj self, String path) throws IOException {
    boolean jar = vm.assignable(self.type, "Ljava/util/jar/JarFile;");
    GuestZip zip;
    List<ZipEntry> apk = vm.resources.archive(path);
    if (apk != null) {
      zip = new GuestZip(path, null, jar);
      for (ZipEntry e : apk) zip.entries.put(e.getName(), jar ? new JarEntry(e) : e);
    } else {
      zip = new GuestZip(path, vm.storage.read(path), jar);
      try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip.bytes))) {
        for (ZipEntry e; (e = in.getNextEntry()) != null; in.closeEntry()) {
          in.transferTo(OutputStream.nullOutputStream()); // Streamed entries have their sizes behind the data.
          in.closeEntry();
          zip.entries.put(e.getName(), jar ? new JarEntry(e) : e);
        }
      }
      if (zip.entries.isEmpty() && (zip.bytes.length < 4 || zip.bytes[0] != 'P' || zip.bytes[1] != 'K')) throw new ZipException("not an archive: " + path);
    }
    self.data = zip;
  }

  /** One entry of an archive, for a jar: URL. */
  static byte[] entry(Vm vm, String path, String name) throws IOException {
    if (vm.resources.archive(path) != null) {
      try (InputStream in = vm.resources.classResource(name)) { return in == null ? null : in.readAllBytes(); }
    }
    try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(vm.storage.read(path)))) {
      for (ZipEntry e; (e = in.getNextEntry()) != null;) if (e.getName().equals(name)) return in.readAllBytes();
      return null;
    }
  }

  private InputStream read(Vm vm, String name) throws IOException {
    if (!entries.containsKey(name)) return null;
    if (bytes == null) return vm.resources.classResource(name);
    ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(bytes));
    for (ZipEntry e; (e = in.getNextEntry()) != null;) if (e.getName().equals(name)) return in;
    return null;
  }

  public boolean matches(String key) {
    return switch (key.substring(0, key.indexOf('('))) {
      case "getName", "entries", "size", "getInputStream", "getEntry", "getJarEntry", "getManifest", "getComment", "stream", "close" -> true;
      default -> false;
    };
  }

  public Object call(Vm vm, String key, Object[] words) {
    String name = key.substring(0, key.indexOf('('));
    if (name.equals("close")) { closed = true; return null; }
    if (name.equals("getName")) return path;
    if (closed) throw new Vm.Thrown(new IllegalStateException("zip file closed"));
    try {
      return switch (name) {
        case "size" -> entries.size();
        case "entries" -> Collections.enumeration(entries.values());
        case "stream" -> entries.values().stream();
        case "getComment" -> null;
        case "getManifest" -> {
          InputStream in = read(vm, JarFile.MANIFEST_NAME);
          if (in == null) yield null;
          try (in) { yield new Manifest(in); }
        }
        case "getInputStream" -> read(vm, ((ZipEntry) vm.bridge.toHost(Objects.requireNonNull(words[1], "entry"), ZipEntry.class)).getName());
        default -> {
          ZipEntry e = entries.get((String) words[1]);
          if (e == null) e = entries.get(words[1] + "/");
          yield e == null ? null : jar ? new JarEntry(e) : new ZipEntry(e);
        }
      };
    } catch (IOException e) { throw new Vm.Thrown(e); }
  }
}
