package dev.apksim.webview;

import java.util.HashMap;
import java.util.Map;

/** A key as PageField sends it, by its number on a Mac's keyboard, for Chromium's Input.dispatchKeyEvent. */
final class Keys {
  private Keys() {}

  static final int ALT = 1, CTRL = 2, META = 4, SHIFT = 8;

  /** KeyboardEvent's key and code, the keyCode, the text it types, whether it is of the number pad, and its location. */
  record Key(String key, String code, int number, String text, boolean pad, int location) {}

  private static final Map<Integer, Key> KEYS = new HashMap<>();

  private static void named(int mac, String key, String code, int number, String text, int location) {
    KEYS.put(mac, new Key(key, code, number, text, location == 3, location));
  }

  /** One that types what Java says: key and text are null. */
  private static void typed(int mac, String code, int number) {
    KEYS.put(mac, new Key(null, code, number, null, false, 0));
  }

  static {
    int[] letters = {0, 11, 8, 2, 14, 3, 5, 4, 34, 38, 40, 37, 46, 45, 31, 35, 12, 15, 1, 17, 32, 9, 13, 7, 16, 6}, digits = {29, 18, 19, 20, 21, 23, 22, 26, 28, 25};
    int[] pad = {82, 83, 84, 85, 86, 87, 88, 89, 91, 92}, functions = {122, 120, 99, 118, 96, 97, 98, 100, 101, 109, 103, 111};
    for (int i = 0; i < 26; i++) typed(letters[i], "Key" + (char) ('A' + i), 'A' + i);
    for (int i = 0; i < 10; i++) {
      typed(digits[i], "Digit" + i, '0' + i);
      KEYS.put(pad[i], new Key(null, "Numpad" + i, 96 + i, null, true, 3));
    }
    for (int i = 0; i < 12; i++) named(functions[i], "F" + (i + 1), "F" + (i + 1), 112 + i, "", 0);
    named(36, "Enter", "Enter", 13, "\r", 0);
    named(76, "Enter", "NumpadEnter", 13, "\r", 3);
    named(48, "Tab", "Tab", 9, "", 0);
    typed(49, "Space", 32);
    named(51, "Backspace", "Backspace", 8, "", 0);
    named(117, "Delete", "Delete", 46, "", 0);
    named(53, "Escape", "Escape", 27, "", 0);
    named(123, "ArrowLeft", "ArrowLeft", 37, "", 0);
    named(124, "ArrowRight", "ArrowRight", 39, "", 0);
    named(125, "ArrowDown", "ArrowDown", 40, "", 0);
    named(126, "ArrowUp", "ArrowUp", 38, "", 0);
    named(115, "Home", "Home", 36, "", 0);
    named(119, "End", "End", 35, "", 0);
    named(116, "PageUp", "PageUp", 33, "", 0);
    named(121, "PageDown", "PageDown", 34, "", 0);
    named(114, "Insert", "Insert", 45, "", 0);
    named(56, "Shift", "ShiftLeft", 16, "", 1);
    named(60, "Shift", "ShiftRight", 16, "", 2);
    named(59, "Control", "ControlLeft", 17, "", 1);
    named(62, "Control", "ControlRight", 17, "", 2);
    named(58, "Alt", "AltLeft", 18, "", 1);
    named(61, "Alt", "AltRight", 18, "", 2);
    named(55, "Meta", "MetaLeft", 91, "", 1);
    named(54, "Meta", "MetaRight", 92, "", 2);
    named(57, "CapsLock", "CapsLock", 20, "", 0);
    typed(27, "Minus", 189);
    typed(24, "Equal", 187);
    typed(33, "BracketLeft", 219);
    typed(30, "BracketRight", 221);
    typed(42, "Backslash", 220);
    typed(41, "Semicolon", 186);
    typed(39, "Quote", 222);
    typed(43, "Comma", 188);
    typed(47, "Period", 190);
    typed(44, "Slash", 191);
    typed(50, "Backquote", 192);
    KEYS.put(65, new Key(null, "NumpadDecimal", 110, null, true, 3));
    KEYS.put(69, new Key(null, "NumpadAdd", 107, null, true, 3));
    KEYS.put(78, new Key(null, "NumpadSubtract", 109, null, true, 3));
    KEYS.put(67, new Key(null, "NumpadMultiply", 106, null, true, 3));
    KEYS.put(75, new Key(null, "NumpadDivide", 111, null, true, 3));
  }

  static Key of(int mac, String types) {
    Key k = KEYS.get(mac);
    if (k == null) return new Key(types.isEmpty() ? "Unidentified" : types, "", 0, types, false, 0);
    return k.key() != null ? k : new Key(types.isEmpty() ? "Unidentified" : types, k.code(), k.number(), types, k.pad(), k.location());
  }

  /** NSEvent's modifier flags, as PageField has them. */
  static int modifiers(int flags) {
    return ((flags & 1 << 17) != 0 ? SHIFT : 0) | ((flags & 1 << 18) != 0 ? CTRL : 0) | ((flags & 1 << 19) != 0 ? ALT : 0) | ((flags & 1 << 20) != 0 ? META : 0);
  }
}
