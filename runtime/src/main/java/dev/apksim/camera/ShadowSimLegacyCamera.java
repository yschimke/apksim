package dev.apksim.camera;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.CameraCompatibilityInfo;
import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.Parcel;
import android.os.Process;
import android.view.Surface;
import dev.apksim.video.InputSurface;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/**
 * {@code android.hardware.Camera}, the API before Camera2, on the fake cameras ({@code --camera fake}). Robolectric's
 * shadow replaces the class's public methods and never sends a frame, and it listed no camera. This one answers only the
 * natives, so what an app calls is Android's own code: a frame, a picture, a focus reaches it as the camera service's
 * does, through {@code postEventFromNative} and the Looper the camera was opened on. {@link FakeCamera}'s thread asks for
 * each frame ({@link #frame}), and draws.
 */
@Implements(value = Camera.class, isInAndroidSdk = false)
public class ShadowSimLegacyCamera {
  // Camera's private message types.
  private static final int SHUTTER = 0x2, FOCUS = 0x4, PREVIEW_FRAME = 0x10, POSTVIEW = 0x40, RAW = 0x80, JPEG = 0x100;
  private static final int EACCES = 13, EBUSY = 16, ENODEV = 19;

  /** The cameras open now, by id. */
  private static final Map<Integer, ShadowSimLegacyCamera> OPEN = new ConcurrentHashMap<>();

  @RealObject private Camera camera;

  private Object weakCamera;
  private int id;
  private Map<String, String> parameters;
  private Surface surface;
  /** Whether {@link #surface} is one this class made, of an app's SurfaceTexture. */
  private boolean own;
  private boolean previewing;
  private boolean frames;
  private boolean buffered;
  private final ArrayDeque<byte[]> buffers = new ArrayDeque<>();
  private int turn;
  /** Frames until a focus that was asked for is done; 0 when none was. */
  private int focusing;
  /** The messages of a picture that was asked for; 0 when none was. */
  private int picture;
  private int audioRestriction;
  /** A MediaRecorder's (setCamera), while it records. */
  private Surface recorder;

  private static boolean listed(int id) {
    return count() > id && id >= 0;
  }

  private static int count() {
    String v = System.getProperty("apksim.camera", "");
    return v.equals("fake") || v.startsWith("fake=") ? 2 : 0;
  }

  @Implementation
  protected static int _getNumberOfCameras(Parcel attribution, int devicePolicy) {
    return count();
  }

  @Implementation
  protected static void _getCameraInfo(int id, CameraCompatibilityInfo compat, Parcel attribution, int devicePolicy, Camera.CameraInfo info) {
    if (!listed(id)) throw new RuntimeException("Fail to get camera info");
    info.facing = id == 0 ? Camera.CameraInfo.CAMERA_FACING_BACK : Camera.CameraInfo.CAMERA_FACING_FRONT;
    info.orientation = FakeCamera.sensorOrientation(String.valueOf(id));
    info.canDisableShutterSound = true;
  }

  /** 0, or a negative errno: Camera.open then throws "Fail to connect to camera service". */
  @Implementation
  protected int native_setup(Object weakCamera, int id, CameraCompatibilityInfo compat, boolean forceSlowJpeg, Parcel attribution, int devicePolicy) {
    if (!listed(id)) return -ENODEV;
    Context app = RuntimeEnvironment.getApplication();
    if (app != null && app.checkPermission(Manifest.permission.CAMERA, Process.myPid(), Process.myUid())
        != PackageManager.PERMISSION_GRANTED) {
      System.err.println("[apksim] camera: Camera.open " + id + ": denied, no CAMERA permission");
      return -EACCES;
    }
    if (OPEN.putIfAbsent(id, this) != null) return -EBUSY;
    System.err.println("[apksim] camera: Camera.open " + id);
    this.id = id;
    this.weakCamera = weakCamera;
    parameters = defaults();
    return 0;
  }

  @Implementation
  protected void native_release() {
    if (!OPEN.remove(id, this)) return;
    FakeCamera.remove(this);
    synchronized (this) {
      previewing = false;
      picture = focusing = 0;
      buffers.clear();
      recorder = null;
      show(null, false);
    }
  }

  /** Between tests: a camera a test left open is closed, as its process's end closes it. */
  public static void reset() {
    for (ShadowSimLegacyCamera c : OPEN.values()) c.native_release();
  }

  /**
   * MediaRecorder.start and its end (null): the camera's frames go to {@code to} too. Recording starts a stopped preview,
   * which goes on afterwards (CameraClient::startRecordingMode): Open Camera stops its own first. {@code preview}, the
   * recorder's setPreviewDisplay, takes the place of the camera's own when there is one.
   */
  public void record(Surface to, Surface preview) {
    synchronized (this) {
      recorder = to;
      if (to != null) previewing = true;
      if (preview != null) show(preview, false);
    }
    if (to != null && OPEN.get(id) == this) FakeCamera.add(this);
  }

  /** The open camera behind {@code camera}, or null. */
  public static ShadowSimLegacyCamera of(Camera camera) {
    if (camera == null) return null;
    ShadowSimLegacyCamera c = Shadow.extract(camera);
    return OPEN.get(c.id) == c ? c : null;
  }

  // Handing the camera to MediaRecorder's process and back: here it is this one.
  @Implementation
  protected void unlock() {}

  @Implementation
  protected void lock() {}

  @Implementation
  protected void reconnect() {}

  // ---------------------------------------------------------------- the preview

  @Implementation
  protected synchronized void setPreviewSurface(Surface s) {
    show(s, false);
  }

  @Implementation
  protected synchronized void setPreviewTexture(SurfaceTexture t) {
    show(t == null ? null : new Surface(t), true);
  }

  private void show(Surface s, boolean made) {
    if (own && surface != null) surface.release();
    surface = s;
    own = made;
  }

  @Implementation
  protected void startPreview() {
    connected();
    synchronized (this) {
      previewing = true;
    }
    FakeCamera.add(this);
  }

  @Implementation
  protected synchronized void _stopPreview() {
    previewing = false;
    focusing = 0;
  }

  @Implementation
  protected synchronized boolean previewEnabled() {
    return previewing;
  }

  /** Without the app's own buffers a frame is asked for one by one: Camera calls this again after each. */
  @Implementation
  protected synchronized void setHasPreviewCallback(boolean installed, boolean manualBuffer) {
    frames = installed;
    buffered = manualBuffer;
    // JNICameraContext::setCallbackMode: buffers given for one callback are not the next one's.
    if (!installed || !manualBuffer) buffers.clear();
  }

  @Implementation
  protected synchronized void _addCallbackBuffer(byte[] buffer, int type) {
    if (buffer != null && type == PREVIEW_FRAME) buffers.add(buffer);
  }

  @Implementation
  protected synchronized void setDisplayOrientation(int degrees) {
    if (degrees != 0 && degrees != 90 && degrees != 180 && degrees != 270) {
      throw new RuntimeException("set display orientation failed");
    }
    turn = degrees;
  }

  // ---------------------------------------------------------------- focus, pictures and what the cameras have not

  @Implementation
  protected synchronized void native_autoFocus() {
    if (!previewing) throw new RuntimeException("autoFocus failed");
    focusing = 3;
  }

  @Implementation
  protected synchronized void native_cancelAutoFocus() {
    focusing = 0;
  }

  @Implementation
  protected void enableFocusMoveCallback(int enable) {}

  /** The preview stops, as on a device: the app starts it again once it has the picture. */
  @Implementation
  protected void native_takePicture(int messages) {
    connected();
    synchronized (this) {
      if (!previewing) throw new RuntimeException("takePicture failed");
      picture = messages;
      previewing = false;
    }
  }

  @Implementation
  protected void startSmoothZoom(int value) {
    throw new IllegalArgumentException("start smooth zoom failed");
  }

  @Implementation
  protected void stopSmoothZoom() {}

  @Implementation
  protected boolean _enableShutterSound(boolean enabled) {
    return true;
  }

  @Implementation
  protected void _startFaceDetection(int type) {
    throw new IllegalArgumentException("Face detection type=" + type + " is not supported");
  }

  @Implementation
  protected void _stopFaceDetection() {}

  @Implementation
  protected void setAudioRestriction(int mode) {
    audioRestriction = mode;
  }

  @Implementation
  protected int getAudioRestriction() {
    return audioRestriction;
  }

  // ---------------------------------------------------------------- parameters

  /** What Cameras.characteristics says of the same cameras: no flash, no zoom, no metering areas. */
  private static Map<String, String> defaults() {
    StringJoiner sizes = new StringJoiner(",");
    int[][] all = FakeCamera.sizes();
    for (int[] s : all) sizes.add(s[0] + "x" + s[1]);
    // The first size a preview is commonly shown in: a phone's camera does not start at its largest.
    int[] preview = all[0];
    for (int[] s : all) if (s[0] == 1280 && s[1] == 720) preview = s;
    Map<String, String> p = new LinkedHashMap<>();
    p.put("preview-size", preview[0] + "x" + preview[1]);
    p.put("preview-size-values", sizes.toString());
    p.put("picture-size", all[0][0] + "x" + all[0][1]);
    p.put("picture-size-values", sizes.toString());
    p.put("preview-format", "yuv420sp");
    p.put("preview-format-values", "yuv420sp,yuv420p");
    p.put("picture-format", "jpeg");
    p.put("picture-format-values", "jpeg");
    p.put("preview-frame-rate", "30");
    p.put("preview-frame-rate-values", "15,30");
    p.put("preview-fps-range", "15000,30000");
    p.put("preview-fps-range-values", "(15000,30000),(30000,30000)");
    p.put("jpeg-quality", "90");
    p.put("jpeg-thumbnail-quality", "90");
    p.put("jpeg-thumbnail-width", "0");
    p.put("jpeg-thumbnail-height", "0");
    p.put("jpeg-thumbnail-size-values", "0x0");
    p.put("focus-mode", "auto");
    p.put("focus-mode-values", "auto,continuous-picture");
    p.put("focal-length", "4.0");
    p.put("focus-distances", "0.95,1.9,Infinity");
    p.put("horizontal-view-angle", "60.0");
    p.put("vertical-view-angle", "45.0");
    p.put("whitebalance", "auto");
    p.put("whitebalance-values", "auto");
    p.put("antibanding", "auto");
    p.put("antibanding-values", "auto");
    p.put("exposure-compensation", "0");
    p.put("max-exposure-compensation", "0");
    p.put("min-exposure-compensation", "0");
    p.put("exposure-compensation-step", "0");
    p.put("zoom", "0");
    p.put("max-zoom", "0");
    p.put("zoom-supported", "false");
    p.put("smooth-zoom-supported", "false");
    p.put("max-num-focus-areas", "0");
    p.put("max-num-metering-areas", "0");
    p.put("max-num-detected-faces-hw", "0");
    p.put("max-num-detected-faces-sw", "0");
    p.put("auto-exposure-lock-supported", "false");
    p.put("auto-whitebalance-lock-supported", "false");
    p.put("video-stabilization-supported", "false");
    p.put("video-snapshot-supported", "false");
    p.put("recording-hint", "false");
    return p;
  }

  @Implementation
  protected synchronized String native_getParameters() {
    connected();
    StringJoiner flat = new StringJoiner(";");
    parameters.forEach((k, v) -> flat.add(k + "=" + v));
    return flat.toString();
  }

  /** Refused as a whole for a value the camera does not list, as the camera service refuses it. */
  @Implementation
  protected synchronized void native_setParameters(String flat) {
    connected();
    Map<String, String> next = new LinkedHashMap<>();
    for (String pair : flat.split(";")) {
      int at = pair.indexOf('=');
      if (at > 0) next.put(pair.substring(0, at), pair.substring(at + 1));
    }
    for (String key : new String[] {"preview-size", "picture-size", "preview-format", "picture-format", "focus-mode"}) {
      String v = next.get(key), all = parameters.get(key + "-values");
      if (v != null && !java.util.List.of(all.split(",")).contains(v)) {
        System.err.println("[apksim] camera: setParameters " + key + "=" + v + " is none of " + all);
        throw new RuntimeException("setParameters failed");
      }
    }
    parameters = next;
  }

  private void connected() {
    if (OPEN.get(id) != this) throw new RuntimeException("Camera is being used after Camera.release() was called");
  }

  // ---------------------------------------------------------------- frames, on FakeCamera's thread

  /** Whether the app has it open and its preview runs, for the `camera` command. */
  synchronized boolean streaming() {
    return previewing;
  }

  boolean open() {
    return OPEN.get(id) == this;
  }

  /**
   * One frame of this camera: into the preview, the preview callback, and a picture or a focus that is due. False when
   * nothing wanted one.
   */
  boolean frame(long n, long wall, long timestamp, long monotonic) {
    Surface to, record;
    int degrees, messages, format;
    boolean send;
    byte[] buffer = null;
    int[] size, still;
    int quality, rotation;
    synchronized (this) {
      if (!open()) return false;
      messages = picture;
      picture = 0;
      record = recorder;
      if (!previewing && messages == 0) return false;
      to = previewing ? surface : null;
      degrees = turn;
      size = size("preview-size");
      still = size("picture-size");
      quality = number("jpeg-quality", 90);
      rotation = number("rotation", 0);
      format = "yuv420p".equals(parameters.get("preview-format")) ? 1 : 0;
      send = previewing && frames;
      if (send && buffered) {
        buffer = buffers.poll();
        send = buffer != null;
      } else if (send) {
        frames = false;
      }
      if (focusing > 0 && --focusing == 0) post(FOCUS, 1, null);
    }
    String name = String.valueOf(id);
    if (to != null) FakeCamera.preview(to, name, size, degrees, n, wall, timestamp);
    InputSurface input = record == null ? null : InputSurface.of(record);
    if (input != null) FakeCamera.encode(record, input, name, n, wall, monotonic);
    if (send) {
      byte[] data = pixels(FakeCamera.raw(size[0], size[1], name, n, wall), size[0], size[1], format == 1, buffer);
      if (data != null) post(PREVIEW_FRAME, 0, data);
    }
    if (messages != 0) {
      if ((messages & SHUTTER) != 0) post(SHUTTER, 0, null);
      if ((messages & RAW) != 0) post(RAW, 0, null);
      if ((messages & (POSTVIEW | JPEG)) != 0) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        FakeCamera.raw(still[0], still[1], name, n, wall).compress(Bitmap.CompressFormat.JPEG, quality, out);
        byte[] jpeg = ShadowSimImageReader.withOrientation(out.toByteArray(), rotation);
        if ((messages & POSTVIEW) != 0) post(POSTVIEW, 0, jpeg);
        if ((messages & JPEG) != 0) post(JPEG, 0, jpeg);
      }
    }
    return true;
  }

  private int[] size(String key) {
    String[] wh = parameters.get(key).split("x");
    return new int[] {Integer.parseInt(wh[0]), Integer.parseInt(wh[1])};
  }

  private int number(String key, int otherwise) {
    try {
      return Integer.parseInt(parameters.getOrDefault(key, ""));
    } catch (NumberFormatException e) {
      return otherwise;
    }
  }

  /** Nothing is told once release() has returned, whatever was being drawn meanwhile. */
  private synchronized void post(int what, int arg, Object data) {
    if (!open()) return;
    ReflectionHelpers.callStaticMethod(Camera.class, "postEventFromNative", ClassParameter.from(Object.class, weakCamera),
        ClassParameter.from(int.class, what), ClassParameter.from(int.class, arg), ClassParameter.from(int.class, 0),
        ClassParameter.from(Object.class, data));
  }

  /**
   * NV21, or YV12 with its rows at multiples of 16 bytes (ImageFormat.YV12), in {@code into}, the app's own buffer, if
   * there is one. Null when that is too small: the frame is dropped, as on a device.
   */
  private static byte[] pixels(Bitmap raw, int w, int h, boolean yv12, byte[] into) {
    int length = w * h + (w + 1) / 2 * ((h + 1) / 2) * 2;
    if (!yv12 && into != null && into.length < length) return null;
    byte[] nv21 = yv12 || into == null ? new byte[length] : into;
    ShadowSimImageReader.yuv(raw, w, h, ByteBuffer.wrap(nv21));
    if (!yv12) return nv21;
    int stride = (w + 15) / 16 * 16, half = (stride / 2 + 15) / 16 * 16, rows = h / 2;
    int size = stride * h + half * rows * 2;
    if (into != null && into.length < size) return null;
    byte[] out = into == null ? new byte[size] : into;
    for (int y = 0; y < h; y++) System.arraycopy(nv21, y * w, out, y * stride, w);
    for (int y = 0; y < rows; y++) {
      for (int x = 0; x < w / 2; x++) {
        int from = w * h + y * ((w + 1) / 2) * 2 + x * 2;
        out[stride * h + y * half + x] = nv21[from];
        out[stride * h + half * rows + y * half + x] = nv21[from + 1];
      }
    }
    return out;
  }
}
