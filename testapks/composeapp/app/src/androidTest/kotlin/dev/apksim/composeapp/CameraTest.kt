package dev.apksim.composeapp

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.HardwareBuffer
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.Manifest
import android.content.Intent
import android.graphics.ImageFormat as Formats
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Surface
import androidx.test.core.app.ActivityScenario
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * apksim's simulated camera (`--camera fake`; run with `-e camera fake`, or `-e camera off` for the default): the
 * camera features and a back and a front camera in CameraManager, or neither; with it, opening the camera needs the CAMERA
 * permission, a Camera2 repeating request fills an ImageReader with changing YUV frames whose timestamps match the
 * capture results, and CameraX binds a Preview and an ImageAnalysis (apksim://camera) and gets frames. apksim only.
 */
@RunWith(AndroidJUnit4::class)
class CameraTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val mode = InstrumentationRegistry.getArguments().getString("camera")
  private var usedCameraX = false

  private val onApksim = Build.FINGERPRINT == "robolectric" || Build.FINGERPRINT.startsWith("apksim/standalone/")

  @Before
  fun onApksimOnly() {
    assumeTrue("apksim's camera", onApksim)
    assumeTrue("run with -e camera fake|off and --camera fake|off", mode != null)
  }

  @Suppress("DEPRECATION")
  @Test fun aCameraSessionWritesToTheRecorderSurface() {
    assumeTrue(mode == "fake")
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    val device = open(context.getSystemService(Context.CAMERA_SERVICE) as CameraManager)
    val recorder = android.media.MediaRecorder()
    val movie = java.io.File(context.cacheDir, "camera.mp4")
    var session: CameraCaptureSession? = null
    try {
      recorder.setVideoSource(android.media.MediaRecorder.VideoSource.SURFACE)
      recorder.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4)
      recorder.setVideoEncoder(android.media.MediaRecorder.VideoEncoder.H264)
      recorder.setVideoSize(640, 480)
      recorder.setOutputFile(movie.path)
      recorder.prepare()
      val surface = recorder.surface
      device.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(s: CameraCaptureSession) { session = s }
        override fun onConfigureFailed(s: CameraCaptureSession) { fail("recorder session") }
      }, handler)
      waitFor("a recorder session") { session != null }
      val frames = java.util.concurrent.atomic.AtomicInteger()
      recorder.start()
      val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply { addTarget(surface) }.build()
      session!!.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
          frames.incrementAndGet()
        }
      }, handler)
      waitFor("four recorded frames") { frames.get() >= 4 }
      session!!.stopRepeating()
      recorder.stop()
    } finally {
      session?.close()
      device.close()
      recorder.release()
    }
    val reader = android.media.MediaExtractor()
    try {
      reader.setDataSource(movie.path)
      assertEquals(640, reader.getTrackFormat(0).getInteger(android.media.MediaFormat.KEY_WIDTH))
      reader.selectTrack(0)
      assertTrue(reader.advance())
    } finally { reader.release() }
  }

  /**
   * A MediaCodec's Surface as a session's output: an encoder's packets have the times of their frames on System.nanoTime's clock,
   * which an app times its sound by, not on SENSOR_TIMESTAMP's.
   */
  @Test fun aCameraSessionWritesToAnEncodersSurface() {
    assumeTrue(mode == "fake")
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    val surfaces = android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
    val format = android.media.MediaFormat.createVideoFormat("video/avc", 640, 480).apply {
      setInteger(android.media.MediaFormat.KEY_COLOR_FORMAT, surfaces)
      setInteger(android.media.MediaFormat.KEY_BIT_RATE, 1_000_000)
      setInteger(android.media.MediaFormat.KEY_FRAME_RATE, 30)
      setInteger(android.media.MediaFormat.KEY_I_FRAME_INTERVAL, 1)
    }
    val codec = android.media.MediaCodec.createEncoderByType("video/avc")
    assumeTrue("no encoder takes a Surface without OpenGL", surfaces in codec.codecInfo.getCapabilitiesForType("video/avc").colorFormats)
    codec.configure(format, null, null, android.media.MediaCodec.CONFIGURE_FLAG_ENCODE)
    val surface = codec.createInputSurface()
    codec.start()
    val device = open(context.getSystemService(Context.CAMERA_SERVICE) as CameraManager)
    var session: CameraCaptureSession? = null
    val encoded = mutableListOf<Long>()
    val before = System.nanoTime() / 1000
    try {
      @Suppress("DEPRECATION")
      device.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(s: CameraCaptureSession) { session = s }
        override fun onConfigureFailed(s: CameraCaptureSession) { fail("encoder session") }
      }, handler)
      waitFor("an encoder's session") { session != null }
      val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply { addTarget(surface) }.build()
      session!!.setRepeatingRequest(request, null, handler)
      val info = android.media.MediaCodec.BufferInfo()
      waitFor("six encoded frames") {
        val o = codec.dequeueOutputBuffer(info, 10_000)
        if (o >= 0) {
          if (info.size > 0 && info.flags and android.media.MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) encoded += info.presentationTimeUs
          codec.releaseOutputBuffer(o, false)
        }
        encoded.size >= 6
      }
      session!!.stopRepeating()
    } finally {
      session?.close()
      device.close()
      codec.release()
      surface.release()
    }
    val after = System.nanoTime() / 1000
    assertEquals("times in order", encoded.sorted().distinct(), encoded)
    assertTrue("$encoded within $before..$after", encoded.first() >= before && encoded.last() <= after)
  }

  @Test fun recordingProfilesMatchTheFakeCameras() {
    assumeTrue(mode == "fake" && android.os.Build.VERSION.SDK_INT >= 31)
    for (id in 0..1) {
      val q = android.media.CamcorderProfile.QUALITY_HIGH
      assertTrue(android.media.CamcorderProfile.hasProfile(id, q))
      val p = android.media.CamcorderProfile.get(id, q)
      val profiles = checkNotNull(android.media.CamcorderProfile.getAll(id.toString(), q))
      assertEquals(p.videoFrameWidth, profiles.videoProfiles.first().width)
      assertEquals(p.videoFrameHeight, profiles.videoProfiles.first().height)
      assertEquals(p.audioSampleRate, profiles.audioProfiles.first().sampleRate)
      assertTrue(p.videoFrameWidth > 0)
    }
    assertFalse(android.media.CamcorderProfile.hasProfile(2, android.media.CamcorderProfile.QUALITY_HIGH))
  }

  @Test
  fun theCameraFeaturesFollowTheOption() {
    val pm = context.packageManager
    val want = mode == "fake"
    assertEquals(want, pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY))
    assertEquals(want, pm.hasSystemFeature(PackageManager.FEATURE_CAMERA))
    assertEquals(want, pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT))
    assertEquals(want, ComposeApp.cameraAnyAtCreate)
  }

  /** The camera app apksim stands in for: there with a camera, and for photos alone. Taking one is in scripts/ci-smoke.sh. */
  @Test
  fun aCameraAppIsThereOnlyWithACamera() {
    val photo = Intent(MediaStore.ACTION_IMAGE_CAPTURE).resolveActivity(context.packageManager)
    assertEquals(mode == "fake", photo != null)
    assertNull(Intent(MediaStore.ACTION_VIDEO_CAPTURE).resolveActivity(context.packageManager))
  }

  @Test
  fun cameraManagerListsABackAndAFrontCameraOrNone() {
    val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    if (mode != "fake") {
      assertTrue(cm.cameraIdList.isEmpty())
      return
    }
    // android.hardware.camera is a camera facing away from the screen, camera.front one facing the user: both, as an
    // emulator lists them.
    assertEquals(listOf("0", "1"), cm.cameraIdList.toList())
    for ((id, facing, orientation) in listOf(Triple("0", CameraMetadata.LENS_FACING_BACK, 90), Triple("1", CameraMetadata.LENS_FACING_FRONT, 270))) {
      val c = cm.getCameraCharacteristics(id)
      assertEquals(facing, c.get(CameraCharacteristics.LENS_FACING))
      assertEquals(orientation, c.get(CameraCharacteristics.SENSOR_ORIENTATION))
      val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
      for (format in intArrayOf(ImageFormat.YUV_420_888, ImageFormat.JPEG)) {
        val sizes = map.getOutputSizes(format).map { "${it.width}x${it.height}" }
        assertTrue("$format: $sizes", "1280x720" in sizes && "1920x1080" in sizes)
        // 4:3 too, as most device cameras (issue 414: CameraX with FALLBACK_RULE_NONE needs the exact size listed).
        assertTrue("$format: $sizes", "1440x1080" in sizes && "640x480" in sizes)
        // CameraX offers a preview no size above the display's, and a small window is one.
        assertTrue("$format: $sizes", "320x240" in sizes)
      }
      assertFalse(c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)!!.isEmpty())
    }
  }

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val thread = HandlerThread("camera-test").apply { start() }
  private val handler = Handler(thread.looper)

  @After
  fun tearDown() {
    thread.quitSafely()
    // CameraX's provider is a process-wide singleton and each test here gets a new CameraManager: a provider left
    // from one CameraX test would hand the next one cameras that no longer exist.
    try {
      if (usedCameraX) {
        val provider = androidx.camera.lifecycle.ProcessCameraProvider.getInstance(context)
        waitFor("the camera provider") { provider.isDone }
        val shutdown = provider.get().shutdownAsync()
        waitFor("the camera provider's shutdown") { shutdown.isDone }
      }
    } finally {
      if (mode == "fake") shell("pm revoke ${context.packageName} ${Manifest.permission.CAMERA}")
    }
  }

  private fun shell(command: String): String {
    val pfd = instrumentation.uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() }
  }

  /**
   * Waits on the main thread (where the test runs here) until [done], letting the main queue run and the simulated
   * clock move as a device's would meanwhile.
   */
  private fun waitFor(what: String, seconds: Int = 15, done: () -> Boolean) {
    val until = System.nanoTime() + seconds * 1_000_000_000L
    while (!done()) {
      if (System.nanoTime() > until) fail("timed out waiting for $what")
      SystemClock.sleep(10)
      Thread.sleep(10)
    }
  }

  private fun open(cm: CameraManager): CameraDevice {
    var device: CameraDevice? = null
    var error: String? = null
    cm.openCamera("0", object : CameraDevice.StateCallback() {
      override fun onOpened(camera: CameraDevice) { device = camera }
      override fun onDisconnected(camera: CameraDevice) { error = "disconnected" }
      override fun onError(camera: CameraDevice, e: Int) { error = "error $e" }
    }, handler)
    waitFor("the camera to open") { device != null || error != null }
    assertEquals(null, error)
    return device!!
  }

  @Test
  fun switchingCameraOffAndBackToPatternRecoversInSameSession() {
    assumeTrue(mode == "fake")
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val device = open(cm)
    val reader = ImageReader.newInstance(640, 480, Formats.YUV_420_888, 4)
    val frames = CopyOnWriteArrayList<Triple<Long, Long, Int>>() // (timestamp, checksum, maxLuma)
    reader.setOnImageAvailableListener({ r ->
      r.acquireLatestImage()?.use { image ->
        val y = image.planes[0].buffer
        var sum = 0L
        var maxY = 0
        for (i in 0 until y.remaining() step 97) {
          val v = y.get(i).toInt() and 0xff
          sum += v.toLong() * (i % 13 + 1)
          if (v > maxY) maxY = v
        }
        frames.add(Triple(image.timestamp, sum, maxY))
      }
    }, handler)
    var session: CameraCaptureSession? = null
    try {
      val outputs = listOf(OutputConfiguration(reader.surface))
      device.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, { handler.post(it) },
        object : CameraCaptureSession.StateCallback() {
          override fun onConfigured(s: CameraCaptureSession) { session = s }
          override fun onConfigureFailed(s: CameraCaptureSession) { fail("session configure failed") }
        }))
      waitFor("camera session") { session != null }
      val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
        addTarget(reader.surface)
      }.build()
      session!!.setRepeatingRequest(request, null, handler)

      // 1. Moving pattern frames with changing content.
      waitFor("changing pattern frames") { frames.size >= 6 && frames.map { it.second }.distinct().size >= 2 }
      assertTrue("pattern should not be all black", frames.last().third > 30)

      // 2. Switch live source to `camera off`: drain buffered frames and observe black frames with advancing timestamps.
      shell("apksim camera off")
      val afterOff = frames.size
      waitFor("drain buffered frames after off") { frames.size >= afterOff + 3 }
      frames.clear()
      waitFor("black frames while off") { frames.size >= 4 }
      val offSnap = frames.toList()
      assertTrue("off frames should be black: $offSnap", offSnap.all { it.third <= 20 })
      for (i in 1 until offSnap.size) {
        assertTrue("timestamps must advance while off: $offSnap", offSnap[i].first > offSnap[i - 1].first)
      }

      // 3. Switch back to `camera pattern` on the SAME session: moving non-black content returns.
      shell("apksim camera pattern")
      val afterPattern = frames.size
      waitFor("drain buffered frames after pattern") { frames.size >= afterPattern + 3 }
      frames.clear()
      waitFor("moving pattern frames after recovery") {
        frames.size >= 6 && frames.any { it.third > 30 } && frames.map { it.second }.distinct().size >= 2
      }
      session!!.stopRepeating()
    } finally {
      shell("apksim camera pattern")
      session?.close()
      device.close()
      reader.setOnImageAvailableListener(null, null)
      val drained = java.util.concurrent.CountDownLatch(1)
      handler.post { drained.countDown() }
      drained.await(5, java.util.concurrent.TimeUnit.SECONDS)
      reader.close()
    }
  }

  @Test
  fun availabilityCallbacksReportEveryCameraThenOpenAndClose() {
    assumeTrue(mode == "fake")
    val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    val events = CopyOnWriteArrayList<String>()
    val callback = object : CameraManager.AvailabilityCallback() {
      override fun onCameraAvailable(cameraId: String) { events.add("available $cameraId") }
      override fun onCameraUnavailable(cameraId: String) { events.add("unavailable $cameraId") }
    }
    cm.registerAvailabilityCallback(callback, handler)
    try {
      // The first registration is told every listed camera at once.
      waitFor("the initial availability") { events.containsAll(listOf("available 0", "available 1")) }
      events.clear()
      val device = open(cm)
      waitFor("the camera to become unavailable") { "unavailable 0" in events }
      device.close()
      waitFor("the camera to become available again") { "available 0" in events }
      // Closed from onOpened, which this executor runs before openCamera returns: free again all the same.
      events.clear()
      cm.openCamera("0", Executor { it.run() }, object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) { camera.close() }
        override fun onDisconnected(camera: CameraDevice) {}
        override fun onError(camera: CameraDevice, e: Int) {}
      })
      waitFor("the camera closed in onOpened to become available") { events.toList() == listOf("unavailable 0", "available 0") }
    } finally {
      cm.unregisterAvailabilityCallback(callback)
    }
  }

  @Test
  fun openingTheCameraNeedsThePermission() {
    assumeTrue(mode == "fake")
    val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    shell("pm revoke ${context.packageName} ${Manifest.permission.CAMERA}")
    try {
      cm.openCamera("0", object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {}
        override fun onDisconnected(camera: CameraDevice) {}
        override fun onError(camera: CameraDevice, e: Int) {}
      }, handler)
      fail("opened without the CAMERA permission")
    } catch (e: SecurityException) {
      // as the camera service refuses it
    }
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    open(cm).close()
  }

  // Where a Flutter app's camera preview goes: an opaque ImageReader, whose images are hardware buffers, or a
  // SurfaceTexture that no view shows.
  @Test
  fun aPreviewFillsAnOpaqueReaderAndASurfaceTexture() {
    assumeTrue(mode == "fake")
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    val device = open(context.getSystemService(Context.CAMERA_SERVICE) as CameraManager)
    val reader = ImageReader.newInstance(640, 480, Formats.PRIVATE, 4, HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
    val texture = SurfaceTexture(false).apply { setDefaultBufferSize(640, 480) }
    val surface = Surface(texture)
    val colours = CopyOnWriteArrayList<Int>()
    val frames = CopyOnWriteArrayList<Long>()
    val sensor = ConcurrentHashMap.newKeySet<Long>()
    reader.setOnImageAvailableListener({ r ->
      r.acquireLatestImage()?.use { image ->
        val b = image.hardwareBuffer!!.use { Bitmap.wrapHardwareBuffer(it, null)!!.copy(Bitmap.Config.ARGB_8888, false) }
        if (colours.isEmpty()) for (i in 0 until 64) colours.addIfAbsent(b.getPixel((i % 8 * 2 + 1) * 40, (i / 8 * 2 + 1) * 30))
      }
    }, handler)
    texture.setOnFrameAvailableListener({ it.updateTexImage(); frames.add(it.timestamp) }, handler)
    var session: CameraCaptureSession? = null
    try {
      val outputs = listOf(OutputConfiguration(reader.surface), OutputConfiguration(surface))
      device.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, { handler.post(it) },
        object : CameraCaptureSession.StateCallback() {
          override fun onConfigured(s: CameraCaptureSession) { session = s }
          override fun onConfigureFailed(s: CameraCaptureSession) { fail("session configure failed") }
        }))
      waitFor("camera session") { session != null }
      val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
        addTarget(reader.surface)
        addTarget(surface)
      }.build()
      session!!.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
          sensor.add(result.get(CaptureResult.SENSOR_TIMESTAMP)!!)
        }
      }, handler)
      waitFor("the reader's frame") { colours.isNotEmpty() }
      assertTrue("the preview is one colour: $colours", colours.size > 1)
      waitFor("the SurfaceTexture's frames") { frames.size >= 3 }
      val times = frames.take(3)
      waitFor("results with the frames' times: $times, not $sensor") { sensor.containsAll(times) }
    } finally {
      session?.close()
      device.close()
      reader.setOnImageAvailableListener(null, null)
      texture.setOnFrameAvailableListener(null)
      val drained = java.util.concurrent.CountDownLatch(1)
      handler.post { drained.countDown() }
      drained.await(5, java.util.concurrent.TimeUnit.SECONDS)
      reader.close()
      surface.release()
      texture.release()
    }
  }

  @Test
  fun aRepeatingRequestFillsAnImageReaderWithChangingFrames() {
    assumeTrue(mode == "fake")
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val device = open(cm)
    val reader = ImageReader.newInstance(1280, 720, Formats.YUV_420_888, 4)
    val lumas = CopyOnWriteArrayList<Long>()
    val imageTimes = CopyOnWriteArrayList<Long>()
    var layout = ""
    var triangle = -1
    var beside = -1
    reader.setOnImageAvailableListener({ r ->
      r.acquireLatestImage()?.use { image ->
        val planes = image.planes
        layout = "${image.width}x${image.height} ${planes.size} planes, strides " +
          planes.joinToString { "${it.rowStride}/${it.pixelStride}" }
        val y = planes[0].buffer
        var sum = 0L
        for (i in 0 until y.remaining() step 97) sum += (y.get(i).toInt() and 0xff) * (i % 13 + 1)
        if (lumas.isEmpty()) {
          // Camera 0 faces back with its sensor at 90 degrees: the buffer is the scene turned 90 degrees anticlockwise,
          // so the pattern's black triangle at the top centre is at the buffer's left, halfway down.
          triangle = y.get(359 * planes[0].rowStride + 60).toInt() and 0xff
          beside = y.get(359 * planes[0].rowStride + 200).toInt() and 0xff
        }
        lumas.add(sum)
        imageTimes.add(image.timestamp)
      }
    }, handler)
    val still = ImageReader.newInstance(1920, 1080, Formats.JPEG, 2)
    var jpeg: ByteArray? = null
    still.setOnImageAvailableListener({ r ->
      r.acquireNextImage()?.use { image ->
        val b = image.planes[0].buffer
        jpeg = ByteArray(b.remaining()).also { b.get(it) }
      }
    }, handler)
    var session: CameraCaptureSession? = null
    val states = CopyOnWriteArrayList<String>()
    val outputs = listOf(OutputConfiguration(reader.surface), OutputConfiguration(still.surface))
    device.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, { handler.post(it) },
      object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(s: CameraCaptureSession) { session = s }
        override fun onConfigureFailed(s: CameraCaptureSession) {}
        override fun onActive(s: CameraCaptureSession) { states.add("active") }
        override fun onReady(s: CameraCaptureSession) { states.add("ready") }
        override fun onClosed(s: CameraCaptureSession) { states.add("closed") }
      }))
    waitFor("the session") { session != null }
    val results = ConcurrentHashMap<Long, TotalCaptureResult>()
    val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
      addTarget(reader.surface)
      set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
    }.build()
    session!!.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
      override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
        results[result.get(CaptureResult.SENSOR_TIMESTAMP)!!] = result
      }
    }, handler)
    waitFor("10 frames") { lumas.size >= 10 }
    // A still capture between the repeating frames, as an app takes a picture.
    var stillDone = false
    session!!.capture(device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
      addTarget(still.surface)
      set(CaptureRequest.JPEG_ORIENTATION, 90)
    }.build(),
      object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureSequenceCompleted(s: CameraCaptureSession, sequenceId: Int, frameNumber: Long) { stillDone = true }
      }, handler)
    waitFor("a JPEG") { jpeg != null && stillDone }
    val picture = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg!!.size)
    assertEquals("1920x1080", "${picture.width}x${picture.height}")
    // The request's JPEG_ORIENTATION as EXIF, as a camera that leaves the pixels sensor-oriented writes it.
    val exif = android.media.ExifInterface(java.io.ByteArrayInputStream(jpeg))
    assertEquals(android.media.ExifInterface.ORIENTATION_ROTATE_90, exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 0))
    session!!.stopRepeating()
    // As a device's camera: active while it has requests, ready once the last one is done, closed after that.
    waitFor("onReady after stopRepeating ($states)") { states.lastOrNull() == "ready" }
    session!!.close()
    waitFor("onClosed ($states)") { states.lastOrNull() == "closed" }
    assertEquals("active", states.first())
    device.close()
    reader.close()
    still.close()
    assertEquals("1280x720 3 planes, strides 1280/1, 1280/2, 1280/2", layout)
    assertTrue("frames change: $lumas", lumas.toSet().size > 1)
    assertTrue("the scene's top is at the buffer's left: luma $triangle there, $beside beside it", triangle < 40 && beside > 60)
    val result = results[imageTimes.first()]
    assertNotNull("a result with the image's timestamp ${imageTimes.first()}: ${results.keys}", result)
    assertEquals(CaptureResult.CONTROL_AE_STATE_CONVERGED, result!!.get(CaptureResult.CONTROL_AE_STATE))
    assertEquals(CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED, result.get(CaptureResult.CONTROL_AF_STATE))
    assertEquals(request, result.request)
    assertNotEquals(imageTimes[0], imageTimes[1])
  }

  @Test
  fun cameraXBindsAPreviewAndAnAnalysisAndGetsFrames() {
    assumeTrue(mode == "fake")
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    CameraActivity.frames.set(0)
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("apksim://camera?mode=compatible")).setClass(context, CameraActivity::class.java)
    usedCameraX = true
    ActivityScenario.launch<CameraActivity>(intent).use { scenario ->
      waitFor("ImageAnalysis frames (${CameraActivity.last})") { CameraActivity.frames.get() >= 5 }
      // ImageAnalysis' default is 640x480 where the camera lists it, as a device's does.
      assertEquals("640x480 YUV, rotation 270", CameraActivity.last)
      var colours = 0
      waitFor("a preview picture") {
        scenario.onActivity { a ->
          val b = a.previewBitmap()
          if (b != null) {
            val seen = HashSet<Int>()
            for (y in 0 until b.height step 37) for (x in 0 until b.width step 37) seen.add(b.getPixel(x, y))
            colours = seen.size
          }
        }
        colours > 4
      }
    }
  }

  /** android.hardware.Camera, the API before Camera2, sees the same two cameras, and needs the permission to open one. */
  @Suppress("DEPRECATION")
  @Test fun theOldCameraApiListsTheSameCameras() {
    assertEquals(if (mode == "fake") 2 else 0, android.hardware.Camera.getNumberOfCameras())
    if (mode != "fake") return
    val info = android.hardware.Camera.CameraInfo()
    val seen = (0..1).map { android.hardware.Camera.getCameraInfo(it, info); info.facing to info.orientation }
    assertEquals(listOf(0 to 90, 1 to 270), seen)
    shell("pm revoke ${context.packageName} ${Manifest.permission.CAMERA}")
    assertThrows(RuntimeException::class.java) { android.hardware.Camera.open(0) }
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    val camera = android.hardware.Camera.open(0)
    try {
      // One client at a time, and it only takes the sizes it lists.
      assertThrows(RuntimeException::class.java) { android.hardware.Camera.open(0) }
      val parameters = camera.parameters
      assertTrue(parameters.supportedPreviewSizes.any { it.width == 640 && it.height == 480 })
      parameters.setPreviewSize(641, 480)
      assertThrows(RuntimeException::class.java) { camera.parameters = parameters }
      assertThrows(RuntimeException::class.java) { camera.takePicture(null, null, null) }
    } finally { camera.release() }
    assertThrows(RuntimeException::class.java) { camera.parameters }
    android.hardware.Camera.open().release()
  }

  /** Its preview callbacks (asked for each time, and into the app's buffers), focus and a picture, on the opening thread's Looper. */
  @Suppress("DEPRECATION")
  @Test fun theOldCameraApiGivesFramesFocusAndAPicture() {
    assumeTrue(mode == "fake")
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    var camera: android.hardware.Camera? = null
    handler.post { camera = android.hardware.Camera.open(0) }
    waitFor("the camera") { camera != null }
    val c = camera!!
    try {
      c.parameters = c.parameters.apply { setPreviewSize(640, 480); setPictureSize(1280, 720); setRotation(90) }
      c.setPreviewTexture(SurfaceTexture(7))
      val threads = CopyOnWriteArrayList<Thread>()
      val frames = CopyOnWriteArrayList<ByteArray>()
      c.setPreviewCallback { data, _ -> threads.add(Thread.currentThread()); frames.add(data) }
      c.startPreview()
      waitFor("preview frames") { frames.size >= 4 }
      assertEquals(640 * 480 * 3 / 2, frames[0].size)
      assertFalse("every frame differs", frames[0].contentEquals(frames[3]))
      assertEquals(setOf(handler.looper.thread), threads.toSet())

      c.setPreviewCallback(null)
      val own = ByteArray(640 * 480 * 3 / 2)
      val given = CopyOnWriteArrayList<ByteArray>()
      c.addCallbackBuffer(own)
      c.setPreviewCallbackWithBuffer { data, _ -> given.add(data) }
      waitFor("a frame in the app's buffer") { given.size == 1 }
      assertTrue(given[0] === own)
      SystemClock.sleep(150)
      assertEquals("no buffer, no frame", 1, given.size)

      // YV12: the luma alike, then V and U in planes of their own.
      c.setPreviewCallbackWithBuffer(null)
      c.parameters = c.parameters.apply { previewFormat = Formats.YV12 }
      var planar: ByteArray? = null
      c.setOneShotPreviewCallback { data, _ -> planar = data }
      waitFor("a YV12 frame") { planar != null }
      assertEquals(640 * 480 * 3 / 2, planar!!.size)
      // The sweeping bar and the clock differ between the frames, nothing else does.
      val y = 640 * 480
      val same = (0 until 320 * 240).count { planar!![y + it] == own[y + 2 * it] && planar!![y + 320 * 240 + it] == own[y + 2 * it + 1] }
      assertTrue("$same of ${320 * 240} colours alike", same > 320 * 240 / 2)

      var focused: Boolean? = null
      c.autoFocus { ok, _ -> focused = ok }
      waitFor("focus") { focused == true }

      var shutter = false
      var jpeg: ByteArray? = null
      c.takePicture({ shutter = true }, null) { data, _ -> jpeg = data }
      waitFor("a picture") { jpeg != null }
      assertTrue(shutter)
      val picture = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg!!.size)
      assertEquals(1280 to 720, picture.width to picture.height)
      val exif = android.media.ExifInterface(java.io.ByteArrayInputStream(jpeg))
      assertEquals(6, exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 0))
      c.startPreview()
    } finally { c.release() }
  }

  /** The preview in a TextureView stands upright, turned as the app says, and the front camera's is a mirror. */
  @Suppress("DEPRECATION")
  @Test fun theOldCameraApiShowsItsPreview() {
    assumeTrue(mode == "fake")
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    androidx.test.core.app.ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
      lateinit var view: android.view.TextureView
      scenario.onActivity {
        view = android.view.TextureView(it)
        it.setContentView(view, android.view.ViewGroup.LayoutParams(240, 320))
      }
      waitFor("the view's SurfaceTexture") { view.isAvailable }
      for (id in 0..1) {
        val camera = android.hardware.Camera.open(id)
        try {
          camera.parameters = camera.parameters.apply { setPreviewSize(640, 480) }
          camera.setDisplayOrientation(90)
          camera.setPreviewTexture(view.surfaceTexture)
          camera.startPreview()
          // Grey bars first and blue last, a black mark at the top.
          val (grey, blue) = if (id == 0) 10 to 230 else 230 to 10
          var seen = ""
          waitFor("camera $id's preview, last $seen") {
            var picture: Bitmap? = null
            InstrumentationRegistry.getInstrumentation().runOnMainSync { picture = view.bitmap }
            val p = picture!!
            val at = listOf(p.getPixel(grey, 300), p.getPixel(blue, 300), p.getPixel(120, 16), p.getPixel(120, 304))
            seen = at.joinToString { Integer.toHexString(it) }
            fun r(c: Int) = c shr 16 and 255
            fun g(c: Int) = c shr 8 and 255
            fun b(c: Int) = c and 255
            r(at[0]) > 150 && g(at[0]) > 150 && r(at[1]) < 60 && g(at[1]) < 60 && b(at[1]) > 150 &&
              r(at[2]) + g(at[2]) + b(at[2]) < 90 && g(at[3]) > 120
          }
        } finally { camera.release() }
      }
    }
  }

  /** MediaRecorder.setCamera, which starts the preview an app stopped. */
  @Suppress("DEPRECATION")
  @Test fun theOldCameraApiRecords() {
    assumeTrue(mode == "fake")
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    val movie = java.io.File(context.cacheDir, "old-camera.mp4")
    val recorder = android.media.MediaRecorder()
    val camera = android.hardware.Camera.open(1)
    // The recorder's own preview display, where the camera has none.
    val shown = CopyOnWriteArrayList<Long>()
    val texture = SurfaceTexture(false).apply { setDefaultBufferSize(640, 480) }
    texture.setOnFrameAvailableListener({ it.updateTexImage(); shown.add(it.timestamp) }, handler)
    val display = Surface(texture)
    try {
      camera.unlock()
      recorder.setCamera(camera)
      recorder.setVideoSource(android.media.MediaRecorder.VideoSource.CAMERA)
      recorder.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4)
      recorder.setVideoEncoder(android.media.MediaRecorder.VideoEncoder.H264)
      recorder.setVideoSize(640, 480)
      recorder.setOutputFile(movie.path)
      recorder.setPreviewDisplay(display)
      recorder.prepare()
      recorder.start()
      Thread.sleep(700)
      assertTrue("${shown.size} pictures in the recorder's preview", shown.size > 5)
      recorder.stop()
      camera.reconnect()
      var frame = false
      camera.setOneShotPreviewCallback { _, _ -> frame = true }
      waitFor("the preview goes on") { frame }
      // Sound alone afterwards, by the same recorder, with the camera still open.
      recorder.reset()
      recorder.setAudioSource(android.media.MediaRecorder.AudioSource.MIC)
      recorder.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4)
      recorder.setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC)
      recorder.setOutputFile(java.io.File(context.cacheDir, "old-camera.m4a").path)
      recorder.prepare()
      recorder.start()
      Thread.sleep(200)
      recorder.stop()
    } finally {
      recorder.release()
      camera.release()
      display.release()
      texture.release()
    }
    val reader = android.media.MediaExtractor()
    try {
      reader.setDataSource(movie.path)
      assertEquals(640, reader.getTrackFormat(0).getInteger(android.media.MediaFormat.KEY_WIDTH))
      reader.selectTrack(0)
      var samples = 1
      while (reader.advance()) samples++
      assertTrue("$samples pictures", samples > 5)
    } finally { reader.release() }
  }

  /**
   * Issue 414: a Preview bound to exactly 1440x1080 with no fallback. With 16:9 sizes alone CameraX had no candidate
   * size and bindToLifecycle threw before any openCamera.
   */
  @Test
  fun cameraXBindsAPreviewThatRequiresAFourByThreeSize() {
    assumeTrue(mode == "fake")
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    CameraActivity.previewSize = ""
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("apksim://camera?mode=compatible&size=1440x1080"))
      .setClass(context, CameraActivity::class.java)
    usedCameraX = true
    ActivityScenario.launch<CameraActivity>(intent).use { scenario ->
      waitFor("the Preview's resolution") { CameraActivity.previewSize.isNotEmpty() }
      assertEquals("1440x1080", CameraActivity.previewSize)
      var colours = 0
      waitFor("a preview picture") {
        scenario.onActivity { a ->
          val b = a.previewBitmap()
          if (b != null) {
            val seen = HashSet<Int>()
            for (y in 0 until b.height step 37) for (x in 0 until b.width step 37) seen.add(b.getPixel(x, y))
            colours = seen.size
          }
        }
        colours > 4
      }
    }
  }

  /** The same for frames: an ImageAnalysis that requires 1440x1080 gets images of that size. */
  @Test
  fun cameraXAnalysesFramesAtARequiredFourByThreeSize() {
    assumeTrue(mode == "fake")
    shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
    CameraActivity.frames.set(0)
    CameraActivity.last = ""
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("apksim://camera?mode=compatible&analysis=1440x1080"))
      .setClass(context, CameraActivity::class.java)
    usedCameraX = true
    ActivityScenario.launch<CameraActivity>(intent).use {
      waitFor("ImageAnalysis frames (${CameraActivity.last})") { CameraActivity.frames.get() >= 5 }
      assertEquals("1440x1080 YUV, rotation 270", CameraActivity.last)
    }
  }
}
