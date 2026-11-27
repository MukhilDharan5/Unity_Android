package org.unityconnect.companion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.*
import android.hardware.camera2.*
import android.media.*
import android.os.*
import android.view.OrientationEventListener
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

internal interface InputCapture : Closeable { fun start() }

/** Fixed mono packets from the physical microphone, independent of media capture. */
internal class MicrophoneInputCapture(context: Context, private val emit: (ByteArray) -> Unit, private val fail: (String) -> Unit) : InputCapture {
 private val appContext = context.applicationContext
 private val closed = AtomicBoolean(false)
 private var input: AudioRecord? = null
 private var reader: Thread? = null
 @Synchronized override fun start() {
  check(!closed.get())
  if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) throw SecurityException("Phone microphone permission ended")
  val minimum = AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
  check(minimum > 0) { "Phone microphone format unavailable" }
  val recorder = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
   .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()).setBufferSizeInBytes(maxOf(minimum, 960 * 4)).build()
  input = recorder
  check(recorder.state == AudioRecord.STATE_INITIALIZED) { "Phone microphone unavailable" }
  recorder.startRecording()
  check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Phone microphone could not start" }
  reader = Thread({
   try {
    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
    while (!closed.get()) {
     val bytes = ByteArray(960); var offset = 0
     while (offset < bytes.size && !closed.get()) {
      val n = recorder.read(bytes, offset, bytes.size - offset, AudioRecord.READ_BLOCKING)
      check(n > 0 && n <= bytes.size - offset) { "Phone microphone capture failed ($n)" }; offset += n
     }
     if (!closed.get()) emit(bytes)
    }
   } catch (e: Exception) { if (!closed.get()) fail(e.message ?: "Phone microphone stopped") }
  }, "unity-microphone-capture").apply { start() }
 }
 @Synchronized override fun close() {
  if (!closed.compareAndSet(false, true)) return
  reader?.interrupt(); runCatching { input?.stop() }; runCatching { input?.release() }; input = null
 }
}

/** Pack Camera2 planes with independent row/pixel strides, including shared UV buffers. */
internal fun cameraNv21(width: Int, height: Int, planes: List<Triple<ByteBuffer, Int, Int>>): ByteArray {
 require(width > 0 && height > 0 && width % 2 == 0 && height % 2 == 0 && width.toLong() * height <= 921600 && planes.size == 3)
 val packed = ByteArray(width * height * 3 / 2)
 for (plane in 0..2) {
  val (buffer, rowStride, pixelStride) = planes[plane]
  val w = if (plane == 0) width else width / 2; val h = if (plane == 0) height else height / 2
  require(rowStride >= (w - 1) * pixelStride + 1 && pixelStride > 0)
  val base = buffer.position()
  require(base.toLong() + (h - 1L) * rowStride + (w - 1L) * pixelStride < buffer.limit()) { "Truncated camera plane" }
  for (row in 0 until h) for (col in 0 until w) {
   val index = if (plane == 0) row * width + col else width * height + (row * w + col) * 2 + if (plane == 2) 0 else 1
   packed[index] = buffer.get(base + row * rowStride + col * pixelStride)
  }
 }
 return packed
}

/** One latest 640x480 image. Pixels are neither saved nor sent to control queues. */
internal class CameraInputCapture(context: Context, private val facing: String,
 private val emit: (ByteArray) -> Unit, private val fail: (String) -> Unit) : InputCapture {
 private val appContext = context.applicationContext
 private val closed = AtomicBoolean(false)
 private val thread = HandlerThread("unity-camera-capture")
 private var camera: CameraDevice? = null
 private var session: CameraCaptureSession? = null
 private var images: ImageReader? = null
 private var lastFrame = 0L
 @Volatile private var deviceOrientation = 0
 private val orientation = object : OrientationEventListener(appContext) {
  override fun onOrientationChanged(angle: Int) { if (angle != ORIENTATION_UNKNOWN) deviceOrientation = ((angle + 45) / 90 * 90) % 360 }
 }
 @Synchronized override fun start() {
  check(!closed.get()); thread.start(); val handler = Handler(thread.looper)
  if (appContext.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) throw SecurityException("Phone camera permission ended")
  val manager = appContext.getSystemService(CameraManager::class.java)
  val lens = if (facing == "front") CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
  val cameraId = manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == lens }
   ?: error("This phone has no $facing camera")
  val characteristics = manager.getCameraCharacteristics(cameraId)
  val sizes = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
  val size = sizes.filter { it.width % 2 == 0 && it.height % 2 == 0 && maxOf(it.width, it.height) <= 1280 && it.width.toLong() * it.height <= 921600 }
   .minByOrNull { kotlin.math.abs(it.width.toLong() * it.height - 640L * 480) } ?: error("Phone camera has no compatible capture size")
  orientation.enable()
  val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2); images = reader
  reader.setOnImageAvailableListener({ source ->
   try {
    source.acquireLatestImage()?.use { image ->
     val now = SystemClock.elapsedRealtime()
     if (closed.get() || now - lastFrame < 66) return@use
     lastFrame = now
     val nv21 = cameraNv21(image.width, image.height, image.planes.map { Triple(it.buffer, it.rowStride, it.pixelStride) })
     val output = ByteArrayOutputStream()
     check(YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null).compressToJpeg(Rect(0, 0, image.width, image.height), 75, output))
     var bytes = output.toByteArray()
     val sensor = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
     val rotation = (sensor + (if (facing == "front") -deviceOrientation else deviceOrientation) + 360) % 360
     if (rotation != 0) {
      val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
      try {
       val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
       try { output.reset(); check(upright.compress(Bitmap.CompressFormat.JPEG, 75, output)); bytes = output.toByteArray() }
       finally { if (upright !== bitmap) upright.recycle() }
      } finally { bitmap.recycle() }
     }
     check(bytes.size in 4..262144) { "Phone camera image exceeds stream limit" }
     if (!closed.get()) emit(bytes)
    }
   } catch (e: Exception) { if (!closed.get()) fail(e.message ?: "Phone camera frame failed") }
  }, handler)
  manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
   override fun onOpened(device: CameraDevice) {
    synchronized(this@CameraInputCapture) { if (closed.get()) { device.close(); return }; camera = device }
    try {
     device.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
      override fun onConfigured(configured: CameraCaptureSession) {
       synchronized(this@CameraInputCapture) { if (closed.get()) { configured.close(); return }; session = configured }
       try {
        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
         addTarget(reader.surface); set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
         val ranges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
         ranges.filter { it.lower <= 15 && it.upper >= 15 }.minByOrNull { it.upper }?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        }.build()
        configured.setRepeatingRequest(request, null, handler)
       } catch (e: Exception) { if (!closed.get()) fail(e.message ?: "Phone camera capture failed") }
      }
      override fun onConfigureFailed(configured: CameraCaptureSession) { configured.close(); if (!closed.get()) fail("Phone camera capture unavailable") }
     }, handler)
    } catch (e: Exception) { if (!closed.get()) fail(e.message ?: "Phone camera setup failed") }
   }
   override fun onDisconnected(device: CameraDevice) { device.close(); if (!closed.get()) fail("Phone camera disconnected") }
   override fun onError(device: CameraDevice, error: Int) { device.close(); if (!closed.get()) fail("Phone camera unavailable ($error); close other camera apps") }
  }, handler)
 }
 @Synchronized override fun close() {
  if (!closed.compareAndSet(false, true)) return
  orientation.disable()
  runCatching { session?.stopRepeating() }; runCatching { session?.close() }; session = null
  runCatching { camera?.close() }; camera = null
  runCatching { images?.close() }; images = null; thread.quitSafely()
 }
}
