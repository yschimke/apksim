package dev.apksim;

import android.app.Application;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What an app keeps, saved in a folder and given to a later launch: `data save DIR` and {@code --data-from DIR}
 * (-Dapksim.dataFrom). Get an app to a state once (signed in, set up), save it, and start any number of launches there.
 *
 * <p>The folder holds the slot (`data`), what the device keeps beside it (`device`: /sdcard, Settings, Health Connect,
 * see {@link SlotDevice}) and {@value #ABOUT}, with the app's version and the runtime permissions it had. The slot is
 * cloned as the flight recorder's checkpoints clone it ({@link FlightRecorder#cloneSlot}): each open database as of one
 * commit. The launch starts on a copy, in the slot it would have had, emptied first as {@code --fresh} does.
 */
final class SavedData {
  static final String ABOUT = "apksim-data.json";
  private static final String USAGE = "error: usage: data save DIR [replace] (%20 for a space in DIR)";

  private SavedData() {}

  // ---------------------------------------------------------------------------------------------- saving

  /** `data save DIR [replace]`, on the main thread, so that the app writes nothing from it meanwhile. */
  static String command(Application app, String[] a) {
    boolean replace = a.length == 4 && a[3].equals("replace");
    if (a.length < 3 || !a[1].equals("save") || a.length > (replace ? 4 : 3)) return Answers.failed(USAGE);
    Path to = Storage.absolute(AppData.plain(a[2])).normalize();
    Path slot = Host.dataDir();
    if (slot == null) return Answers.failed("error: data: the app has no data folder yet");
    if (AppProcesses.other()) return Answers.failed("error: data: ask the app's default process");
    if (Files.exists(to, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      if (!replace) return Answers.failed("error: data: " + to + " exists (`data save DIR replace` writes over saved data)");
      if (!Files.isRegularFile(to.resolve(ABOUT))) return Answers.failed("error: data: " + to + " is not saved data, so it is not replaced");
    }
    if (to.startsWith(slot) || to.startsWith(SlotDevice.dirFor(slot))) {
      return Answers.failed("error: data: " + to + " is in the app's own data");
    }
    // Written beside it first, so a save that fails leaves what was there.
    Path beside = null;
    try {
      if (Files.exists(to)) to = to.toRealPath();  // a link's target is what is replaced
      beside = to.resolveSibling(to.getFileName() + Storage.tmpTag());
      List<String> notes = new ArrayList<>();
      writePreferences();
      Files.createDirectories(to.getParent());
      // Its owner's alone: sign-in tokens and AndroidKeyStore keys are in it.
      if (java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
        Files.createDirectory(beside, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
      } else {
        Files.createDirectory(beside);
      }
      for (int tries = 1; ; tries++) {
        FlightRecorder.cloneSlot(slot, beside.resolve("data"), beside.resolve("device"), notes);
        // A file that goes while `cp` walks the folder (a cache's, a temporary one) fails it, and the copy made
        // instead has none of the databases that are open: tried again, and never passed off as the app's data.
        String gone = notes.stream().filter(n -> n.contains(FlightRecorder.LEFT_OUT)).findFirst().orElse(null);
        if (gone == null) break;
        if (tries == 3) return Answers.failed("error: data: not saved, " + gone);
        notes.clear();
        Storage.deleteTree(beside.resolve("data"));
        Storage.deleteTree(beside.resolve("device"));
      }
      Files.deleteIfExists(beside.resolve("data").resolve(".lock"));
      if (AppProcesses.anyOther()) notes.add("the app's other processes were running, and may have been writing");
      JSONObject about = about(app);
      Files.writeString(beside.resolve(ABOUT), about.toString(2) + "\n");
      long[] size = size(beside);
      Path old = to.resolveSibling(to.getFileName() + ".old" + Storage.tmpTag());
      boolean replaced = Files.exists(to);
      if (replaced) Files.move(to, old);
      try {
        Files.move(beside, to, StandardCopyOption.ATOMIC_MOVE);
      } catch (IOException e) {
        if (replaced) Files.move(old, to);
        throw e;
      }
      if (replaced) Storage.deleteTree(old);
      about.put("path", to.toString()).put("files", size[0]).put("bytes", size[1]);
      if (!notes.isEmpty()) about.put("notes", new JSONArray(notes));
      return about.toString();
    } catch (IOException | JSONException | RuntimeException e) {
      return Answers.failed("error: data: " + e);
    } finally {
      if (beside != null && Files.exists(beside)) Storage.deleteTree(beside);
    }
  }

  /** SharedPreferences.apply() writes later, on a thread of its own: waits for those, as an activity's stop does on a device. */
  private static void writePreferences() {
    org.robolectric.util.ReflectionHelpers.callStaticMethod(android.app.QueuedWork.class, "waitToFinish");
  }

  private static JSONObject about(Application app) throws JSONException {
    JSONObject o = new JSONObject().put("package", app.getPackageName()).put("savedAt", java.time.Instant.now().toString());
    try {
      PackageInfo info = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
      o.put("versionCode", info.getLongVersionCode());
      if (info.versionName != null) o.put("versionName", info.versionName);
    } catch (PackageManager.NameNotFoundException e) {
      // without them
    }
    JSONArray permissions = new JSONArray();
    for (String p : InstallState.runtime(app)) {
      if (app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) permissions.put(p);
    }
    return o.put("permissions", permissions);
  }

  private static long[] size(Path dir) throws IOException {
    long[] n = new long[2];
    try (Stream<Path> all = Files.walk(dir)) {
      for (Path p : (Iterable<Path>) all::iterator) {
        BasicFileAttributes at = Files.readAttributes(p, BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        if (!at.isRegularFile()) continue;
        n[0]++;
        n[1] += at.size();
      }
    }
    return n;
  }

  // ---------------------------------------------------------------------------------------------- starting from it

  /**
   * The folder this launch starts from, or null. Not for an app that restarted its process, was updated or was stopped,
   * nor for another of its processes: those go on with what the app wrote since.
   */
  static Path from() {
    String from = System.getProperty("apksim.dataFrom", "");
    return from.isEmpty() || Restarts.restarted() || AppProcesses.other() ? null : Path.of(from);
  }

  private static JSONObject about(Path from) throws IOException {
    try {
      return new JSONObject(Files.readString(from.resolve(ABOUT)));
    } catch (java.nio.file.NoSuchFileException e) {
      throw new IOException("--data-from " + from + ": no " + ABOUT + " there, so it is not what `data save` writes");
    } catch (JSONException e) {
      throw new IOException("--data-from " + from + ": " + ABOUT + ": " + e.getMessage());
    }
  }

  /** Before the slot is emptied for it: another app's data ends the launch, another version's is what an update finds. */
  static void check(Path from, Path slot, Application app) throws IOException {
    JSONObject about = about(from);
    Path real = from.toRealPath();
    if (real.startsWith(slot.toRealPath()) || real.startsWith(SlotDevice.dirFor(slot.toRealPath()))) {
      throw new IOException("--data-from " + from + " is in the data slot that this launch would empty for it");
    }
    String pkg = about.optString("package");
    if (!pkg.equals(app.getPackageName())) {
      throw new IOException("--data-from " + from + " is the data of " + pkg + ", not of " + app.getPackageName());
    }
    if (!Files.isDirectory(from.resolve("data"))) throw new IOException("--data-from " + from + " has no data folder");
    long now;
    try {
      now = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).getLongVersionCode();
    } catch (PackageManager.NameNotFoundException e) {
      return;
    }
    long saved = about.optLong("versionCode", now);
    if (saved != now) {
      System.err.println("[apksim] --data-from: saved by versionCode " + saved + "; this app is " + now
          + (saved > now ? ", which is older: a device refuses to go back like this" : ""));
    }
  }

  /** Copies it into the emptied slot and device folder (SlotDevice.take), before anything is read from them. */
  static void copyInto(Path from, Path slot, Path device) throws IOException {
    copyChildren(from.resolve("data"), slot);
    if (Files.isDirectory(from.resolve("device"))) copyChildren(from.resolve("device"), device);
  }

  private static void copyChildren(Path from, Path to) throws IOException {
    Files.createDirectories(to);
    List<Path> children;
    try (Stream<Path> l = Files.list(from)) {
      children = l.filter(p -> !p.getFileName().toString().equals(".lock")).toList();  // the slot's own, held by this instance
    }
    for (Path p : children) FlightRecorder.cloneTree(p, to.resolve(p.getFileName().toString()), List.of(), new ArrayList<>());
  }

  /**
   * The runtime permissions the app had, which it starts with (InstallState). Again when it restarts its process, since
   * no slot keeps them; an updated or stopped app is handed the ones it had by then (Updates).
   */
  static List<String> permissions() {
    String from = System.getProperty("apksim.dataFrom", "");
    List<String> out = new ArrayList<>();
    if (from.isEmpty() || TestActivities.testRun() || Updates.justInstalled() || Restarts.stopped()) return out;
    try {
      JSONArray saved = about(Path.of(from)).optJSONArray("permissions");
      for (int i = 0; saved != null && i < saved.length(); i++) out.add(saved.optString(i));
    } catch (IOException e) {
      // check() ends the launch with it; a restart goes on without
    }
    return out;
  }
}
