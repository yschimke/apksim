package dev.apksim.art;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Map;

/** ES 2 client arrays, one position attribute and a constant or uniform fragment color.
 * Contexts in an EGL share group share programs, but keep bindings and vertex arrays private. */
final class SoftwareTriangles {
  private static final int INVALID_ENUM = 0x500, INVALID_VALUE = 0x501, INVALID_OPERATION = 0x502;
  private static final int VERTEX = 0x8b31, FRAGMENT = 0x8b30, ATTRIBUTES = 8;
  private static final class Shader {
    final int id, type;
    String source = "", log = "";
    SimpleShader.Position position;
    SimpleShader.Color color;
    int references;
    boolean deleted;
    Shader(int id, int type) { this.id = id; this.type = type; }
    boolean compiled() { return position != null || color != null; }
    void compile() {
      position = null;
      color = null;
      log = "";
      try {
        SimpleShader shader = new SimpleShader(source);
        if (type == VERTEX) position = shader.vertex();
        else color = shader.fragment();
      } catch (IllegalArgumentException e) { log = e.getMessage(); }
    }
  }

  private static final class Executable {
    final SimpleShader.Position position;
    final SimpleShader.Color color;
    final int location;
    int argb;
    Executable(SimpleShader.Position position, SimpleShader.Color color, int location) {
      this.position = position;
      this.color = color;
      this.location = location;
      argb = color.argb();
    }
  }

  private static final class Program {
    final int id;
    Shader vertex, fragment;
    final Map<String, Integer> bindings = new HashMap<>();
    Executable linked;
    String log = "";
    boolean deleted;
    int users;
    Program(int id) { this.id = id; }
    void link() {
      if (vertex == null || fragment == null || !vertex.compiled() || !fragment.compiled()) {
        log = "A compiled vertex shader and fragment shader are required";
        linked = null;
      } else {
        log = "";
        linked = new Executable(vertex.position, fragment.color, bindings.getOrDefault(vertex.position.attribute(), 0));
      }
    }
  }

  private static final class Objects {
    int serial;
    final Map<Integer, Shader> shaders = new HashMap<>();
    final Map<Integer, Program> programs = new HashMap<>();

    void release(Shader s) {
      if (s != null && --s.references == 0 && s.deleted) shaders.remove(s.id);
    }

    void collect(Program p) {
      if (p.deleted && p.users == 0) {
        programs.remove(p.id);
        release(p.vertex);
        release(p.fragment);
      }
    }
  }

  private record Array(FloatBuffer values, int size, int stride) {
    boolean covers(long index) { return index * stride + size <= values.remaining(); }
    double value(int index, int component) {
      if (component >= size) return component == 3 ? 1 : 0;
      return values.get(values.position() + index * stride + component);
    }
  }

  private final Objects objects;
  private final Array[] arrays = new Array[ATTRIBUTES];
  private final boolean[] enabled = new boolean[ATTRIBUTES];
  private Program program;
  private Executable executable;

  SoftwareTriangles(SoftwareTriangles other) { objects = other == null ? new Objects() : other.objects; }
  int current() { return program == null ? 0 : program.id; }

  private void use(Program next) {
    if (program != next) {
      if (program != null) { program.users--; objects.collect(program); }
      if (next != null) next.users++;
      program = next;
    }
    executable = next == null ? null : next.linked;
  }

  private static void status(Object[] a, int value) {
    if (a[2] instanceof IntBuffer buffer && buffer.hasRemaining()) buffer.put(buffer.position(), value);
    else if (a[2] instanceof int[] out && (int) a[3] >= 0 && (int) a[3] < out.length) out[(int) a[3]] = value;
    else throw new Vm.Thrown(new IllegalArgumentException("short GL status buffer"));
  }

  private static int length(String text) { return text.isEmpty() ? 0 : text.length() + 1; }

  private static Object error(SoftwareEgl.Context c, int code) { c.error(code); return null; }

  Object gl(SoftwareEgl.Context c, SoftwareEgl.Surface surface, String name, Object[] a) {
    synchronized (objects) {
      switch (name) {
        case "glCreateShader" -> {
          int type = (int) a[0];
          if (type != VERTEX && type != FRAGMENT) { c.error(INVALID_ENUM); return 0; }
          int id = ++objects.serial;
          objects.shaders.put(id, new Shader(id, type));
          return id;
        }
        case "glCreateProgram" -> {
          int id = ++objects.serial;
          objects.programs.put(id, new Program(id));
          return id;
        }
        case "glIsShader" -> { return objects.shaders.containsKey((int) a[0]) ? 1 : 0; }
        case "glIsProgram" -> { return objects.programs.containsKey((int) a[0]) ? 1 : 0; }
        case "glShaderSource", "glCompileShader", "glGetShaderInfoLog", "glGetShaderiv", "glDeleteShader" -> {
          int id = (int) a[0];
          if (id == 0 && name.equals("glDeleteShader")) return null;
          Shader s = objects.shaders.get(id);
          if (s == null) return error(c, objects.programs.containsKey(id) ? INVALID_OPERATION : INVALID_VALUE);
          switch (name) {
            case "glShaderSource" -> s.source = (String) java.util.Objects.requireNonNull(a[1]);
            case "glCompileShader" -> s.compile();
            case "glGetShaderInfoLog" -> { return s.log; }
            case "glGetShaderiv" -> {
              int value = switch ((int) a[1]) {
                case 0x8b4f -> s.type;
                case 0x8b80 -> s.deleted ? 1 : 0;
                case 0x8b81 -> s.compiled() ? 1 : 0;
                case 0x8b84 -> length(s.log);
                case 0x8b88 -> length(s.source);
                default -> -1;
              };
              if (value < 0) c.error(INVALID_ENUM); else status(a, value);
            }
            case "glDeleteShader" -> {
              s.deleted = true;
              if (s.references == 0) objects.shaders.remove(id);
            }
          }
        }
        case "glAttachShader", "glDetachShader", "glLinkProgram", "glUseProgram", "glDeleteProgram", "glBindAttribLocation",
            "glGetProgramiv", "glGetProgramInfoLog", "glGetAttribLocation", "glGetUniformLocation" -> {
          int id = (int) a[0];
          if (id == 0 && name.equals("glUseProgram")) { use(null); return null; }
          if (id == 0 && name.equals("glDeleteProgram")) return null;
          Program p = objects.programs.get(id);
          if (p == null) {
            c.error(objects.shaders.containsKey(id) ? INVALID_OPERATION : INVALID_VALUE);
            return name.endsWith("Location") && !name.startsWith("glBind") ? -1 : null;
          }
          switch (name) {
            case "glAttachShader", "glDetachShader" -> {
              Shader s = objects.shaders.get((int) a[1]);
              if (s == null) return error(c, INVALID_VALUE);
              Shader old = s.type == VERTEX ? p.vertex : p.fragment;
              boolean attach = name.equals("glAttachShader");
              if (attach ? old != null : old != s) return error(c, INVALID_OPERATION);
              if (attach) s.references++; else objects.release(s);
              if (s.type == VERTEX) p.vertex = attach ? s : null;
              else p.fragment = attach ? s : null;
            }
            case "glBindAttribLocation" -> {
              int index = (int) a[1];
              String attribute = (String) a[2];
              if (index < 0 || index >= ATTRIBUTES) c.error(INVALID_VALUE);
              else if (attribute.startsWith("gl_")) c.error(INVALID_OPERATION);
              else p.bindings.put(attribute, index);
            }
            case "glLinkProgram" -> {
              p.link();
              if (program == p && p.linked != null) executable = p.linked;
            }
            case "glGetProgramInfoLog" -> { return p.log; }
            case "glGetProgramiv" -> {
              int value = switch ((int) a[1]) {
                case 0x8b80 -> p.deleted ? 1 : 0;
                case 0x8b82, 0x8b89 -> p.linked != null ? 1 : 0;
                case 0x8b84 -> length(p.log);
                case 0x8b85 -> (p.vertex != null ? 1 : 0) + (p.fragment != null ? 1 : 0);
                case 0x8b86 -> p.linked != null && p.linked.color.uniform() != null ? 1 : 0;
                default -> -1;
              };
              if (value < 0) c.error(INVALID_ENUM); else status(a, value);
            }
            case "glGetAttribLocation", "glGetUniformLocation" -> {
              if (p.linked == null) { c.error(INVALID_OPERATION); return -1; }
              if (name.equals("glGetAttribLocation")) return p.linked.position.attribute().equals(a[1]) ? p.linked.location : -1;
              return a[1] != null && a[1].equals(p.linked.color.uniform()) ? 0 : -1;
            }
            case "glUseProgram" -> {
              if (p.linked == null) return error(c, INVALID_OPERATION);
              use(p);
            }
            case "glDeleteProgram" -> { p.deleted = true; objects.collect(p); }
          }
        }
        case "glUniform4f", "glUniform4fv" -> {
          int location = (int) a[0];
          if (executable == null) return error(c, INVALID_OPERATION);
          if (location == -1) return null;
          if (location != 0 || executable.color.uniform() == null) return error(c, INVALID_OPERATION);
          if (name.equals("glUniform4f"))
            executable.argb = SimpleShader.color(Gfx.f(a[1]), Gfx.f(a[2]), Gfx.f(a[3]), Gfx.f(a[4]));
          else {
            int count = (int) a[1];
            if (count == 0) return null;
            if (count != 1) return error(c, count < 0 ? INVALID_VALUE : INVALID_OPERATION);
            FloatBuffer values = a[2] instanceof FloatBuffer f ? f.duplicate() : FloatBuffer.wrap((float[]) a[2]).position((int) a[3]);
            if (values.remaining() < 4) throw new Vm.Thrown(new IllegalArgumentException("short color buffer"));
            executable.argb = SimpleShader.color(values.get(), values.get(), values.get(), values.get());
          }
        }
        case "glEnableVertexAttribArray", "glDisableVertexAttribArray", "glVertexAttribPointer" -> {
          int index = (int) a[0];
          if (index < 0 || index >= ATTRIBUTES) return error(c, INVALID_VALUE);
          if (!name.equals("glVertexAttribPointer")) { enabled[index] = name.startsWith("glEnable"); return null; }
          int size = (int) a[1], stride = (int) a[4];
          if (size < 1 || size > 4 || stride < 0) return error(c, INVALID_VALUE);
          if ((int) a[2] != 0x1406 || stride % 4 != 0) return Platform.MISSING;
          FloatBuffer values;
          if (a[5] instanceof FloatBuffer f) values = f.duplicate();
          else if (a[5] instanceof ByteBuffer b) values = b.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer();
          else return Platform.MISSING; // No buffer object binding or client offset overload.
          arrays[index] = new Array(values, size, stride == 0 ? size : stride / 4);
        }
        case "glDrawArrays" -> {
          int mode = (int) a[0], first = (int) a[1], count = (int) a[2];
          if (first < 0 || count < 0) return error(c, INVALID_VALUE);
          if (mode != 4 && mode != 5 && mode != 6) return Platform.MISSING;
          // Never draw a plausible image while ignoring enabled tests or blending.
          for (int flag : c.enabled) if (flag != 0xbd0 && flag != 0xc11) return Platform.MISSING;
          if (executable == null) return error(c, INVALID_OPERATION);
          if (count < 3) return null;
          Array source = arrays[executable.location];
          if (!enabled[executable.location] || source == null) return Platform.MISSING;
          if (!source.covers((long) first + count - 1)) return error(c, INVALID_OPERATION);
          draw(c, surface, source, mode, first, count);
        }
        default -> { return Platform.MISSING; }
      }
      return null;
    }
  }

  private record Vertex(double x, double y, double z, double w) {
    double distance(int plane) {
      return switch (plane) {
        case 0 -> w + x;
        case 1 -> w - x;
        case 2 -> w + y;
        case 3 -> w - y;
        case 4 -> w + z;
        default -> w - z;
      };
    }
    Vertex interpolate(Vertex v, double t) {
      return new Vertex(x + (v.x - x) * t, y + (v.y - y) * t, z + (v.z - z) * t, w + (v.w - w) * t);
    }
    Point project(int[] viewport) {
      return new Point(viewport[0] + (x / w + 1) * viewport[2] * .5, viewport[1] + (y / w + 1) * viewport[3] * .5);
    }
  }

  private Vertex vertex(Array source, int i) {
    SimpleShader.Position pos = executable.position;
    return new Vertex(source.value(i, 0), source.value(i, 1), pos.components() > 2 ? source.value(i, 2) : pos.z(),
        pos.components() == 4 ? source.value(i, 3) : pos.w());
  }

  private void draw(SoftwareEgl.Context c, SoftwareEgl.Surface s, Array source, int mode, int first, int count) {
    // Clipping a convex triangle by six planes adds at most six vertices.
    Vertex[] polygon = new Vertex[10], scratch = new Vertex[10];
    for (int i = 0; i <= count - 3; i += mode == 4 ? 3 : 1) {
      polygon[0] = vertex(source, mode == 6 ? first : first + i);
      polygon[1] = vertex(source, first + i + 1);
      polygon[2] = vertex(source, first + i + 2);
      int n = 3;
      for (int plane = 0; plane < 6 && n >= 3; plane++) {
        Vertex previous = polygon[n - 1];
        double before = previous.distance(plane);
        int size = 0;
        for (int j = 0; j < n; j++) {
          Vertex current = polygon[j];
          double after = current.distance(plane);
          if (before < 0 && after > 0 || before > 0 && after < 0)
            scratch[size++] = previous.interpolate(current, before / (before - after));
          if (after >= 0) scratch[size++] = current;
          previous = current;
          before = after;
        }
        Vertex[] swap = polygon;
        polygon = scratch;
        scratch = swap;
        n = size;
      }
      if (n < 3) continue;
      Point a = polygon[0].project(c.viewport);
      for (int j = 2; j < n; j++) raster(c, s, a, polygon[j - 1].project(c.viewport), polygon[j].project(c.viewport));
    }
  }

  private record Point(double x, double y) {}
  private record Edge(double dx, double dy, double x, double y) {
    Edge(Point a, Point b) { this(b.x - a.x, b.y - a.y, a.x, a.y); }
    double side(double px, double py) { return dx * (py - y) - dy * (px - x); }
    boolean inside(double px, double py) {
      double d = side(px, py);
      // Half-open edges give adjacent triangles exactly one owner for a shared pixel center.
      return d > 0 || d == 0 && (dy < 0 || dy == 0 && dx < 0);
    }
  }

  private void raster(SoftwareEgl.Context c, SoftwareEgl.Surface s, Point a, Point b, Point d) {
    double area = new Edge(a, b).side(d.x, d.y);
    if (!Double.isFinite(area) || area == 0) return;
    if (area < 0) { Point swap = b; b = d; d = swap; }
    int left = Math.max(0, (int) Math.floor(Math.min(a.x, Math.min(b.x, d.x))));
    int right = Math.min(s.width, (int) Math.ceil(Math.max(a.x, Math.max(b.x, d.x))));
    int bottom = Math.max(0, (int) Math.floor(Math.min(a.y, Math.min(b.y, d.y))));
    int top = Math.min(s.height, (int) Math.ceil(Math.max(a.y, Math.max(b.y, d.y))));
    if (c.scissor) {
      left = Math.max(left, c.x);
      bottom = Math.max(bottom, c.y);
      right = (int) Math.min(right, (long) c.x + c.w);
      top = (int) Math.min(top, (long) c.y + c.h);
    }
    Edge ab = new Edge(a, b), bd = new Edge(b, d), da = new Edge(d, a);
    int argb = executable.argb & c.mask;
    for (int y = bottom; y < top; y++) {
      int row = (s.height - 1 - y) * s.width;
      for (int x = left; x < right; x++) {
        if (ab.inside(x + .5, y + .5) && bd.inside(x + .5, y + .5) && da.inside(x + .5, y + .5))
          s.pixels[row + x] = (s.pixels[row + x] & ~c.mask) | argb;
      }
    }
  }
}
