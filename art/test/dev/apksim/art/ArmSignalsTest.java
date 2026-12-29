package dev.apksim.art;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** One guest thread stops another with a signal, reads its registers and lets it go on, as a garbage collector does. */
final class ArmSignalsTest {
  private static final int STOP = 10, GO = 12;
  private final ArmRuntime rt;
  private final ArmRuntime.State state;
  private final ArmCpu cpu;
  private final ArmMemory mem;
  private final List<Integer> code = new ArrayList<>();

  static void run(Path apk) throws Exception {
    Vm vm = new Vm(List.of(), "test.signals");
    try (var threads = vm.threads) {
      vm.natives.enable(apk, true);
      new ArmSignalsTest(vm.natives.armRuntime()).run();
      threads.checkFailure();
    }
  }

  private ArmSignalsTest(ArmRuntime runtime) {
    rt = runtime;
    mem = rt.mem;
    state = rt.new State();
    rt.attach(state);
    cpu = new ArmCpu(mem);
    cpu.tls = state.tls;
  }

  private long call(String name, long... args) {
    System.arraycopy(args, 0, cpu.x, 0, args.length);
    return rt.libc.call(name, cpu, state);
  }
  private static void check(long expected, long value) {
    if (expected != value) throw new AssertionError("expected " + expected + ", got " + value);
  }

  private void put(int... words) { for (int w : words) code.add(w); }
  private void constant(int register, long value) {
    for (int i = 0; i < 4; i++) put((i == 0 ? 0xd2800000 : 0xf2800000) | i << 21 | (int) (value >>> 16 * i & 0xffff) << 5 | register);
  }
  private void library(String name) { constant(8, rt.system(name)); put(0xd63f0100); } // blr x8
  private long function() {
    byte[] bytes = new byte[code.size() * 4];
    var words = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
    code.forEach(words::putInt);
    code.clear();
    long at = call("mmap", 0, 4096, 3, 0x22, -1, 0);
    mem.put(at, bytes);
    check(0, call("mprotect", at, 4096, 5));
    return at;
  }
  private long semaphore() { long s = mem.allocate(16); check(0, call("sem_init", s, 0, 0)); return s; }

  /** Go turns a nil pointer into a panic this way: the handler sees the exact place and registers and says where to go on. */
  private void faults() {
    long seen = mem.allocate(8), action = mem.allocate(32), out = mem.allocate(8);
    mem.write(seen, 8, 0);
    put(0xf9400000 | 55 << 10 | 2 << 5 | 9, 0x91001129, 0xf9000000 | 55 << 10 | 2 << 5 | 9); // the saved pc += 4
    put(0xf9400000 | 2 << 10 | 1 << 5 | 10, 0xf9000000 | 23 << 10 | 2 << 5 | 10); // the saved x0 = si_addr
    put(0xf9400000 | 42 << 10 | 2 << 5 | 11); // the saved x19
    constant(9, seen);
    put(0xf940012c, 0x8b0b018c, 0xf900012c, 0xd65f03c0); // *seen += x19; ret
    mem.fill(action, 32, 0);
    mem.write(action, 4, 4); // SA_SIGINFO
    mem.write(action + 8, 8, function());
    check(0, call("sigaction", 11, action, 0));
    int rounds = 8000; // interpreted at first, translated later
    constant(19, 0);
    constant(20, rounds);
    constant(3, 0);
    constant(1, 16);
    put(0x91000673, 0xf9400420, 0x8b000063, 0xf1000694, 0x54000001 | (-4 & 0x7ffff) << 5); // 1: x19++; ldr x0, [x1, #8]; x3 += x0; x20--; b.ne 1b
    put(0xaa0303e0, 0xd65f03c0); // mov x0, x3; ret
    check(0, call("pthread_create", out, 0, function(), 0));
    check(0, call("pthread_join", mem.read(out, 8), out));
    check(24 * rounds, mem.read(out, 8));
    check(rounds * (rounds + 1) / 2, mem.read(seen, 8));
    mem.fill(action, 32, 0);
    check(0, call("sigaction", 11, action, 0));
  }

  private void run() {
    faults();
    long stopped = semaphore(), resumed = semaphore(), gate = semaphore(), seen = mem.allocate(16), set = mem.allocate(8), flag = mem.allocate(4);
    call("sigfillset", set);
    call("sigdelset", set, GO);

    put(0xa9be7bfd); // stp x29, x30, [sp, #-32]!
    put(0xf9400000 | 432 / 8 << 10 | 2 << 5 | 10); // ldr x10, the interrupted SP
    put(0xf9400000 | (184 + 19 * 8) / 8 << 10 | 2 << 5 | 11); // ldr x11, and x19
    constant(9, seen);
    put(0xa9002d2a); // stp x10, x11, [x9]
    constant(0, stopped);
    library("sem_post");
    constant(0, set);
    library("sigsuspend");
    constant(0, resumed);
    library("sem_post");
    put(0xa8c27bfd, 0xd65f03c0); // ldp x29, x30, [sp], #32; ret
    long handler = function(), action = mem.allocate(32);
    mem.fill(action, 32, 0);
    mem.write(action, 4, 0x10000004); // SA_SIGINFO | SA_RESTART
    mem.write(action + 8, 8, handler);
    check(0, call("sigaction", STOP, action, 0));
    put(0xd65f03c0);
    mem.write(action + 8, 8, function());
    check(0, call("sigaction", GO, action, 0));

    // One thread waits in a semaphore, the other computes in a loop until a flag is set.
    put(0xa9bf7bfd);
    constant(19, 0x1234);
    constant(0, gate);
    library("sem_wait");
    put(0xaa1303e0, 0xa8c17bfd, 0xd65f03c0); // mov x0, x19; ldp; ret
    long waits = function();
    constant(19, 0x5678);
    constant(1, flag);
    put(0xb9400022, 0x34ffffe2, 0xaa1303e0, 0xd65f03c0); // 1: ldr w2, [x1]; cbz w2, 1b; mov x0, x19; ret
    long spins = function();

    for (int round = 0; round < 2; round++) {
      mem.write(flag, 4, 0);
      long out = mem.allocate(8);
      check(0, call("pthread_create", out, 0, round == 0 ? waits : spins, 0));
      long thread = mem.read(out, 8);
      try { Thread.sleep(50); } catch (InterruptedException e) { throw new AssertionError(e); }
      for (int again = 0; again < 20; again++) {
        mem.write(seen + 8, 8, 0);
        check(0, call("pthread_kill", thread, STOP));
        check(0, call("sem_wait", stopped));
        check(round == 0 ? 0x1234 : 0x5678, mem.read(seen + 8, 8));
        if (round == 0 && again == 0) { // the wait is over, but the thread stays stopped
          call("sem_post", gate);
          try { Thread.sleep(50); } catch (InterruptedException e) { throw new AssertionError(e); }
          check(0, call("pthread_kill", thread, 0));
          check(1, mem.read(seen, 8) > 0 ? 1 : 0);
        }
        check(0, call("pthread_kill", thread, GO)); // its sigsuspend ends
        check(0, call("sem_wait", resumed));
        if (round == 0) break;
      }
      mem.write(flag, 4, 1);
      check(0, call("pthread_join", thread, out));
      check(round == 0 ? 0x1234 : 0x5678, mem.read(out, 8));
      check(3, call("pthread_kill", thread, STOP));
    }
  }
}
