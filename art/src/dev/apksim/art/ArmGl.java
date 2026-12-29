package dev.apksim.art;

/** libEGL, libGLES and libvulkan of a device whose GPU driver has not loaded: there is no display to initialize and
 * no Vulkan device. Native code can query a Java software context on the same thread.
 * A GL call without a current context does nothing, as on a phone. */
final class ArmGl {
  static final int SUCCESS = 0x3000, NOT_INITIALIZED = 0x3001, BAD_CONTEXT = 0x3006, BAD_DISPLAY = 0x3008, BAD_PARAMETER = 0x300c;
  private final ArmRuntime rt;
  private final ArmLibc libc;
  private final ArmMemory mem;
  private final ThreadLocal<int[]> error = ThreadLocal.withInitial(() -> new int[] {SUCCESS});
  private final ThreadLocal<boolean[]> told = ThreadLocal.withInitial(() -> new boolean[1]);

  ArmGl(ArmRuntime rt, ArmLibc libc) { this.rt = rt; this.libc = libc; mem = rt.mem; }

  private long fail(int code) { error.get()[0] = code; return 0; }

  ArmImport bind(String name) {
    if (name.startsWith("egl") && name.length() > 3 && Character.isUpperCase(name.charAt(3))) return egl(name);
    if (name.startsWith("gl") && name.length() > 2 && Character.isUpperCase(name.charAt(2))) return (cpu, s) -> {
      GuestGraphics graphics = rt.vm.framework.graphics;
      SoftwareEgl display = graphics.egl.current() ? graphics.egl : graphics.legacyEgl.current() ? graphics.legacyEgl : null;
      if (display != null) {
        if (name.equals("glGetString")) {
          Object value = display.gl(name, new Object[]{(int) cpu.x[0]});
          return value == null ? 0 : libc.literal((String) value);
        }
        if (name.equals("glGetError")) return (int) display.gl(name, new Object[0]);
        throw new UnsupportedOperationException("ARM64 GL call in a Java software context: " + name);
      }
      boolean[] once = told.get();
      if (!once[0]) {
        once[0] = true;
        System.err.println("E/libEGL: call to OpenGL ES API with no current context (logged once per thread): " + name);
      }
      cpu.v[0] = cpu.hi[0] = 0;
      return 0;
    };
    return switch (name) {
      case "vkGetInstanceProcAddr" -> (cpu, s) -> {
        String wanted = mem.string(cpu.x[1], 256);
        return switch (wanted) {
          case "vkCreateInstance", "vkEnumerateInstanceVersion", "vkEnumerateInstanceExtensionProperties",
              "vkEnumerateInstanceLayerProperties" -> rt.system(wanted);
          default -> 0;
        };
      };
      case "vkCreateInstance" -> (cpu, s) -> -9 & 0xffffffffL; // VK_ERROR_INCOMPATIBLE_DRIVER
      case "vkEnumerateInstanceVersion" -> (cpu, s) -> { mem.write(cpu.x[0], 4, 1 << 22); return 0; };
      case "vkEnumerateInstanceExtensionProperties" -> (cpu, s) -> { mem.write(cpu.x[1], 4, 0); return 0; };
      case "vkEnumerateInstanceLayerProperties" -> (cpu, s) -> { mem.write(cpu.x[0], 4, 0); return 0; };
      default -> null;
    };
  }

  private ArmImport egl(String name) {
    return switch (name) {
      case "eglGetDisplay", "eglGetPlatformDisplay", "eglGetPlatformDisplayEXT" -> (cpu, s) -> 0; // EGL_NO_DISPLAY
      case "eglGetError" -> (cpu, s) -> { int[] e = error.get(); int was = e[0]; e[0] = SUCCESS; return was; };
      case "eglGetProcAddress" -> (cpu, s) -> {
        String wanted = mem.string(cpu.x[0], 256);
        return bind(wanted) == null || wanted.startsWith("vk") ? 0 : rt.system(wanted);
      };
      case "eglGetCurrentDisplay", "eglGetCurrentContext", "eglGetCurrentSurface", "eglQueryAPI" -> (cpu, s) -> 0;
      case "eglReleaseThread" -> (cpu, s) -> { error.get()[0] = SUCCESS; return 1; };
      case "eglBindAPI" -> (cpu, s) -> (int) cpu.x[0] == 0x30a0 ? 1 : fail(BAD_PARAMETER); // only OpenGL ES
      // Client strings can be asked for without a display.
      case "eglQueryString" -> (cpu, s) -> cpu.x[0] == 0 && (int) cpu.x[1] == 0x3054 ? libc.literal("1.5") // EGL_VERSION
          : cpu.x[0] == 0 && (int) cpu.x[1] == 0x3055 ? libc.literal("EGL_EXT_client_extensions") : fail(BAD_DISPLAY);
      case "eglChooseConfig", "eglCopyBuffers", "eglCreateContext", "eglCreateImage", "eglCreateImageKHR",
          "eglCreatePbufferFromClientBuffer", "eglCreatePbufferSurface", "eglCreatePixmapSurface", "eglCreatePlatformWindowSurface",
          "eglCreatePlatformWindowSurfaceEXT", "eglCreateSync", "eglCreateSyncKHR", "eglCreateWindowSurface", "eglDestroyContext",
          "eglDestroyImage", "eglDestroyImageKHR", "eglDestroySurface", "eglDestroySync", "eglDestroySyncKHR", "eglClientWaitSync",
          "eglClientWaitSyncKHR", "eglWaitSync", "eglWaitSyncKHR", "eglGetConfigAttrib", "eglGetConfigs", "eglInitialize",
          "eglMakeCurrent", "eglPresentationTimeANDROID", "eglQueryContext", "eglQuerySurface", "eglSurfaceAttrib", "eglSwapBuffers",
          "eglSwapInterval", "eglTerminate", "eglBindTexImage", "eglReleaseTexImage", "eglSwapBuffersWithDamageKHR",
          "eglSwapBuffersWithDamageEXT", "eglSetDamageRegionKHR", "eglDupNativeFenceFDANDROID", "eglWaitGL", "eglWaitNative",
          "eglWaitClient" -> (cpu, s) -> name.startsWith("eglWait") && !name.contains("Sync") ? 1 : fail(BAD_DISPLAY);
      default -> null;
    };
  }
}
