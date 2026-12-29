package dev.apksim.art;

import static dev.apksim.art.GuestCanvas.buffer;
import static dev.apksim.art.GuestCanvas.graphics;

import dev.apksim.art.Vm.Obj;
import java.awt.Graphics2D;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;

/** SurfaceView and TextureView: views whose pixels the app posts on its own time. */
final class Surfaces {
  static final String TEXTURE = "Landroid/graphics/SurfaceTexture;";
  private Surfaces() {}

  /** Told once per frame, after layout, so buffers follow the size of their views. */
  interface Sized { void sized(); }

  static class Surface extends Widget implements Sized {
    final GuestSurface surface;
    private boolean onTop;
    Surface(Vm vm, Obj peer) { super(vm, peer); surface = new GuestSurface(vm); skipDraw = true; }
    @Override void onAttachedToWindow() { super.onAttachedToWindow(); Win win = attachedWin(); if (win != null) win.sized.add(this); vm.framework.invalidate(); }
    @Override void onDetachedFromWindow() { drop(); super.onDetachedFromWindow(); }
    private void drop() { for (Win w : vm.framework.windows.all) w.sized.remove(this); surface.detach(); }
    @Override public void sized() {
      Win win = attachedWin();
      if (win == null || !win.visible || win.root.visibility != 0) surface.detach(); else surface.size(this);
    }
    /** Gone with its window, when the app leaves the screen. It comes back with the window's next layout. */
    @Override void onWindowVisibilityChanged(int v) { super.onWindowVisibilityChanged(v); if (v != 0) surface.detach(); }
    Obj getHolder() { return surface.holder; }
    void setZOrderMediaOverlay(boolean v) { onTop = v; }
    void setZOrderOnTop(boolean v) { onTop = v; }
    void setSecure(boolean v) {}
    void setSurfaceLifecycle(int v) {}
    @Override void dispatchDraw(Obj canvas) {
      if (!((GuestCanvas) canvas.data).dry) ((GuestCanvas) canvas.data).host(g -> surface.draw(g, width, height));
      super.dispatchDraw(canvas);
    }
    @Override Object getAccessibilityClassName() { return "android.view.SurfaceView"; }
  }

  static final class Texture extends Widget implements Sized {
    private volatile Obj texture;
    private Object listener;
    private volatile BufferedImage image;
    private final java.util.concurrent.atomic.AtomicBoolean changed = new java.util.concurrent.atomic.AtomicBoolean();
    private GuestCanvas locked;
    private AffineTransform matrix;
    private Obj matrixPeer;
    private int w, h, bufferW, bufferH;
    private boolean opaque = true, own;
    private GuestSurface eglWindow;
    private final java.util.List<GuestSurface> producers = new java.util.concurrent.CopyOnWriteArrayList<>(); // the Surfaces made of the texture
    /** EGL can reconnect to the same texture many times. Keep one producer until that texture goes away. */
    synchronized GuestSurface eglWindow(Obj target) {
      if (target != texture) return null;
      if (eglWindow == null) {
        eglWindow = new GuestSurface(vm, bufferW, bufferH, this::posted, true);
        producers.add(eglWindow);
      }
      return eglWindow;
    }
    /** A Surface whose frames this view shows. */
    void produce(Obj peer) {
      GuestSurface s = new GuestSurface(vm, bufferW, bufferH, this::posted, true);
      peer.data = s;
      producers.add(s);
    }
    private void posted(BufferedImage frame) {
      BufferedImage copy = buffer(frame.getWidth(), frame.getHeight());
      copy.getRaster().setDataElements(0, 0, frame.getRaster());
      image = copy;
      updated();
    }
    Texture(Vm vm, Obj peer) { super(vm, peer); }
    @Override void onAttachedToWindow() { super.onAttachedToWindow(); Win win = attachedWin(); if (win != null) win.sized.add(this); vm.framework.invalidate(); }
    @Override void onDetachedFromWindow() {
      for (Win win : vm.framework.windows.all) win.sized.remove(this);
      if (texture != null) {
        boolean release = listener == null || (int) vm.call(listener, "onSurfaceTextureDestroyed", "(" + TEXTURE + ")Z", texture) != 0;
        if (locked != null) locked.close();
        locked = null;
        changed.set(false);
        if (release) image = null;
        synchronized (this) { texture = null; eglWindow = null; }
        w = h = 0;
        for (GuestSurface s : producers) s.follow(0, 0);
        producers.clear();
      }
      super.onDetachedFromWindow();
    }
    @Override public void sized() {
      if (width <= 0 || height <= 0) return;
      boolean fresh = texture == null;
      if (fresh || width != w || height != h) {
        if (fresh) { texture = vm.allocate(TEXTURE); texture.data = this; }
        w = bufferW = width;
        h = bufferH = height;
        for (GuestSurface s : producers) s.follow(w, h);
        if (listener != null) vm.call(listener, fresh ? "onSurfaceTextureAvailable" : "onSurfaceTextureSizeChanged", "(" + TEXTURE + "II)V", texture, w, h);
      }
      // A listener sees the buffer consumed by this traversal. A producer may have swapped dozens of
      // intermediate buffers while the main thread was busy. Never queue a guest callback for each swap.
      if (changed.getAndSet(false) && listener != null)
        vm.call(listener, "onSurfaceTextureUpdated", "(" + TEXTURE + ")V", texture);
    }
    void setSurfaceTextureListener(Object l) { listener = l; }
    Object getSurfaceTextureListener() { return listener; }
    Obj getSurfaceTexture() { return texture; }
    boolean isAvailable() { return texture != null; }
    boolean isOpaque() { return opaque; }
    void setOpaque(boolean v) { opaque = v; invalidate(); }
    void setDefaultBufferSize(int width, int height) { bufferW = width; bufferH = height; for (GuestSurface s : producers) s.follow(width, height); }
    void setTransform(Obj m) { matrixPeer = m; matrix = m == null ? null : new AffineTransform((AffineTransform) m.data); invalidate(); }
    Obj getTransform(Obj into) {
      Obj out = into != null ? into : vm.construct("Landroid/graphics/Matrix;");
      ((AffineTransform) out.data).setTransform(matrix == null ? new AffineTransform() : matrix);
      return out;
    }
    Obj lockCanvas() { return lockCanvas(null); }
    Obj lockCanvas(Obj dirty) {
      if (texture == null || locked != null) return null;
      if (image == null || image.getWidth() != bufferW || image.getHeight() != bufferH) image = buffer(bufferW, bufferH);
      locked = new GuestCanvas(graphics(image), bufferW, bufferH, null);
      return locked.peer;
    }
    void unlockCanvasAndPost(Obj canvas) {
      if (locked == null || locked.peer != canvas) throw new Vm.Thrown(new IllegalArgumentException("Canvas object must be the same instance that was previously returned by lockCanvas"));
      locked.close();
      locked = null;
      updated();
    }
    private void updated() {
      if (changed.compareAndSet(false, true)) postInvalidate();
    }
    Obj getBitmap() { return getBitmap(width, height); }
    Obj getBitmap(int w, int h) {
      if (image == null || w <= 0 || h <= 0) return null;
      BufferedImage copy = buffer(w, h);
      Graphics2D g = copy.createGraphics();
      try { paint(g, w, h); } finally { g.dispose(); }
      return Bitmaps.peer(vm, copy);
    }
    @Override void setBackground(Obj d) { if (d != null) throw new Vm.Thrown(new UnsupportedOperationException("TextureView doesn't support displaying a background drawable")); }
    @Override void onDraw(Obj canvas) {
      if (image == null || ((GuestCanvas) canvas.data).dry) return;
      ((GuestCanvas) canvas.data).host(g -> { if (matrix != null) g.transform(matrix); paint(g, width, height); });
    }
    /** The last frame, without its alpha in an opaque view. */
    private void paint(Graphics2D g, int w, int h) {
      if (opaque) {
        g.setColor(java.awt.Color.BLACK);
        g.fillRect(0, 0, w, h);
      }
      g.drawImage(image, 0, 0, w, h, null);
    }
    @Override Object getAccessibilityClassName() { return "android.view.TextureView"; }
  }
}
