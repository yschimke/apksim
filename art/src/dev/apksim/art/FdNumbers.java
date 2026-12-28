package dev.apksim.art;

import java.util.BitSet;

/**
 * The file descriptor numbers of a process, shared by its Java and ARM64 sides. As in Linux, a new descriptor gets the
 * lowest number that is free: libraries index arrays by it and put it in an fd_set.
 */
final class FdNumbers {
  static final int LIMIT = 32768; // getrlimit(RLIMIT_NOFILE) of an app
  private final BitSet used = new BitSet();

  FdNumbers() { used.set(0, 3); } // stdin, stdout and stderr

  static FdNumbers of(Vm vm) { return vm.state(FdNumbers.class, v -> new FdNumbers()); }

  int take() { return take(0); }

  /** The lowest free number from one on. */
  synchronized int take(int from) {
    int number = used.nextClearBit(from);
    used.set(number);
    return number;
  }

  /** Take a number that dup2 names. Whatever had it is closed by now. */
  synchronized void claim(int number) { used.set(number); }

  synchronized void free(int number) { used.clear(number); }
}
