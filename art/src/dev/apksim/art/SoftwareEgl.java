package dev.apksim.art;

import static dev.apksim.art.ArmGl.*;
import dev.apksim.art.Vm.Obj;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.WeakHashMap;

/** Software display for the two Java EGL bindings. Buffers use the same top-down ARGB rows as GuestSurface.
 * ES 2 supports color operations and a small shader subset. A draw with unsupported state is refused by name. */
final class SoftwareEgl {
  private static final int BAD_ACCESS = 0x3002, BAD_ALLOC = 0x3003, BAD_ATTRIBUTE = 0x3004,
      BAD_CONFIG = 0x3005, BAD_MATCH = 0x3009, BAD_NATIVE_WINDOW = 0x300b, BAD_SURFACE = 0x300d;
  private static final int NONE = 0x3038, WIDTH = 0x3057, HEIGHT = 0x3056, VERSION = 0x3098;
  static final int ES_MAJOR = 2;
  private static final int MAX_SIDE = 4096;
  private final String displayType, contextType, surfaceType, configType;
  SoftwareEgl(String prefix) {
    displayType = prefix + "EGLDisplay;";
    contextType = prefix + "EGLContext;";
    surfaceType = prefix + "EGLSurface;";
    configType = prefix + "EGLConfig;";
  }
  private final ThreadLocal<int[]> errors = ThreadLocal.withInitial(() -> new int[]{SUCCESS});
  private final WeakHashMap<Thread, Binding> bindings = new WeakHashMap<>();
  // A standalone SurfaceTexture owns its producers. Keep only weak references here so that an
  // app can release both after eglDestroySurface, and reuse the producer across repeated binds.
  private final WeakHashMap<Obj, java.lang.ref.WeakReference<GuestSurface>> textures = new WeakHashMap<>();

  private GuestSurface window(Vm vm, Obj target) {
    if (target.data instanceof Surfaces.Texture view) return view.eglWindow(target);
    if (target.data instanceof GuestSurface surface) return surface;
    if (!target.type.equals(Textures.TYPE) || target.data == null) return null;
    var saved = textures.get(target);
    GuestSurface surface = saved == null ? null : saved.get();
    if (surface == null) {
      surface = (GuestSurface) vm.construct(GuestSurface.SURFACE, "(" + Textures.TYPE + ")V", target).data;
      textures.put(target, new java.lang.ref.WeakReference<>(surface));
    }
    return surface;
  }

  private Obj display, config;
  private int serial, generation, users;

  static class Handle {
    int id, generation;
  }
  static final class Context extends Handle {
    final SoftwareTriangles triangles;
    Context(Context share) { triangles = new SoftwareTriangles(share == null ? null : share.triangles); }
    int color, error;
    boolean scissor, first = true;
    int x, y, w, h, mask = -1; // the channels that a clear writes, as ARGB
    final java.util.Set<Integer> enabled = new java.util.HashSet<>(java.util.Set.of(0xbd0)); // dithering
    final int[] viewport = new int[4];
    void error(int code) { if (error == 0) error = code; }
  }
  static final class Surface extends Handle {
    GuestSurface window;
    int width, height, swap = 0x3095; // EGL_BUFFER_DESTROYED
    int[] pixels;
    int interval = 1;
    long shown;
    boolean resize(int w, int h) {
      if (w < 0 || h < 0 || w > MAX_SIDE || h > MAX_SIDE) return false;
      if (w != width || h != height || pixels == null) pixels = new int[w * h];
      width = w;
      height = h;
      return true;
    }
  }
  private record Binding(Obj context, Obj draw, Obj read) {}

  private Obj make(Vm vm, String type, Handle data) {
    Obj obj = vm.allocate(type);
    data.id = ++serial;
    data.generation = generation;
    obj.data = data;
    return obj;
  }

  private boolean live(Object value, Class<?> kind) {
    return value instanceof Obj o && o.data instanceof Handle h && kind.isInstance(h) && h.generation == generation;
  }

  private static int attr(Object[] a, int index, int key, int fallback) {
    int[] list = (int[]) a[index];
    if (list != null) for (int i = (int) a[index + 1]; i < list.length && list[i] != NONE; i += 2)
      if (list[i] == key) return list[i + 1];
    return fallback;
  }

  private static int configValue(int key) {
    return switch (key) {
      case 0x3020 -> 32; // buffer size
      case 0x3021, 0x3022, 0x3023, 0x3024 -> 8; // RGBA
      case 0x3025 -> 24; // depth
      case 0x3026 -> 8; // stencil
      case 0x3031, 0x3032, 0x303d -> 0; // samples, luminance
      case 0x3028 -> 1; // ID
      case 0x302a, 0x302c -> MAX_SIDE;
      case 0x302b -> MAX_SIDE * MAX_SIDE;
      case 0x3033 -> 1 | 4 | 0x400; // pbuffer, window, preserved swap
      case 0x3040 -> 4; // ES 2
      case 0x3042 -> 0; // no conformant renderer
      case 0x3027, 0x3034 -> NONE;
      case 0x3039, 0x303a, 0x3142 -> 0;
      default -> -1;
    };
  }

  private static boolean accepts(Object[] a) {
    int[] attrs = (int[]) a[1];
    if (attrs == null) return true;
    for (int i = (int) a[2]; i < attrs.length && attrs[i] != NONE; i += 2) {
      int key = attrs[i], want = attrs[i + 1], have = configValue(key);
      if (want == -1) continue;
      if (have < 0) throw new IllegalArgumentException();
      if (key == 0x3033 || key == 0x3040 || key == 0x3042) {
        if ((have & want) != want) return false;
      } else if (key >= 0x3020 && key <= 0x3026 || key == 0x3031 || key == 0x3032) {
        if (have < want) return false;
      } else if (have != want) return false;
    }
    return true;
  }

  private static void put(Object[] a, int index, int value) {
    if (a[index] != null) ((int[]) a[index])[(int) a[index + 1]] = value;
  }

  private Object fail(Vm vm, String type, int error) {
    errors.get()[0] = error;
    return type.equals("Ljava/lang/String;") ? null : type.startsWith("L") ? vm.framework.context.instance(type) : 0;
  }

  private synchronized Binding binding() { return bindings.get(Thread.currentThread()); }
  boolean current() { return binding() != null; }

  Object call(Vm vm, String name, String type, Object[] a) {
    Object out = locked(vm, name, type, a);
    if (name.equals("eglSwapBuffers") && out.equals(1)) pace((Surface) ((Obj) a[1]).data);
    return out;
  }

  /** A swap returns when the display has taken the frame, 60 times a second, if anybody sees the window. No lock is held meanwhile. */
  private static void pace(Surface s) {
    long now = System.nanoTime(), due = s.shown + s.interval * 1_000_000_000L / 60;
    if (s.window == null || !s.window.watched || s.interval == 0 || s.shown == 0 || due <= now) { s.shown = now; return; }
    s.shown = due;
    for (; now < due && !Thread.currentThread().isInterrupted(); now = System.nanoTime()) java.util.concurrent.locks.LockSupport.parkNanos(due - now);
  }

  private synchronized Object locked(Vm vm, String name, String type, Object[] a) {
    Binding active = binding();
    Thread me = Thread.currentThread();
    try {
      switch (name) {
        case "eglGetError" -> { int was = errors.get()[0]; errors.get()[0] = SUCCESS; return was; }
        case "eglGetDisplay" -> {
          if ((int) a[0] != 0) return fail(vm, type, BAD_PARAMETER);
          if (display == null) display = make(vm, displayType, new Handle());
          return display;
        }
        case "eglGetCurrentDisplay" -> { return active == null ? vm.framework.context.instance(displayType) : display; }
        case "eglGetCurrentContext" -> { return active == null ? vm.framework.context.instance(contextType) : active.context; }
        case "eglGetCurrentSurface" -> {
          int which = (int) a[0];
          if (which != 0x3059 && which != 0x305a) return fail(vm, type, BAD_PARAMETER);
          return active == null ? vm.framework.context.instance(surfaceType) : which == 0x3059 ? active.draw : active.read;
        }
        case "eglReleaseThread" -> { bindings.remove(me); errors.remove(); return 1; }
        case "eglWaitGL", "eglWaitNative", "eglWaitClient" -> { return 1; } // all colour operations are synchronous
        case "eglBindAPI" -> { return (int) a[0] == 0x30a0 ? 1 : fail(vm, type, BAD_PARAMETER); }
        case "eglQueryAPI" -> { return 0x30a0; }
      }
      if (a.length == 0 || display == null || a[0] != display) return fail(vm, type, BAD_DISPLAY);
      if (name.equals("eglInitialize")) {
        users++; // the display stays until the last of them has terminated it
        if (config == null) { generation++; config = make(vm, configType, new Handle()); }
        put(a, 1, 1);
        put(a, 3, 4);
        return 1;
      }
      if (name.equals("eglTerminate")) { if (users > 0 && --users == 0) config = null; return 1; }
      if (config == null) return fail(vm, type, NOT_INITIALIZED);
      switch (name) {
        case "eglQueryString" -> {
          return switch ((int) a[1]) {
            case 0x3053 -> "apksim";
            case 0x3054 -> "1.4";
            case 0x3055 -> "";
            case 0x308d -> "OpenGL_ES";
            default -> fail(vm, type, BAD_PARAMETER);
          };
        }
        case "eglChooseConfig", "eglGetConfigs" -> {
          int n = name.equals("eglChooseConfig") ? 3 : 1;
          Object[] dest = (Object[]) a[n];
          int count = n == 1 || accepts(a) ? 1 : 0;
          if (dest != null && (int) a[n + 2] == 0) count = 0;
          if (dest != null && count > 0) dest[(int) a[n + 1]] = config;
          put(a, n + 3, count);
          return 1;
        }
        case "eglGetConfigAttrib" -> {
          if (a[1] != config) return fail(vm, type, BAD_CONFIG);
          int value = configValue((int) a[2]);
          if (value < 0) return fail(vm, type, BAD_ATTRIBUTE);
          put(a, 3, value);
          return 1;
        }
        case "eglCreateContext" -> {
          if (a[1] != config) return fail(vm, type, BAD_CONFIG);
          if (a[2] != vm.framework.context.instance(contextType) && !live(a[2], Context.class)) return fail(vm, type, BAD_CONTEXT);
          if (attr(a, 3, VERSION, 1) != ES_MAJOR) return fail(vm, type, BAD_MATCH);
          return make(vm, contextType, new Context((Context) ((Obj) a[2]).data));
        }
        case "eglCreatePbufferSurface", "eglCreateWindowSurface" -> {
          if (a[1] != config) return fail(vm, type, BAD_CONFIG);
          Surface s = new Surface();
          if (name.equals("eglCreatePbufferSurface")) {
            if (!s.resize(attr(a, 2, WIDTH, 0), attr(a, 2, HEIGHT, 0))) return fail(vm, type, BAD_ALLOC);
          } else {
            if (!(a[2] instanceof Obj target)) return fail(vm, type, BAD_NATIVE_WINDOW);
            GuestSurface window = window(vm, target);
            if (window == null || !window.valid()) return fail(vm, type, BAD_NATIVE_WINDOW);
            s.window = window;
            if (!s.resize(window.width(), window.height())) return fail(vm, type, BAD_ALLOC);
          }
          return make(vm, surfaceType, s);
        }
        case "eglDestroyContext", "eglDestroySurface" -> {
          boolean context = name.equals("eglDestroyContext");
          if (!live(a[1], context ? Context.class : Surface.class)) return fail(vm, type, context ? BAD_CONTEXT : BAD_SURFACE);
          ((Handle) ((Obj) a[1]).data).generation = -1; // a current binding keeps its storage until unbound
          return 1;
        }
        case "eglMakeCurrent" -> {
          Obj draw = (Obj) a[1], read = (Obj) a[2], ctx = (Obj) a[3];
          if (ctx == vm.framework.context.instance(contextType)) {
            if (draw != vm.framework.context.instance(surfaceType) || read != draw) return fail(vm, type, BAD_MATCH);
            bindings.remove(me);
            return 1;
          }
          if (!live(ctx, Context.class)) return fail(vm, type, BAD_CONTEXT);
          if (!live(draw, Surface.class) || !live(read, Surface.class)) return fail(vm, type, BAD_SURFACE);
          for (Binding b : bindings.values()) if (b != active && (b.context == ctx || b.draw == draw || b.read == draw
              || b.draw == read || b.read == read)) return fail(vm, type, BAD_ACCESS);
          Context c = (Context) ctx.data;
          if (c.first) {
            c.first = false;
            c.viewport[2] = c.w = ((Surface) draw.data).width;
            c.viewport[3] = c.h = ((Surface) draw.data).height;
          }
          bindings.put(me, new Binding(ctx, draw, read));
          return 1;
        }
        case "eglQueryContext" -> {
          if (!live(a[1], Context.class)) return fail(vm, type, BAD_CONTEXT);
          if ((int) a[2] != VERSION) return fail(vm, type, BAD_ATTRIBUTE);
          put(a, 3, ES_MAJOR);
          return 1;
        }
        case "eglSurfaceAttrib" -> {
          if (!live(a[1], Surface.class)) return fail(vm, type, BAD_SURFACE);
          int value = (int) a[3];
          if ((int) a[2] != 0x3093 || (value != 0x3094 && value != 0x3095)) return fail(vm, type, BAD_ATTRIBUTE);
          ((Surface) ((Obj) a[1]).data).swap = value;
          return 1;
        }
        case "eglSwapInterval" -> {
          if (active == null) return fail(vm, type, BAD_CONTEXT);
          ((Surface) active.draw.data).interval = Math.max(0, Math.min(1, (int) a[1])); // clamped to what the configuration has
          return 1;
        }
        case "eglQuerySurface", "eglSwapBuffers" -> {
          if (!live(a[1], Surface.class)) return fail(vm, type, BAD_SURFACE);
          Surface s = (Surface) ((Obj) a[1]).data;
          if (name.equals("eglQuerySurface")) {
            int key = (int) a[2];
            if (key != WIDTH && key != HEIGHT && key != 0x3093) return fail(vm, type, BAD_ATTRIBUTE);
            put(a, 3, key == WIDTH ? s.width : key == HEIGHT ? s.height : s.swap);
          } else if (s.window != null) {
            if (!s.window.valid()) return fail(vm, type, BAD_NATIVE_WINDOW);
            s.window.post(s.pixels, s.width, s.height, s.width);
            if (!s.resize(s.window.width(), s.window.height())) return fail(vm, type, BAD_ALLOC);
          }
          return 1;
        }
        default -> { return Platform.MISSING; }
      }
    } catch (IndexOutOfBoundsException | IllegalArgumentException e) {
      return fail(vm, type, BAD_ATTRIBUTE);
    }
  }

  private static int channel(Object word) {
    return Math.max(0, Math.min(255, Math.round(255 * Gfx.f(word))));
  }

  private static final java.util.Set<Integer> CAPABILITIES = java.util.Set.of(0xb44, 0xb71, 0xb90, 0xbd0, 0xbe2, 0xc11, 0x8037, 0x809e, 0x80a0);

  private static int mask(Object on, int shift) { return (int) on != 0 ? 255 << shift : 0; }

  private static void fill(int[] pixels, int from, int to, Context c) {
    if (c.mask == -1) Arrays.fill(pixels, from, to, c.color);
    else for (int i = from; i < to; i++) pixels[i] = pixels[i] & ~c.mask | c.color & c.mask;
  }

  Object gl(String name, Object[] a) {
    Binding b = binding();
    Context c = (Context) b.context.data;
    Surface s = (Surface) b.draw.data;
    switch (name) {
      case "glGetError" -> { int code = c.error; c.error = 0; return code; }
      case "glClearColor" -> c.color = channel(a[3]) << 24 | channel(a[0]) << 16 | channel(a[1]) << 8 | channel(a[2]);
      case "glEnable", "glDisable" -> {
        int cap = (int) a[0];
        if (!CAPABILITIES.contains(cap)) c.error(0x500);
        else if (name.equals("glEnable")) c.enabled.add(cap);
        else c.enabled.remove(cap);
        c.scissor = c.enabled.contains(0xc11);
      }
      case "glIsEnabled" -> {
        if (!CAPABILITIES.contains((int) a[0])) c.error(0x500);
        return c.enabled.contains((int) a[0]) ? 1 : 0;
      }
      case "glColorMask" -> c.mask = mask(a[3], 24) | mask(a[0], 16) | mask(a[1], 8) | mask(a[2], 0);
      // There are no depth or stencil readbacks. Draws with those tests, blending or culling
      // enabled are refused, so the parameters below cannot affect a supported draw.
      case "glClearDepthf", "glClearStencil", "glDepthFunc", "glDepthMask", "glDepthRangef", "glStencilFunc", "glStencilMask", "glStencilOp",
          "glBlendFunc", "glBlendFuncSeparate", "glBlendEquation", "glBlendEquationSeparate", "glBlendColor", "glCullFace", "glFrontFace",
          "glLineWidth", "glPolygonOffset", "glHint" -> {}
      case "glGetString" -> {
        switch ((int) a[0]) {
          case 0x1f00 -> { return "apksim"; }
          case 0x1f01 -> { return "apksim software"; }
          case 0x1f02 -> { return "OpenGL ES " + ES_MAJOR + ".0 apksim"; }
          case 0x1f03 -> { return ""; } // extensions
          case 0x8b8c -> { return "OpenGL ES GLSL ES 1.00"; }
          default -> c.error(0x500);
        }
      }
      case "glScissor" -> {
        if ((int) a[2] < 0 || (int) a[3] < 0) c.error(0x501);
        else { c.x = (int) a[0]; c.y = (int) a[1]; c.w = (int) a[2]; c.h = (int) a[3]; }
      }
      case "glViewport" -> {
        if ((int) a[2] < 0 || (int) a[3] < 0) c.error(0x501);
        else for (int i = 0; i < 4; i++) c.viewport[i] = (int) a[i];
      }
      case "glGetIntegerv" -> {
        int[] value = switch ((int) a[0]) {
          case 0xba2 -> c.viewport;
          case 0x8b8d -> new int[]{c.triangles.current()};
          case 0x8869 -> new int[]{8}; // GL_MAX_VERTEX_ATTRIBS
          case 0xc10 -> new int[]{c.x, c.y, c.w, c.h};
          case 0xd33 -> new int[]{MAX_SIDE}; // largest texture
          case 0xd3a -> new int[]{MAX_SIDE, MAX_SIDE}; // largest viewport
          default -> null;
        };
        if (value == null) return Platform.MISSING;
        if (a[1] instanceof java.nio.IntBuffer out) {
          if (out.remaining() < value.length) throw new Vm.Thrown(new IllegalArgumentException("remaining() < " + value.length));
          for (int i = 0; i < value.length; i++) out.put(out.position() + i, value[i]);
          return null;
        }
        if (!(a[1] instanceof int[] out)) return Platform.MISSING;
        if ((int) a[2] < 0 || (int) a[2] > out.length - value.length) throw new Vm.Thrown(new IllegalArgumentException("short array"));
        System.arraycopy(value, 0, out, (int) a[2], value.length);
      }
      case "glClear" -> {
        int mask = (int) a[0];
        if ((mask & ~0x4500) != 0) c.error(0x501);
        else if ((mask & 0x4000) != 0) {
          if (!c.scissor && c.mask == -1) Arrays.fill(s.pixels, c.color);
          else if (!c.scissor) fill(s.pixels, 0, s.pixels.length, c);
          else {
            int x = Math.max(0, c.x), right = (int) Math.min(s.width, (long) c.x + c.w);
            long top = Math.min(s.height, (long) c.y + c.h);
            if (right > x) for (int y = Math.max(0, c.y); y < top; y++) {
              int row = (s.height - 1 - y) * s.width;
              fill(s.pixels, row + x, row + right, c);
            }
          }
        }
      }
      case "glReadPixels" -> {
        s = (Surface) b.read.data;
        int x = (int) a[0], y = (int) a[1], w = (int) a[2], h = (int) a[3];
        if ((int) a[4] != 0x1908 || (int) a[5] != 0x1401 || !(a[6] instanceof ByteBuffer dest)) return Platform.MISSING;
        if (w < 0 || h < 0) { c.error(0x501); return null; }
        if (w == 0 || h == 0) return null;
        if ((long) w * h > dest.remaining() / 4) throw new Vm.Thrown(new IllegalArgumentException("buffer too small"));
        ByteBuffer rgba = dest.duplicate();
        for (int j = 0; j < h; j++) for (int i = 0; i < w; i++) {
          int col = x + i, row = s.height - 1 - (y + j);
          int argb = col < 0 || col >= s.width || row < 0 || row >= s.height ? 0 : s.pixels[row * s.width + col];
          rgba.putInt(Integer.rotateLeft(argb, 8));
        }
      }
      case "glFlush", "glFinish" -> {} // all writes have already completed
      default -> { return c.triangles.gl(c, s, name, a); }
    }
    return null;
  }
}
