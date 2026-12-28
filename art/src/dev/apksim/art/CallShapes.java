package dev.apksim.art;

import java.lang.invoke.MethodHandles;
import java.util.HashMap;
import java.util.Map;

/**
 * JVM classes for calls between compiled methods. A call shape is the erased descriptor, each word being int, long or
 * Object. For each there is an abstract class with a typed call method, and an adapter that packs the arguments into
 * register arrays for a target that is not compiled. They depend on no guest class, so all VMs in a process share them.
 */
final class CallShapes {
  static final String PACKAGE = "dev/apksim/art/", CODE = PACKAGE + "CallCode", TARGET = PACKAGE + "CallTarget",
      VM = PACKAGE + "Vm", REFS = "[Ljava/lang/Object;", OBJECT = "Ljava/lang/Object;";
  private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

  /** One shape. Words beyond what a JVM call can pass have none, and such methods stay interpreted. */
  record Shape(String kinds, char returns, String internal, String descriptor, Class<?> adapter) {}
  private static final Map<String, Shape> SHAPES = new HashMap<>();

  private CallShapes() {}

  /** L, I or J for each argument, with the receiver. */
  static String kinds(MethodKey key, boolean receiver) {
    StringBuilder b = new StringBuilder(receiver ? "L" : "");
    for (byte k : key.words) if (k != MethodKey.UPPER) b.append(k == MethodKey.REF ? 'L' : k == MethodKey.WIDE ? 'J' : 'I');
    return b.toString();
  }

  static Shape of(MethodKey key, boolean receiver) {
    if (key.words.length + (receiver ? 1 : 0) > 250) return null;
    String kinds = kinds(key, receiver), id = kinds + "$" + key.returns;
    synchronized (SHAPES) {
      Shape known = SHAPES.get(id);
      if (known == null) SHAPES.put(id, known = define(kinds, key.returns, id));
      return known;
    }
  }

  private static String jvm(char kind) { return kind == 'L' ? OBJECT : String.valueOf(kind); }

  private static Shape define(String kinds, char returns, String id) {
    StringBuilder d = new StringBuilder("(");
    for (int i = 0; i < kinds.length(); i++) d.append(jvm(kinds.charAt(i)));
    String desc = d.append(')').append(jvm(returns)).toString();
    String name = PACKAGE + "CallShape$" + id, adapter = PACKAGE + "CallAdapter$" + id;

    ClassBytes shape = new ClassBytes(name, CODE, ClassBytes.SUPER | ClassBytes.ABSTRACT);
    shape.constructor();
    shape.method(ClassBytes.ABSTRACT, "call", desc, null);
    ClassBytes.Code c = shape.new Code(3);
    if (returns == 'I' || returns == 'J') { c.local(0x19, 1); c.constant(0); }
    c.local(0x19, 0);
    int word = 0;
    for (int i = 0; i < kinds.length(); i++) {
      char k = kinds.charAt(i);
      c.local(0x19, k == 'L' ? 2 : 1);
      c.constant(word);
      if (k == 'L') c.op(0x32);
      else { c.op(0x2f); if (k == 'I') c.op(0x88); }
      word += k == 'J' ? 2 : 1;
    }
    c.invoke(0xb6, name, "call", desc);
    if (returns == 'I') c.op(0x85);
    if (returns == 'I' || returns == 'J') c.op(0x50);
    if (returns != 'L') c.op(1);
    c.op(0xb0);
    shape.method(0, "enter", "([J" + REFS + ")" + OBJECT, c);

    ClassBytes adapt = new ClassBytes(adapter, name, ClassBytes.SUPER | ClassBytes.FINAL);
    adapt.constructor();
    // call: p = new long[target.size], r = new Object[target.size], words from target.base on, target.run(vm, p, r)
    int p = word + 1, r = word + 2, at = word + 3;
    c = adapt.new Code(word + 4);
    c.local(0x19, 0); c.field(0xb4, CODE, "target", "L" + TARGET + ";"); c.field(0xb4, TARGET, "size", "I");
    c.op(0xbc); c.u1(11); c.local(0x3a, p);
    c.local(0x19, 0); c.field(0xb4, CODE, "target", "L" + TARGET + ";"); c.field(0xb4, TARGET, "size", "I");
    c.type(0xbd, "java/lang/Object"); c.local(0x3a, r);
    c.local(0x19, 0); c.field(0xb4, CODE, "target", "L" + TARGET + ";"); c.field(0xb4, TARGET, "base", "I");
    c.local(0x36, at);
    int local = 1;
    for (int i = 0; i < kinds.length(); i++) {
      char k = kinds.charAt(i);
      c.local(0x19, k == 'L' ? r : p);
      c.local(0x15, at);
      if (local > 1) { c.constant(local - 1); c.op(0x60); }
      if (k == 'L') { c.local(0x19, local); c.op(0x53); }
      else {
        c.local(k == 'J' ? 0x16 : 0x15, local);
        if (k == 'I') c.op(0x85);
        c.op(0x50);
      }
      local += k == 'J' ? 2 : 1;
    }
    c.local(0x19, 0); c.field(0xb4, CODE, "target", "L" + TARGET + ";");
    c.local(0x19, 0); c.field(0xb4, CODE, "vm", "L" + VM + ";");
    c.local(0x19, p); c.local(0x19, r);
    c.invoke(0xb6, TARGET, "run", "(L" + VM + ";[J" + REFS + ")" + OBJECT);
    if (returns == 'L') c.op(0xb0);
    else {
      c.op(0x57);
      if (returns == 'V') c.op(0xb1);
      else {
        c.local(0x19, p); c.constant(0); c.op(0x2f);
        if (returns == 'I') { c.op(0x88); c.op(0xac); }
        else c.op(0xad);
      }
    }
    adapt.method(0, "call", desc, c);
    try {
      LOOKUP.defineClass(shape.finish());
      return new Shape(kinds, returns, name, desc, LOOKUP.defineClass(adapt.finish()));
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  /** A compiled method's class, initialized, with its constants handed over by the caller. */
  static CallCode instance(byte[] file) { return create(hidden(file)); }

  /** STRONG shares the engine's class loader data: a class loader's worth of metaspace less for each method. */
  static Class<?> hidden(byte[] file) {
    try {
      return LOOKUP.defineHiddenClass(file, true, MethodHandles.Lookup.ClassOption.STRONG).lookupClass();
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  static CallCode create(Class<?> code) {
    try {
      return (CallCode) code.getDeclaredConstructor().newInstance();
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  static CallCode adapter(Shape shape, CallTarget target, Vm vm) {
    CallCode code = create(shape.adapter);
    code.target = target;
    code.vm = vm;
    return code;
  }
}
