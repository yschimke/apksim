package dev.apksim.art;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The complete GLSL ES 1.00 subset the software renderer executes. Parse the entire source:
 * another statement, operation or declaration must fail compilation, not silently disappear. */
final class SimpleShader {
  record Position(String attribute, int components, float z, float w) {}
  record Color(String uniform, int argb) {}

  private static final Pattern TOKEN = Pattern.compile(
      "\\s+|//[^\\r\\n]*|/\\*(?s:.*?)\\*/|[A-Za-z_][A-Za-z_0-9]*|(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?|.");
  private final Matcher lexer;
  private String token;
  private int offset;

  SimpleShader(String source) {
    lexer = TOKEN.matcher(source);
    next();
  }

  private void next() {
    while (lexer.find()) {
      token = lexer.group();
      offset = lexer.start();
      if (!token.isBlank() && !token.startsWith("//") && !token.startsWith("/*")) return;
    }
    token = "";
  }

  private IllegalArgumentException expected(String syntax) {
    return new IllegalArgumentException("Software GLSL at " + offset + " expected " + syntax +
        ", got " + (token.isEmpty() ? "end of shader" : token));
  }

  private boolean take(String text) {
    if (!text.equals(token)) return false;
    next();
    return true;
  }

  private void require(String text) { if (!take(text)) throw expected(text); }

  private String identifier() {
    String name = token;
    if (!name.matches("[A-Za-z_][A-Za-z_0-9]*") || name.startsWith("gl_") || name.contains("__") ||
        switch (name) {
          case "int", "float", "void", "uniform", "attribute", "varying", "const", "main", "vec2", "vec3",
               "vec4", "bool", "if", "else", "return", "precision", "lowp", "mediump", "highp" -> true;
          default -> false;
        }) throw expected("an identifier");
    next();
    return name;
  }

  private boolean qualifier() { return take("lowp") || take("mediump") || take("highp"); }

  private boolean header() {
    if (take("#")) { require("version"); require("100"); }
    if (!take("precision")) return false;
    if (!qualifier()) throw expected("a precision qualifier");
    require("float"); require(";");
    return true;
  }

  private void main(String output) {
    require("void"); require("main"); require("("); take("void"); require(")"); require("{");
    require(output); require("=");
  }

  private void end() {
    require(";"); require("}");
    if (!token.isEmpty()) throw expected("end of shader");
  }

  private float number() {
    boolean minus = take("-");
    if (!minus) take("+");
    if (token.isEmpty() || (!token.contains(".") && !token.contains("e") && !token.contains("E")))
      throw expected("a floating point literal");
    float f;
    try { f = Float.parseFloat(token); }
    catch (NumberFormatException e) { throw expected("a floating point literal"); }
    if (!Float.isFinite(f)) throw expected("a finite number");
    next();
    return minus ? -f : f;
  }

  Position vertex() {
    header();
    require("attribute");
    qualifier();
    int components = take("vec2") ? 2 : take("vec3") ? 3 : take("vec4") ? 4 : 0;
    if (components == 0) throw expected("a position vector");
    String attribute = identifier();
    require(";");
    main("gl_Position");
    float z = 0, w = 1;
    if (components == 4 && take(attribute)) {
      end();
      return new Position(attribute, components, z, w);
    }
    require("vec4"); require("("); require(attribute);
    if (components == 2) { require(","); z = number(); }
    if (components < 4) { require(","); w = number(); }
    require(")");
    end();
    return new Position(attribute, components, z, w);
  }

  Color fragment() {
    boolean precision = header();
    String uniform = null;
    if (take("uniform")) {
      if (!qualifier() && !precision) throw expected("float precision");
      require("vec4");
      uniform = identifier();
      require(";");
    } else if (!precision) throw expected("float precision");
    main("gl_FragColor");
    int value = 0;
    if (uniform != null) require(uniform);
    else {
      require("vec4"); require("(");
      float r = number(), g = r, b = r, a = r;
      if (take(",")) { g = number(); require(","); b = number(); require(","); a = number(); }
      require(")");
      value = color(r, g, b, a);
    }
    end();
    return new Color(uniform, value);
  }

  static int color(float r, float g, float b, float a) {
    return channel(a) << 24 | channel(r) << 16 | channel(g) << 8 | channel(b);
  }

  private static int channel(float f) { return Math.round(255 * Math.max(0, Math.min(1, f))); }
}
