package dev.apksim.art;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** A type descriptor in one VM: its class, its Class object, and which receivers were found to be instances. */
final class TypeLink {
  final Vm vm;
  final String descriptor;
  final Vm.Type literal;
  private DexClass cls;
  private volatile boolean resolved;

  private static int ids;
  /** Spreads types over the per-class answers. Equal numbers only cost speed. */
  private final int id = ids++;
  DexClass yes;
  private Class<?> hostYes, hostNo;
  // Answers by DexClass, host Class, or the descriptor of a framework object.
  private volatile Map<Object, Boolean> answers;

  TypeLink(Vm vm, String descriptor) {
    this.vm = vm;
    this.descriptor = descriptor.intern();
    literal = new Vm.Type(this.descriptor);
  }

  /** The APK's class, or null for a type outside the APK. */
  DexClass cls() {
    if (!resolved) {
      cls = vm.definition(descriptor);
      resolved = true;
    }
    return cls;
  }

  private boolean answer(Object from, String actual, Object value) {
    Map<Object, Boolean> all = answers;
    if (all == null) synchronized (this) {
      if ((all = answers) == null) answers = all = new ConcurrentHashMap<>(4);
    }
    Boolean known = all.get(from);
    if (known == null) {
      known = vm.assignable(actual, descriptor) || value != null && Core.isInstance(value, descriptor);
      all.put(from, known);
    }
    return known;
  }

  /** instanceof, for a value which is not null. */
  boolean accepts(Object value) {
    if (value instanceof Inst o) {
      DexClass c = o.cls;
      int at = id & c.is.length - 1;
      if (c == yes || c.is[at] == this) return true;
      if (c.isNot[at] == this) return false;
      boolean result = answer(c, c.type, null); // Inst.Keyed is Comparable to the host whatever its class says
      (result ? c.is : c.isNot)[at] = this;
      if (result) yes = c;
      return result;
    }
    if (value instanceof Vm.Obj o)
      return answer(o.type, o.type, null) || Core.isInstance(value, descriptor);
    if (value instanceof Vm.Type) return answer(Vm.Type.class, "Ljava/lang/Class;", value);
    Class<?> c = value.getClass();
    if (value instanceof Object[]) return vm.assignable(vm.arrayType(value), descriptor) || Core.isInstance(value, descriptor);
    if (c == hostYes) return true;
    if (c == hostNo) return false;
    boolean result = answer(c, Vm.hostType(c), value);
    if (result) hostYes = c; else hostNo = c;
    return result;
  }

  /** An array of this array type. */
  Object array(int n) {
    if (descriptor.equals("[Ljava/lang/Object;")) return new Object[n];
    return Interpreter.newArray(vm, descriptor, n);
  }

  Object cast(Object value) {
    if (value != null && !accepts(value)) throw new ClassCastException(vm.binaryName(vm.type(value)) + " cannot be cast to " + vm.binaryName(descriptor));
    return value;
  }

  @Override public String toString() { return descriptor; }
}
