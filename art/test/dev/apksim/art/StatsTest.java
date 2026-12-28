package dev.apksim.art;

/** A Windows working-set fallback must measure the guest JVM, never the wrapper or the heap. */
public final class StatsTest {
  public static void main(String[] args) {
    String row = "\"java.exe\",\"2040\",\"Console\",\"1\",\"98,304 K\"\r\n";
    check(row, 96);
    check(row.replace("98,304 K", "98\u00a0304 Ko"), 96);
    check(row.replace("2040", "2041"), -1);
    check(row.replace("98,304 K", "N/A"), -1);
    check(row.replace("98,304 K", "0 K"), -1);
    check("INFO: No tasks are running which match the specified criteria.", -1);
  }

  private static void check(String output, long expected) {
    long actual = Stats.tasklistMb(output, 2040);
    if (actual != expected) throw new AssertionError(actual + " != " + expected);
  }
}
