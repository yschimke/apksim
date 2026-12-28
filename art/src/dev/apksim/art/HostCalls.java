package dev.apksim.art;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Direct JVM calls for library methods. The first calls of a call site go through Core and Bridge. A site that is
 * called often gets a generated class with the same conversions around a plain call. It hands back to Core whenever the
 * receiver or an argument is not already what the JDK takes, which is where the bridge has more to do. A call that
 * HostHooks answers is never taken over.
 */
final class HostCalls {
  /** Calls of one site before it gets a class of its own. */
  static final int THRESHOLD = Integer.getInteger("apksim.art.hostCallThreshold", 48);
  /** Calls answered by a static method below: the receiver, the arguments, then the call's link. */
  private static final Map<String, String> OWN = new HashMap<>();
  static {
    String system = "Ljava/lang/System;.", thread = "Ljava/lang/Thread;.", atomic = "Ljava/util/concurrent/atomic/Atomic", o = CallShapes.OBJECT;
    OWN.put(system + "arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V", "arraycopy");
    OWN.put(system + "identityHashCode(Ljava/lang/Object;)I", "identityHashCode");
    OWN.put(thread + "currentThread()Ljava/lang/Thread;", "thread");
    OWN.put(thread + "getId()J", "threadId");
    // For a call through Object, Enum or a class of the app, whose receiver can be anything.
    OWN.put("equals(Ljava/lang/Object;)Z", "equal");
    OWN.put("hashCode()I", "hash");
    OWN.put("getClass()Ljava/lang/Class;", "type");
    OWN.put("ordinal()I", "ordinal");
    OWN.put("name()Ljava/lang/String;", "name");
    OWN.put("compareTo(Ljava/lang/Enum;)I", "order");
    for (String kind : new String[]{"Reference", "Integer", "Long"}) {
      String t = kind.equals("Reference") ? o : kind.equals("Integer") ? "I" : "J", owner = atomic + kind + "FieldUpdater;.";
      OWN.put(owner + "get(" + o + ")" + t, "read" + kind);
      OWN.put(owner + "set(" + o + t + ")V", "write");
      OWN.put(owner + "lazySet(" + o + t + ")V", "write");
      OWN.put(owner + "compareAndSet(" + o + t + t + ")Z", "swap");
    }
  }

  private static final String SELF = CallShapes.PACKAGE + "HostCalls", O = CallShapes.OBJECT, CODE = CallShapes.CODE,
      TARGET = "L" + CallShapes.TARGET + ";", OBJ = CallShapes.PACKAGE + "Vm$Obj";
  /** Shared by all VMs in the process. A class without a direct call is Void. */
  private static final Map<String, Class<?>> CLASSES = new ConcurrentHashMap<>();

  private HostCalls() {}

  /** The direct code for a call site, or null when Core keeps answering it. The fallback has the same shape. */
  static CallCode of(MethodLink link, CallCode fallback) {
    String owner = link.ref.owner(), id = owner + "." + link.key.key + link.kind;
    // One name can stand for different app classes in different VMs. What matters of them is their library superclass.
    DexClass guest = link.vm.definition(owner);
    String boot = guest == null ? owner : guest.platformParent == null ? "" : guest.platformParent;
    if (guest != null) id = "guest " + boot + "." + link.key.key + link.kind;
    Class<?> made = CLASSES.get(id);
    if (made == null) CLASSES.put(id, made = define(boot, guest != null, link)); // racing threads may both define it
    if (made == Void.class) return null;
    CallCode code = CallShapes.create(made);
    code.vm = link.vm;
    code.target = link;
    code.next = fallback;
    return code;
  }

  private static Class<?> define(String owner, boolean guest, MethodLink link) {
    MethodKey key = link.key;
    boolean isStatic = link.kind == MethodLink.STATIC;
    if (isStatic || link.kind == MethodLink.VIRTUAL) {
      String own = OWN.get(owner + "." + key.key);
      if (own == null && !isStatic && (guest || owner.equals("Ljava/lang/Object;") || owner.equals("Ljava/lang/Enum;") || !HostApi.boot(owner)))
        own = OWN.get(key.key);
      if (own != null) return generate(link, null, null, own, false);
    }
    Class<?> c = HostApi.type(owner);
    boolean creates = key.name.equals("<init>");
    if (c == null || HostApi.redirected(c) || !Modifier.isPublic(c.getModifiers()) || HostHooks.find(owner, key.key) != null
        || HostHooks.owner(owner, key.name, key.descriptor, key.params) != null) return Void.class;
    Class<?>[] params = new Class<?>[key.params.length];
    for (int i = 0; i < params.length; i++) {
      Class<?> base = params[i] = HostApi.type(key.params[i]);
      while (base != null && base.isArray()) base = base.componentType();
      if (base == null || !Modifier.isPublic(base.getModifiers())) return Void.class;
    }
    boolean last = false; // a peer cannot override it either
    if (creates) {
      if (guest) return Void.class;
      // Exceptions keep the guest's object and stack. Core makes those.
      if (Throwable.class.isAssignableFrom(c) || Modifier.isAbstract(c.getModifiers())) return Void.class;
      try { c.getConstructor(params); }
      catch (NoSuchMethodException e) { return Void.class; }
    } else {
      Method m = Core.method(c, key.name, params, key.ret, isStatic);
      if (m == null || !Modifier.isPublic(m.getModifiers()) || !m.getReturnType().descriptorString().equals(key.ret)
          || m.getDeclaringClass() == Object.class) return Void.class;
      last = !isStatic && (Modifier.isFinal(m.getModifiers()) || Modifier.isFinal(c.getModifiers()));
      if (guest && !last) return Void.class;
    }
    return generate(link, c, params, null, last);
  }

  private static Class<?> generate(MethodLink link, Class<?> c, Class<?>[] params, String own, boolean last) {
    MethodKey key = link.key;
    boolean receiver = link.kind != MethodLink.STATIC, creates = own == null && key.name.equals("<init>");
    CallShapes.Shape shape = CallShapes.of(key, receiver);
    ClassBytes file = new ClassBytes(CallShapes.PACKAGE + "HostCall", shape.internal(), ClassBytes.SUPER | ClassBytes.FINAL);
    file.constructor();
    int n = shape.kinds().length(), words = 1;
    int[] at = new int[n], raw = new int[n]; // each argument's local, and the local of the library's own object in it
    for (int i = 0; i < n; i++) { at[i] = words; words += shape.kinds().charAt(i) == 'J' ? 2 : 1; }
    int locals = words;
    for (int i = 0; i < n; i++) if (shape.kinds().charAt(i) == 'L') raw[i] = locals++;
    ClassBytes.Code b = file.new Code(locals);
    java.io.ByteArrayOutputStream types = new java.io.ByteArrayOutputStream();
    frame(types, file.type(file.name));
    for (int i = 0; i < n; i++) switch (shape.kinds().charAt(i)) {
      case 'I' -> types.write(1);
      case 'J' -> types.write(4);
      default -> frame(types, file.type("java/lang/Object"));
    }
    for (int i = words; i < locals; i++) frame(types, file.type("java/lang/Object"));
    b.frameLocals(types.toByteArray(), 1 + n + locals - words);

    int first = receiver ? 1 : 0;
    ClassBytes.Label slow = new ClassBytes.Label(), start = new ClassBytes.Label(), end = new ClassBytes.Label();
    for (int i = 0; i < n; i++) if (shape.kinds().charAt(i) == 'L') {
      b.local(0x19, at[i]);
      if (own == null) b.invoke(0xb8, SELF, i == 0 && creates ? "fresh" : i == 0 && receiver ? last ? "data" : "receiver"
          : params[i - first] == Object.class ? key.name.equals("equals") ? "compared" : "value" : "data", "(" + O + ")" + O);
      b.local(0x3a, raw[i]);
    }
    if (own == null) {
      if (receiver) {
        b.local(0x19, raw[0]);
        b.type(0xc1, creates ? OBJ : internal(c));
        b.jump(0x99, slow);
      }
      for (int i = first; i < n; i++) {
        if (shape.kinds().charAt(i) != 'L' || params[i - first] == Object.class && !key.name.equals("equals")) continue;
        ClassBytes.Label good = new ClassBytes.Label();
        b.local(0x19, raw[i]);
        b.jump(0xc6, good);
        b.local(0x19, raw[i]);
        if (params[i - first] == Object.class) { b.type(0xc1, OBJ); b.jump(0x9a, slow); }
        else { b.type(0xc1, internal(params[i - first])); b.jump(0x99, slow); }
        b.bind(good);
      }
    }
    b.place(start);
    if (creates) {
      b.local(0x19, raw[0]);
      b.type(0xc0, OBJ);
      b.type(0xbb, internal(c));
      b.op(0x59);
    } else if (receiver) {
      b.local(0x19, raw[0]);
      if (own == null) b.type(0xc0, internal(c));
    }
    for (int i = first; i < n; i++) {
      char k = shape.kinds().charAt(i);
      b.local(k == 'L' ? 0x19 : k == 'J' ? 0x16 : 0x15, k == 'L' ? raw[i] : at[i]);
      if (own != null) continue;
      switch (key.params[i - first]) {
        case "F" -> b.invoke(0xb8, "java/lang/Float", "intBitsToFloat", "(I)F");
        case "D" -> b.invoke(0xb8, "java/lang/Double", "longBitsToDouble", "(J)D");
        case "Z", "B", "S", "C", "I", "J", "Ljava/lang/Object;" -> {}
        default -> b.type(0xc0, internal(params[i - first]));
      }
    }
    String desc = key.descriptor;
    if (own != null) {
      b.local(0x19, 0);
      b.field(0xb4, CODE, "target", TARGET);
      desc = "(" + (receiver ? O : "") + arguments(key) + TARGET + ")" + (key.returns == 'L' ? O : key.returns);
      b.invoke(0xb8, SELF, own, desc);
    } else if (creates) {
      b.invoke(0xb7, internal(c), "<init>", desc);
      b.field(0xb5, OBJ, "data", O);
    } else if (c.isInterface()) b.interfaceCall(isStatic(link), internal(c), key.name, desc);
    else b.invoke(isStatic(link) ? 0xb8 : 0xb6, internal(c), key.name, desc);
    b.place(end);
    switch (key.ret) {
      case "V" -> b.op(0xb1);
      case "F" -> { b.invoke(0xb8, "java/lang/Float", "floatToRawIntBits", "(F)I"); b.op(0xac); }
      case "D" -> { b.invoke(0xb8, "java/lang/Double", "doubleToRawLongBits", "(D)J"); b.op(0xad); }
      case "J" -> b.op(0xad);
      case "Z", "B", "S", "C", "I" -> b.op(0xac);
      default -> {
        if (receiver) { b.local(0x19, raw[0]); b.local(0x19, at[0]); }
        else { b.op(1); b.op(1); }
        b.local(0x19, 0);
        b.invoke(0xb8, SELF, "result", "(" + O + O + O + "L" + CODE + ";)" + O);
        b.op(0xb0);
      }
    }
    ClassBytes.Label handler = new ClassBytes.Label();
    b.handler(handler);
    b.local(0x19, 0);
    b.invoke(0xb8, SELF, "thrown", "(Ljava/lang/Throwable;L" + CODE + ";)Ljava/lang/Throwable;");
    b.op(0xbf);
    // The engine's own methods throw as an instruction would.
    if (own == null) b.range(start, end, handler);
    b.bind(slow);
    b.local(0x19, 0);
    b.field(0xb4, CODE, "next", "L" + CODE + ";");
    b.type(0xc0, shape.internal());
    for (int i = 0; i < n; i++) {
      char k = shape.kinds().charAt(i);
      b.local(k == 'L' ? 0x19 : k == 'J' ? 0x16 : 0x15, at[i]);
    }
    b.invoke(0xb6, shape.internal(), "call", shape.descriptor());
    b.op(switch (shape.returns()) { case 'V' -> 0xb1; case 'I' -> 0xac; case 'J' -> 0xad; default -> 0xb0; });
    file.method(0, "call", shape.descriptor(), b);
    return CallShapes.hidden(file.finish());
  }

  private static String arguments(MethodKey key) {
    StringBuilder b = new StringBuilder();
    for (String t : key.params) b.append(Vm.reference(t) ? O : String.valueOf(MethodKey.letter(t)));
    return b.toString();
  }

  private static boolean isStatic(MethodLink link) { return link.kind == MethodLink.STATIC; }
  private static String internal(Class<?> c) { return c.getName().replace('.', '/'); }
  private static void frame(java.io.ByteArrayOutputStream types, int index) {
    types.write(7);
    types.write(index >> 8);
    types.write(index);
  }

  // ---- What the generated classes call

  /** The new object a constructor call fills in, unless the class is the app's. Null: Core constructs it. */
  static Object fresh(Object o) { return o instanceof Inst ? null : o; }

  /** Whether data is exactly the library object that its wrapper's type names, which settles all the bridge asks. */
  private static boolean wraps(Vm.Obj w, Object data) { return data != null && Vm.hostType(data.getClass()) == w.type; }

  /** The library object behind a receiver. An app's subclass has overrides the direct call would run into. */
  static Object receiver(Object o) {
    if (!(o instanceof Vm.Obj w)) return o;
    Object data = w.data;
    if (wraps(w, data)) return data;
    data = Bridge.data(w);
    return data == null || data instanceof HostPeer ? o : data;
  }

  /** An argument of a library type. A guest object has a peer from the first call that needed one. */
  static Object data(Object o) {
    if (!(o instanceof Vm.Obj w)) return o;
    Object data = w.data;
    if (wraps(w, data)) return data;
    data = Bridge.data(w);
    return data != null ? data : w.peer != null ? w.peer : o;
  }

  static Object value(Object o) {
    if (!(o instanceof Vm.Obj w)) return o;
    Object data = w.data;
    return wraps(w, data) ? data : data == null ? o : Bridge.value(w);
  }
  static Object compared(Object o) { return value(o); }

  static Object result(Object value, Object target, Object receiver, CallCode code) {
    return value == target && receiver != null ? receiver : value instanceof Inst ? value : code.vm.bridge.toGuest(value);
  }

  static Throwable thrown(Throwable t, CallCode code) { return code.vm.bridge.toGuest(t); }

  static void arraycopy(Object from, int start, Object to, int offset, int length, CallTarget link) {
    Interpreter.arrayCopy(((MethodLink) link).vm, from, start, to, offset, length);
  }

  static int identityHashCode(Object o, CallTarget link) { return System.identityHashCode(Interpreter.identity(o)); }

  /** An app class that inherits a method from java.lang.Object, with no platform class between. */
  private static boolean plain(Object self) {
    return self instanceof Inst i && i.cls.platformParent.equals("Ljava/lang/Object;");
  }

  private static Object core(CallTarget target, Object self, Object... args) {
    MethodLink link = (MethodLink) target;
    Object[] words = new Object[1 + args.length];
    words[0] = self;
    System.arraycopy(args, 0, words, 1, args.length);
    return link.vm.dispatch(link.vm.receiverType(self, link.ref), link.key, self, words, null);
  }

  /** A library value that only compares with its own kind, so no guest object needs a peer for it. */
  private static Object simple(Object self) {
    Object d = self instanceof Vm.Obj w ? w.data : self;
    return d instanceof String || d instanceof Number || d instanceof Boolean || d instanceof Character
        ? self == d || wraps((Vm.Obj) self, d) ? d : null : null;
  }

  static int equal(Object self, Object other, CallTarget link) {
    if (plain(self)) return self == other ? 1 : 0;
    Object d = simple(self);
    return d != null ? d.equals(value(other)) ? 1 : 0 : (int) core(link, self, other);
  }

  static int hash(Object self, CallTarget link) {
    if (plain(self)) return System.identityHashCode(self);
    Object d = simple(self);
    return d != null ? d.hashCode() : (int) core(link, self);
  }

  static Object type(Object self, CallTarget link) {
    return self instanceof Inst i ? ((MethodLink) link).vm.classObject(i.type) : core(link, self);
  }

  static int ordinal(Object self, CallTarget link) {
    return self instanceof Inst i && i.data instanceof GuestEnums.Value v ? v.ordinal() : (int) core(link, self);
  }

  static Object name(Object self, CallTarget link) {
    return self instanceof Inst i && i.data instanceof GuestEnums.Value v ? v.name() : core(link, self);
  }

  static int order(Object self, Object other, CallTarget link) {
    return self instanceof Inst i && other instanceof Inst j && i.cls == j.cls && i.data instanceof GuestEnums.Value v
        && j.data instanceof GuestEnums.Value w ? v.ordinal() - w.ordinal() : (int) core(link, self, other);
  }

  static Object thread(CallTarget link) { return ((MethodLink) link).vm.threads.current(); }

  static long threadId(Object self, CallTarget link) {
    return self instanceof Vm.Obj o && o.data instanceof GuestThreads.State s ? s.id : ((Number) core(link, self)).longValue();
  }

  private static Slot slot(Object self, Object o, CallTarget link) {
    return ((FieldUpdater) ((Vm.Obj) self).data).slot(((MethodLink) link).vm, o);
  }
  private static Object checked(Object self, Object value, CallTarget link) {
    return ((FieldUpdater) ((Vm.Obj) self).data).check(((MethodLink) link).vm, value);
  }
  static Object readReference(Object self, Object o, CallTarget link) { return slot(self, o, link).get(); }
  static int readInteger(Object self, Object o, CallTarget link) { return (int) slot(self, o, link).get(); }
  static long readLong(Object self, Object o, CallTarget link) { return (long) slot(self, o, link).get(); }
  static void write(Object self, Object o, Object v, CallTarget link) { slot(self, o, link).set(checked(self, v, link)); }
  static void write(Object self, Object o, int v, CallTarget link) { slot(self, o, link).set(v); }
  static void write(Object self, Object o, long v, CallTarget link) { slot(self, o, link).set(v); }
  static int swap(Object self, Object o, Object want, Object v, CallTarget link) {
    return slot(self, o, link).compareAndSet(want, checked(self, v, link)) ? 1 : 0;
  }
  static int swap(Object self, Object o, int want, int v, CallTarget link) { return slot(self, o, link).compareAndSet(want, v) ? 1 : 0; }
  static int swap(Object self, Object o, long want, long v, CallTarget link) { return slot(self, o, link).compareAndSet(want, v) ? 1 : 0; }
}
