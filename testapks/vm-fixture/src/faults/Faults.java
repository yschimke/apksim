package faults;

import java.util.ArrayList;
import java.util.List;

/**
 * What a phone does when something ends or is missing. FaultsTest compares each answer with faults.txt, which build.sh
 * writes by running this on a JVM. MissingLib and MissingFace are compiled and then left out, on the JVM and in the DEX.
 */
public class Faults {
  static final int BIG = Integer.parseInt("2147483647");
  static volatile Object sink;

  /** A signal that waits up to three seconds, so that a deadlock is an answer and not a hang. */
  static class Signal {
    private boolean set;
    synchronized void set() { set = true; notifyAll(); }
    synchronized String await() {
      long end = System.nanoTime() + 3_000_000_000L;
      try { while (!set && System.nanoTime() < end) wait(100); } catch (InterruptedException e) { return "interrupted"; }
      return set ? "ok" : "BLOCKED";
    }
  }

  // Virtual and super calls check no initialization, so the worker runs while the initializer waits for it.
  static class Virtual extends Thread {
    final Signal done = new Signal();
    static final String result;
    static { Virtual v = new Virtual(); v.start(); result = v.done.await(); }
    void work() { done.set(); }
    @Override public void run() { work(); }
  }

  static class Quiet extends Thread { @Override public void run() { if (sink == this) throw new IllegalStateException(); } }
  static class Super extends Quiet {
    final Signal done = new Signal();
    static final String result;
    static { Super s = new Super(); s.start(); result = s.done.await(); }
    @Override public void run() { super.run(); done.set(); }
  }

  /** A static call does check: this thread has to wait for the initializer. */
  static class Static {
    static final List<String> order = new ArrayList<>();
    static { new Thread(() -> { touch(); }).start(); try { Thread.sleep(100); } catch (InterruptedException e) {} synchronized (Faults.class) { order.add("initialized"); } }
    static void touch() { synchronized (Faults.class) { order.add("used"); Faults.class.notifyAll(); } }
  }

  static String initializers() throws InterruptedException {
    String s = Virtual.result + " " + Super.result;
    synchronized (Faults.class) {
      // The class is initialized under this lock: its other thread is held back by the initializer, not by us.
      s += " " + Static.order.size();
      long end = System.nanoTime() + 3_000_000_000L;
      while (Static.order.size() < 2 && System.nanoTime() < end) Faults.class.wait(100);
      return s + Static.order;
    }
  }

  static String array(int kind) {
    try {
      switch (kind) {
        case 0: sink = new long[BIG]; break;
        case 1: sink = new Object[BIG]; break;
        case 2: sink = new int[BIG][]; break;
        default: sink = new ArrayList<Object>(BIG);
      }
      return "made";
    } catch (OutOfMemoryError e) { return "caught"; }
  }

  static void allocate(StringBuilder s) { try { sink = new long[BIG]; } finally { s.append("finally "); } }

  static String memory() {
    StringBuilder s = new StringBuilder();
    for (int i = 0; i < 4; i++) s.append(array(i)).append(' ');
    try { allocate(s); } catch (Throwable t) { s.append(t instanceof OutOfMemoryError); }
    return s.toString();
  }

  static class Child extends MissingLib { int v() { return 1; } }
  static class Grandchild extends Child {}
  static class Face implements MissingFace { int v() { return 2; } }
  interface Wide extends MissingFace {}
  static class Deep implements Wide { int v() { return 3; } }
  static class Present { static int n = 4; }

  static String construct(int kind) {
    try {
      switch (kind) {
        case 0: return "" + new Child().v();
        case 1: return "" + new Grandchild().v();
        case 2: return "" + new Face().v();
        case 3: return "" + new Deep().v();
        default: return "" + Present.n;
      }
    } catch (LinkageError e) { return e.getClass().getSimpleName(); }
  }

  static String find(String name, boolean init) {
    try { return Class.forName("faults.Faults$" + name, init, Faults.class.getClassLoader()).getSimpleName(); }
    catch (Throwable t) { return t.getClass().getSimpleName(); }
  }

  static String libraries() {
    StringBuilder s = new StringBuilder();
    for (int n = 0; n < 2; n++) for (int i = 0; i < 5; i++) s.append(construct(i)).append(' ');
    for (String c : new String[]{"Child", "Grandchild", "Face", "Wide", "Deep", "Present", "None"}) s.append(find(c, true)).append(' ').append(find(c, false)).append(' ');
    return s.toString();
  }

  static String ended() throws InterruptedException {
    Thread t = new Thread(() -> { try { Thread.sleep(200); } catch (InterruptedException e) {} });
    t.start();
    long start = System.nanoTime();
    synchronized (t) {
      while (t.isAlive()) {
        t.wait(3000);
        if (System.nanoTime() - start > 2_500_000_000L) return "NOT NOTIFIED";
      }
    }
    return "ok " + t.getState() + t.isAlive() + (t.getThreadGroup() == null);
  }

  public static String run(int part) throws Exception {
    switch (part) {
      case 0: return initializers();
      case 1: return memory();
      case 2: return libraries();
      default: return ended();
    }
  }

  public static void main(String[] args) throws Exception { for (int i = 0; i < 4; i++) System.out.println(run(i)); }
}
