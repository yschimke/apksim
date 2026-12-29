package dev.apksim.art;

import dev.apksim.art.Vm.Obj;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/** SurfaceTexture, and Surfaces that an app makes itself. Frames reach a TextureView or the app's listener. Reading them
 * as an OpenGL texture needs a context, which this device cannot give, and fails as it does on a phone without one. */
final class Textures {
  static final String TYPE = Surfaces.TEXTURE;
  private static final String LISTENER = "Landroid/graphics/SurfaceTexture$OnFrameAvailableListener;";

  /** A texture that no view owns. */
  private static final class Queue {
    int width = 1, height = 1;
    boolean released;
    Object listener, handler;
    final List<GuestSurface> producers = new ArrayList<>();
  }

  private Textures() {}

  static Object call(Vm vm, String owner, String method, Obj self, Object[] a) {
    if (owner.equals(GuestSurface.SURFACE)) {
      if (method.equals("<init>(" + TYPE + ")V")) return surface(vm, self, (Obj) a[0]);
      return self != null && self.data == null && method.equals("isValid()Z") ? 0 : Platform.MISSING;
    }
    String name = method.substring(0, method.indexOf('('));
    if (name.equals("<init>")) {
      self.data = new Queue();
      return null;
    }
    if (self == null || !(self.data instanceof Queue) && !(self.data instanceof Surfaces.Texture)) return Platform.MISSING;
    Queue q = self.data instanceof Queue own ? own : null;
    switch (name) {
      case "setDefaultBufferSize" -> {
        if (self.data instanceof Surfaces.Texture view) view.setDefaultBufferSize((int) a[0], (int) a[1]);
        else synchronized (q) {
          q.width = (int) a[0];
          q.height = (int) a[1];
          for (GuestSurface s : q.producers) s.follow(q.width, q.height);
        }
      }
      case "setOnFrameAvailableListener" -> {
        if (q == null) return Platform.MISSING; // the view listens, and tells through its own listener
        q.handler = a.length > 1 ? a[1] : null;
        q.listener = a[0];
      }
      case "release" -> {
        if (q != null) synchronized (q) {
          q.released = true;
          for (GuestSurface s : q.producers) s.follow(0, 0);
          q.producers.clear();
        }
      }
      case "isReleased" -> { return q != null && q.released ? 1 : 0; }
      case "getTimestamp" -> { return 0L; } // of the frame in the texture: none was read
      case "getTransformMatrix" -> {
        float[] m = (float[]) a[0];
        if (m.length != 16) throw new Vm.Thrown(new IllegalArgumentException());
        java.util.Arrays.fill(m, 0);
        m[0] = m[5] = m[10] = m[15] = 1; // until a frame is read
      }
      case "updateTexImage" -> throw new Vm.Thrown(new IllegalStateException("Unable to update texture contents (see logcat for details)"));
      case "attachToGLContext", "detachFromGLContext" ->
          throw new Vm.Thrown(new RuntimeException("Error during " + name + " (see logcat for details)"));
      default -> { return Platform.MISSING; }
    }
    return null;
  }

  private static Object surface(Vm vm, Obj self, Obj texture) {
    if (texture == null) throw new Vm.Thrown(new IllegalArgumentException("surfaceTexture must not be null"));
    if (texture.data instanceof Surfaces.Texture view) view.produce(self);
    else if (texture.data instanceof Queue q) synchronized (q) {
      GuestSurface made = new GuestSurface(vm, q.released ? 0 : q.width, q.released ? 0 : q.height, frame -> arrived(vm, texture, q));
      self.data = made;
      q.producers.add(made);
    } else throw new UnsupportedOperationException(GuestSurface.SURFACE + ".<init>(" + TYPE + ")V");
    return null;
  }

  private static void arrived(Vm vm, Obj texture, Queue q) {
    Object listener = q.listener;
    if (listener == null) return;
    Runnable tell = () -> vm.call(listener, "onFrameAvailable", "(" + TYPE + ")V", texture);
    if (q.handler == null) vm.framework.loopers.postMain(tell);
    else vm.call(q.handler, "post", "(Ljava/lang/Runnable;)Z", vm.framework.loopers.task(tell));
  }

  /** The Surface an image reader hands to those who draw for it. Each frame reaches it as rows of RGBA bytes. */
  static Obj reader(Vm vm, Object reader, int width, int height) {
    Obj peer = vm.allocate(GuestSurface.SURFACE);
    peer.data = new GuestSurface(vm, width, height, frame -> vm.call(reader, "posted", "([B)V", (Object) bytes(frame)));
    return peer;
  }

  private static byte[] bytes(BufferedImage frame) {
    int[] in = ((java.awt.image.DataBufferInt) frame.getRaster().getDataBuffer()).getData();
    byte[] out = new byte[in.length * 4];
    var to = java.nio.ByteBuffer.wrap(out).order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer();
    for (int i = 0; i < in.length; i++) to.put(i, in[i] & 0xff00ff00 | (in[i] & 255) << 16 | in[i] >>> 16 & 255);
    return out;
  }
}
