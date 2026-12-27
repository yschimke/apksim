package dev.apksim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Control commands about what an activity in another process of the app shows ({@link AwayActivity}): the default process,
 * which gets them, has only a picture of it, so that process answers. Each goes behind the input sent to it before.
 */
final class AwayCommands {
  private AwayCommands() {}

  /** {@code uiautomator dump}'s XML, for the shell in the default process: no command of a client's. */
  static final String UI_DUMP = "ui-dump";
  private static final Set<String> READS = Set.of("nodes", "tap-text", "ui", "ui-tree", "viewtree", "windows", "insets", "a11y", "recreate", UI_DUMP);

  /** Whether A is one that whoever has the views answers, once. {@code settle}, {@code wait} and {@code wait-tree} are too, over time (Host). */
  static boolean theirs(String[] a) {
    return READS.contains(a[0]);
  }

  interface Answer {
    void is(String reply, boolean failed);
  }

  /** {@code again}: what to do when the screen has gone from OF's process before it answered. */
  private record Asked(Control.Pending command, AwayActivity of, Answer answer, Runnable again) {}

  private static final AtomicInteger NUMBER = new AtomicInteger();
  /** By number. Asked and answered on the main thread. */
  private static final Map<Integer, Asked> ASKED = new ConcurrentHashMap<>();

  /** Asks A's process for COMMAND's answer, given as ARGS there. Main thread. */
  static void ask(AwayActivity a, Control.Pending command, String[] args, Answer answer, Runnable again) {
    int number = NUMBER.incrementAndGet();
    ASKED.put(number, new Asked(command, a, answer, again));
    a.command(number, there(args, number));
  }

  /** Whether another process has COMMAND now. */
  static boolean has(Control.Pending command) {
    for (Asked a : ASKED.values()) if (a.command == command) return true;
    return false;
  }

  /** COMMAND's time is over and the other process, which is stuck, has not said so: what it still answers is dropped. */
  static void late(Control.Pending command) {
    ASKED.values().removeIf(a -> a.command == command);
    command.fail("error: timed out: the process of the activity in front does not answer");
  }

  /** Read from a screen that is gone since: to be asked again, once the next one is in front. */
  private static final List<Asked> OUTDATED = new ArrayList<>();

  static void answered(int number, String reply, boolean failed) {
    Asked a = ASKED.remove(number);
    Path file = FILES.remove(number), written = file == null ? null : beside(file, number);
    boolean outdated = a != null && (a.of.isFinishing() || !Host.stillInFront(a.of)) && !acts(a.command.args);
    if (file != null) {
      try {
        if (a == null || outdated || failed) Files.deleteIfExists(written);
        else if (Files.exists(written)) Files.move(written, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (IOException e) {
        reply = Answers.failed("error: " + e);
        failed = true;
      }
      reply = reply.replace(written.toString(), file.toString());
    }
    if (a == null) return;
    if (outdated) OUTDATED.add(a);
    else {
      String[] asked = a.command.args;
      if (!failed && asked[0].equals("a11y") && asked.length > 1 && asked[1].equals("show")) DeviceControls.showAudit(reply);
      a.answer.is(reply, failed);
    }
  }

  /** Whether A does something: it is not done twice. */
  static boolean acts(String[] a) {
    return a[0].equals("tap-text") || a[0].equals("recreate");
  }

  /** Every loop turn, with the stand-in in front, or null. A command whose process no longer has the screen is asked again, of the one that has. */
  static void inFront(AwayActivity a) {
    if (ASKED.isEmpty() && OUTDATED.isEmpty()) return;
    List<Asked> left = new ArrayList<>(OUTDATED);
    OUTDATED.clear();
    ASKED.forEach((number, asked) -> {
      if ((a == null || !a.process().equals(asked.of.process())) && ASKED.remove(number) != null) left.add(asked);
    });
    for (Asked asked : left) asked.again.run();
  }

  /** By number: the file a command is to write. Its process writes another, as it may do so once the command has been asked again elsewhere. */
  private static final Map<Integer, Path> FILES = new ConcurrentHashMap<>();

  private static Path beside(Path file, int number) {
    return file.resolveSibling("." + file.getFileName() + "." + number);
  }

  private static String[] there(String[] a, int number) {
    boolean tree = a.length > 1 && a[0].equals("ui") && a[1].equals("tree");
    if (!tree && !a[0].equals("viewtree")) return a;
    String[] c = a.clone();
    for (int i = tree ? 2 : 1; i < c.length; i++) {
      if (!tree || !c[i].equals("all") && !c[i].startsWith("since=")) {
        Path file = Storage.absolute(c[i]);
        if (file.getFileName() == null) continue;  // not one to write to, as that process says
        FILES.put(number, file);
        c[i] = beside(file, number).toString();
      }
    }
    return c;
  }
}
