package dev.apksim.art;

import java.util.ArrayList;
import java.util.List;

/**
 * A method's name and descriptor, one object per VM, with what a call needs to know about the descriptor worked out
 * once. A call passes its arguments as DEX words: an int-like value or raw float bits in a long, a wide value in the
 * first of its two words, or a reference in a parallel Object array.
 */
final class MethodKey {
  static final byte INT = 0, WIDE = 1, UPPER = 2, REF = 3;

  final String name, descriptor, key, ret;
  final String[] params;
  /** Each argument word's kind, after the receiver. */
  final byte[] words;
  /** I, J, L or V. */
  final char returns;
  /** Answered by the VM for every receiver, before any DEX method: getClass, wait and notify. */
  final boolean intrinsic;

  MethodKey(String name, String descriptor) {
    this.name = name;
    this.descriptor = descriptor;
    key = (name + descriptor).intern();
    List<String> types = new ArrayList<>();
    int count = 0;
    int i = 1;
    while (descriptor.charAt(i) != ')') {
      int start = i;
      while (descriptor.charAt(i) == '[') i++;
      i = descriptor.charAt(i) == 'L' ? descriptor.indexOf(';', i) + 1 : i + 1;
      String t = descriptor.substring(start, i).intern();
      count += Vm.wide(t) ? 2 : 1;
      types.add(t);
    }
    params = types.toArray(String[]::new);
    ret = descriptor.substring(i + 1).intern();
    words = new byte[count];
    int w = 0;
    for (String t : params) {
      words[w++] = kind(t);
      if (Vm.wide(t)) words[w++] = UPPER;
    }
    returns = ret.equals("V") ? 'V' : letter(ret);
    intrinsic = key.equals("getClass()Ljava/lang/Class;") || Monitors.handles(key);
  }

  static byte kind(String type) { return Vm.reference(type) ? REF : Vm.wide(type) ? WIDE : INT; }
  static char letter(String type) { return Vm.reference(type) ? 'L' : Vm.wide(type) ? 'J' : 'I'; }

  @Override public String toString() { return key; }
}
