package dev.apksim.art;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** The C formats of printf and scanf. */
final class ArmFormat {
  private ArmFormat() {}

  private static boolean digit(int c) { return c >= '0' && c <= '9'; }
  static boolean space(int c) { return c == ' ' || c >= 9 && c <= 13; }

  static byte[] print(ArmMemory mem, long format, ArmArgs args, int errno) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (long p = format; ; ) {
      int c = (int) mem.read(p++, 1);
      if (c == 0) return out.toByteArray();
      if (c != '%') { out.write(c); continue; }
      boolean left = false, plus = false, blank = false, alternate = false, zero = false;
      for (;; ) {
        c = (int) mem.read(p++, 1);
        if (c == '-') left = true;
        else if (c == '+') plus = true;
        else if (c == ' ') blank = true;
        else if (c == '#') alternate = true;
        else if (c == '0') zero = true;
        else if (c != '\'') break;
      }
      int width = 0, precision = -1;
      if (c == '*') {
        width = (int) args.next();
        if (width < 0) { left = true; width = -width; }
        c = (int) mem.read(p++, 1);
      } else for (; digit(c); c = (int) mem.read(p++, 1)) width = Math.min(width * 10 + c - '0', 1 << 24);
      if (c == '.') {
        c = (int) mem.read(p++, 1);
        if (c == '*') { precision = Math.max(-1, (int) args.next()); c = (int) mem.read(p++, 1); }
        else for (precision = 0; digit(c); c = (int) mem.read(p++, 1)) precision = Math.min(precision * 10 + c - '0', 1 << 24);
      }
      if (width > 1 << 23 || precision > 1 << 23) throw new IllegalArgumentException("ARM64 printf width");
      int size = 4;
      for (;; c = (int) mem.read(p++, 1)) {
        if (c == 'l' || c == 'j' || c == 'z' || c == 't' || c == 'q') size = 8;
        else if (c == 'L') size = 16;
        else if (c == 'h') size = size == 2 ? 1 : 2;
        else break;
      }
      byte[] body;
      String sign = "";
      switch (c) {
        case '%' -> { out.write('%'); continue; }
        case 'd', 'i', 'D', 'u', 'U', 'x', 'X', 'o', 'O', 'p' -> {
          long value = args.next();
          boolean signed = c == 'd' || c == 'i' || c == 'D';
          if (c == 'p') { size = 8; alternate = true; }
          if (size < 8) value = signed ? ArmCpu.signed(value, 8 * size) : value & ArmCpu.mask(8 * size);
          if (signed) { sign = value < 0 ? "-" : plus ? "+" : blank ? " " : ""; if (value < 0) value = -value; }
          String text = c == 'x' || c == 'X' || c == 'p' ? Long.toHexString(value)
              : c == 'o' || c == 'O' ? Long.toOctalString(value) : Long.toUnsignedString(value);
          if (c == 'X') text = text.toUpperCase(java.util.Locale.ROOT);
          if (value == 0 && precision == 0) text = "";
          if (precision > text.length()) text = "0".repeat(precision - text.length()) + text;
          if (alternate && c == 'o' && !text.startsWith("0")) text = "0" + text;
          if (alternate && (value != 0 || c == 'p')) sign = c == 'X' ? "0X" : c == 'x' || c == 'p' ? "0x" : sign;
          if (precision >= 0) zero = false;
          body = text.getBytes(StandardCharsets.ISO_8859_1);
        }
        case 'c', 'C' -> {
          int value = (int) args.next();
          body = size == 8 || c == 'C' ? Character.toString(value).getBytes(StandardCharsets.UTF_8) : new byte[]{(byte) value};
          zero = false;
        }
        case 's', 'S' -> {
          long at = args.next();
          zero = false;
          if (at == 0) body = "(null)".getBytes(StandardCharsets.UTF_8);
          else if (size == 8 || c == 'S') {
            StringBuilder text = new StringBuilder();
            for (int cp; (cp = (int) mem.read(at, 4)) != 0; at += 4) text.appendCodePoint(cp);
            body = text.toString().getBytes(StandardCharsets.UTF_8);
          } else body = mem.get(at, ArmLibc.size(mem.find(at, 0, precision < 0 ? 64L << 20 : precision)));
          if (precision >= 0 && body.length > precision) body = Arrays.copyOf(body, precision);
        }
        case 'm' -> body = ArmLibc.errorText(errno).getBytes(StandardCharsets.UTF_8);
        case 'e', 'E', 'f', 'F', 'g', 'G', 'a', 'A' -> {
          double value = size == 16 ? args.quad() : args.real();
          if (Double.doubleToRawLongBits(value) < 0 && !Double.isNaN(value)) sign = "-"; else sign = plus ? "+" : blank ? " " : "";
          value = Math.abs(value);
          String text;
          if (Double.isNaN(value) || Double.isInfinite(value)) {
            text = Double.isNaN(value) ? "nan" : "inf";
            zero = false;
          } else text = real(value, c | 32, precision, alternate);
          if (c < 'a') text = text.toUpperCase(java.util.Locale.ROOT);
          if (text.startsWith("0x") || text.startsWith("0X")) { sign += text.substring(0, 2); text = text.substring(2); }
          body = text.getBytes(StandardCharsets.ISO_8859_1);
        }
        case 'n' -> { mem.write(args.next(), Math.min(size, 8), out.size()); continue; }
        default -> throw new UnsupportedOperationException("ARM64 printf %" + (char) c);
      }
      int pad = width - sign.length() - body.length;
      if (!left && !zero) for (; pad > 0; pad--) out.write(' ');
      out.writeBytes(sign.getBytes(StandardCharsets.ISO_8859_1));
      if (!left) for (; pad > 0; pad--) out.write('0');
      out.writeBytes(body);
      for (; pad > 0; pad--) out.write(' ');
      if (out.size() > 64 << 20) throw new IllegalArgumentException("ARM64 printf limit");
    }
  }

  private static String exponent(BigDecimal value, int precision, boolean point) {
    BigDecimal r = value.round(new MathContext(precision + 1, RoundingMode.HALF_EVEN));
    String digits = r.unscaledValue().toString();
    int exp = value.signum() == 0 ? 0 : digits.length() - 1 - r.scale();
    digits = digits.length() > precision ? digits.substring(0, precision + 1) : digits + "0".repeat(precision + 1 - digits.length());
    return digits.charAt(0) + (precision > 0 || point ? "." : "") + digits.substring(1)
        + (exp < 0 ? "e-" : "e+") + (Math.abs(exp) < 10 ? "0" : "") + Math.abs(exp);
  }

  private static String real(double value, int kind, int precision, boolean alternate) {
    if (kind == 'a') {
      String text = Double.toHexString(value); // 0x1.8p1, with a sign on the exponent in C
      int p = text.indexOf('p');
      String digits = text.substring(4, p), exp = text.substring(p + 1);
      if (digits.equals("0")) digits = "";
      if (precision >= 0 && digits.length() > precision) {
        long bits = Double.doubleToRawLongBits(value), drop = 52 - 4L * precision;
        double rounded = Double.longBitsToDouble(bits + (1L << drop - 1) & -(1L << drop));
        return real(rounded, kind, precision, alternate);
      }
      if (precision > digits.length()) digits += "0".repeat(precision - digits.length());
      return text.substring(0, 3) + (digits.isEmpty() && !alternate ? "" : ".") + digits + "p" + (exp.startsWith("-") ? "" : "+") + exp;
    }
    if (precision < 0) precision = 6;
    BigDecimal exact = new BigDecimal(value);
    if (kind == 'e') return exponent(exact, precision, alternate);
    if (kind == 'f') return exact.setScale(precision, RoundingMode.HALF_EVEN).toPlainString() + (alternate && precision == 0 ? "." : "");
    if (precision == 0) precision = 1;
    String e = exponent(exact, precision - 1, alternate);
    int exp = Integer.parseInt(e.substring(e.indexOf('e') + 1).replace("+", ""));
    String text = exp < -4 || exp >= precision ? e.substring(0, e.indexOf('e'))
        : exact.setScale(precision - 1 - exp, RoundingMode.HALF_EVEN).toPlainString();
    if (!alternate && text.contains(".")) text = text.replaceAll("\\.?0+$", "");
    return exp < -4 || exp >= precision ? text + e.substring(e.indexOf('e')) : text;
  }

  // -- Input

  interface Input {
    int peek(); // -1 at the end
    void advance();
  }

  /** Bytes consumed by a number at the start of {@code text}, which may be 0. It has no leading space. */
  static int realLength(String s) {
    int i = 0, n = s.length();
    if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
    String rest = s.substring(i).toLowerCase(java.util.Locale.ROOT);
    if (rest.startsWith("infinity")) return i + 8;
    if (rest.startsWith("inf")) return i + 3;
    if (rest.startsWith("nan")) {
      int close = rest.startsWith("nan(") ? rest.indexOf(')') : -1;
      return close > 0 && rest.substring(4, close).matches("[a-z0-9_]*") ? i + close + 1 : i + 3;
    }
    boolean hex = rest.startsWith("0x") && rest.length() > 2
        && (Character.digit(rest.charAt(2), 16) >= 0 || rest.charAt(2) == '.' && rest.length() > 3 && Character.digit(rest.charAt(3), 16) >= 0);
    if (hex) i += 2;
    int digits = 0;
    boolean point = false;
    for (; i < n; i++) {
      char c = s.charAt(i);
      if (c == '.' && !point) point = true;
      else if (c < 128 && Character.digit(c, hex ? 16 : 10) >= 0) digits++;
      else break;
    }
    if (digits == 0) return 0;
    int end = i;
    if (i < n && (s.charAt(i) | 32) == (hex ? 'p' : 'e')) {
      i++;
      if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
      int start = i;
      while (i < n && digit(s.charAt(i))) i++;
      if (i > start) end = i;
    }
    return end;
  }

  static double parse(String s) {
    String t = s.toLowerCase(java.util.Locale.ROOT);
    boolean negative = t.startsWith("-");
    if (negative || t.startsWith("+")) t = t.substring(1);
    double value = t.startsWith("inf") ? Double.POSITIVE_INFINITY : t.startsWith("nan") ? Double.NaN
        : Double.parseDouble(t.startsWith("0x") && !t.contains("p") ? t + "p0" : t);
    return negative ? -value : value;
  }

  static int scan(ArmMemory mem, Input in, long format, ArmArgs args) {
    int assigned = 0, consumed = 0;
    for (long p = format; ; ) {
      int c = (int) mem.read(p++, 1);
      if (c == 0) return assigned;
      if (space(c)) { while (space(in.peek())) { in.advance(); consumed++; } continue; }
      if (c != '%') {
        if (in.peek() != c) return in.peek() < 0 && assigned == 0 ? -1 : assigned;
        in.advance();
        consumed++;
        continue;
      }
      c = (int) mem.read(p++, 1);
      boolean skip = c == '*';
      if (skip) c = (int) mem.read(p++, 1);
      int width = 0, size = 4;
      for (; digit(c); c = (int) mem.read(p++, 1)) width = Math.min(1 << 24, width * 10 + c - '0');
      if (width == 0) width = c == 'c' ? 1 : Integer.MAX_VALUE;
      for (;; c = (int) mem.read(p++, 1)) {
        if (c == 'l' || c == 'j' || c == 'z' || c == 't' || c == 'q') size = 8;
        else if (c == 'L') size = 16;
        else if (c == 'h') size = size == 2 ? 1 : 2;
        else break;
      }
      if (c == 'c' && width == Integer.MAX_VALUE) width = 1;
      if (c == 'n') { if (!skip) mem.write(args.next(), Math.min(8, size), consumed); continue; }
      if (c != 'c' && c != '[') while (space(in.peek())) { in.advance(); consumed++; }
      if (in.peek() < 0) return assigned == 0 ? -1 : assigned;
      if (c == '%') {
        if (in.peek() != '%') return assigned;
        in.advance();
        consumed++;
        continue;
      }
      boolean[] set = null;
      if (c == '[') {
        c = (int) mem.read(p++, 1);
        boolean negate = c == '^';
        if (negate) c = (int) mem.read(p++, 1);
        set = new boolean[256];
        for (boolean first = true; first || c != ']'; first = false) {
          int next = (int) mem.read(p++, 1);
          if (next == '-' && mem.read(p, 1) != ']') {
            int high = (int) mem.read(p++, 1);
            for (int k = c; k <= high; k++) set[k] = true;
            next = (int) mem.read(p++, 1);
          } else set[c] = true;
          c = next;
        }
        if (negate) for (int k = 0; k < 256; k++) set[k] = !set[k];
        c = '[';
      }
      if (c == 's' || c == 'c' || c == '[') {
        long to = skip ? 0 : args.next();
        int n = 0;
        for (int k; n < width && (k = in.peek()) >= 0 && (c == 'c' || (c == 's' ? !space(k) : set[k])); n++) {
          if (!skip) mem.write(to + n, 1, k);
          in.advance();
        }
        if (n == 0 || c == 'c' && n < width) return assigned;
        if (!skip && c != 'c') mem.write(to + n, 1, 0);
        consumed += n;
      } else if ("diuxXop".indexOf(c) >= 0) {
        int base = c == 'i' ? 0 : c == 'x' || c == 'X' || c == 'p' ? 16 : c == 'o' ? 8 : 10, digits = 0, n = 0;
        boolean negative = in.peek() == '-';
        if (negative || in.peek() == '+') { in.advance(); n++; }
        long value = 0;
        if (in.peek() == '0' && n < width) {
          in.advance(); n++; digits++;
          if ((base == 0 || base == 16) && (in.peek() | 32) == 'x' && n < width) { in.advance(); n++; base = 16; digits = 0; }
          else if (base == 0) base = 8;
        } else if (base == 0) base = 10;
        for (int d; n < width && in.peek() >= 0 && (d = Character.digit(in.peek(), base)) >= 0; n++, digits++) {
          value = value * base + d;
          in.advance();
        }
        consumed += n;
        if (digits == 0) return assigned;
        if (!skip) mem.write(args.next(), c == 'p' ? 8 : Math.min(8, size), negative ? -value : value);
      } else if ("aAeEfFgG".indexOf(c) >= 0) {
        StringBuilder text = new StringBuilder();
        while (text.length() < width && in.peek() >= 0) { // the longest prefix of a number
          int k = in.peek();
          if (!(Character.isLetterOrDigit(k) || k == '.' || k == '+' || k == '-')) break;
          if ((k == '+' || k == '-') && text.length() > 0 && "eEpP".indexOf(text.charAt(text.length() - 1)) < 0) break;
          if (k == '.' && text.indexOf(".") >= 0) break;
          text.append((char) k);
          if (realLength(text.toString()) < text.length() && realLength(text + "0") < text.length() + 1
              && !"infinity".startsWith(text.toString().toLowerCase(java.util.Locale.ROOT).replaceFirst("^[+-]", ""))
              && !"nan".startsWith(text.toString().toLowerCase(java.util.Locale.ROOT).replaceFirst("^[+-]", ""))
              && !text.toString().matches("[+-]?0[xX]")) {
            text.setLength(text.length() - 1);
            break;
          }
          in.advance();
        }
        consumed += text.length();
        int n = realLength(text.toString());
        if (n == 0) return assigned;
        double value = parse(text.substring(0, n));
        if (!skip) {
          long to = args.next();
          if (size == 4) mem.write(to, 4, Float.floatToRawIntBits((float) value));
          else if (size == 8) mem.write(to, 8, Double.doubleToRawLongBits(value));
          else { mem.write(to, 8, ArmArgs.toQuadLow(value)); mem.write(to + 8, 8, ArmArgs.toQuadHigh(value)); }
        }
      } else throw new UnsupportedOperationException("ARM64 scanf %" + (char) c);
      if (!skip) assigned++;
    }
  }
}
