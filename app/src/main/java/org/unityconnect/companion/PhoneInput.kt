package org.unityconnect.companion

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.Context
import android.net.Uri
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.*
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class InputRequest(val id: String, val token: String, val facing: String) {
 companion object {
  fun parse(data: JSONObject): InputRequest {
   val id = data.getString("request_id"); val token = data.getString("token")
   require(Protocol.validId(id) && token.matches(Regex("[0-9a-f]{64}")) && data.getInt("version") == 1) { "Invalid phone input session" }
   require(data.getInt("rate") == 48000 && data.getInt("channels") == 1 && data.getInt("frames") == 480 && data.getString("format") == "s16le") { "Unsupported microphone format" }
   val facing = data.getString("facing"); require(facing in listOf("front", "back"))
   require(data.keys().asSequence().all { it in listOf("request_id", "token", "version", "rate", "channels", "frames", "format", "facing") })
   return InputRequest(id, token, facing)
  }
 }
}

/** Sensor consent belongs to one pinned computer, independently for camera and mic. */
internal class PhoneInputTrust(context: Context) {
 private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
 private fun key(kind: String): String { require(kind in setOf("camera", "microphone")); return "phone_input.trusted.$kind" }
 fun allowed(kind: String, pin: String) = pin.matches(Regex("[0-9a-f]{64}")) && pin in prefs.getStringSet(key(kind), emptySet()).orEmpty()
 fun set(kind: String, pin: String, allowed: Boolean) {
  require(pin.matches(Regex("[0-9a-f]{64}")))
  val pins = prefs.getStringSet(key(kind), emptySet()).orEmpty().toMutableSet()
  if (allowed) { require(pins.size < 8 || pin in pins); pins.add(pin) } else pins.remove(pin)
  check(prefs.edit().putStringSet(key(kind), pins).commit())
 }
 fun forget(pin: String) { for (kind in listOf("camera", "microphone")) if (allowed(kind, pin)) set(kind, pin, false) }
}

/** Separate switches, computer-scoped approval, stream and foreground service for each sensor. */
class PhoneInput(service: CompanionService, id: String) : Module(service, id) {
 private val main = Handler(Looper.getMainLooper())
 @Volatile private var current: Session? = null
 @Volatile var lastError = ""
  private set
 val permission get() = if (id == "camera") Manifest.permission.CAMERA else Manifest.permission.RECORD_AUDIO
 private val notificationId get() = if (id == "camera") 741 else 742
 internal val serviceClass: Class<out Service> get() = if (id == "camera") PhoneCameraService::class.java else PhoneMicrophoneService::class.java
 fun active() = current?.started == true
 fun pendingId() = current?.takeIf { !it.started }?.request?.id
 internal fun matches(requestId: String) = current?.request?.id == requestId
 override fun capability(): JSONObject {
  if (!enabled()) return status()
  val hardware = if (id == "camera") PackageManager.FEATURE_CAMERA_ANY else PackageManager.FEATURE_MICROPHONE
  if (!service.packageManager.hasSystemFeature(hardware)) return cap(id, "unsupported", "This phone has no $id")
  return if (granted(permission)) status() else cap(id, "user_action_required", "Approve $id access on this phone before sharing")
 }
 @Synchronized override fun command(action: String, data: JSONObject): JSONObject? {
  if (action == "stop") {
   val requestId = data.optString("request_id")
   if (requestId.isBlank() || matches(requestId)) stop()
   return JSONObject().put("state", "stopped")
  }
  require(action == "start"); check(enabled()) { "Enable Phone $id in Media" }
  check(current == null) { "Stop the current phone $id first" }
  val request = InputRequest.parse(data)
  val endpoint = service.connection.streamEndpoint(request.id, id)
  check(!endpoint.bluetooth) { "Connect Wi-Fi / LAN for phone $id" }
  val pin = checkNotNull(service.connection.commandComputerPin(request.id)) { "Requesting computer disconnected" }
  val session = Session(request, endpoint, pin); current = session; lastError = ""
  main.postDelayed(session.expired, 115000)
  if (PhoneInputTrust(service).allowed(id, pin) && granted(permission)) {
   session.remembered = true
   main.post { startRemembered(session) }
  } else notifyApproval(session)
  service.uiChanged()
  return null
 }
 private fun notifyApproval(session: Session) {
  if (current !== session || session.closed.get()) return
  val request = session.request
  val approve = PendingIntent.getActivity(service, notificationId,
   Intent(service, PhoneInputConsentActivity::class.java).putExtra("feature", id).putExtra("request_id", request.id),
   PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  service.getSystemService(NotificationManager::class.java).notify(notificationId,
   Notification.Builder(service, "unity.actions").setSmallIcon(R.drawable.ic_computer)
    .setContentTitle(if (session.remembered) "Start phone $id sharing" else "Use phone $id on computer?")
    .setContentText(if (session.remembered) "Open Unity to start. Start Shizuku for automatic sharing while Unity is closed." else "Tap to approve this session on your phone.")
    .setContentIntent(approve).setAutoCancel(true).build())
 }
 private fun startRemembered(session: Session) {
  if (current !== session || session.closed.get()) return
  if (!enabled() || !granted(permission) || !PhoneInputTrust(service).allowed(id, session.computerPin) || !service.connection.commandLive(session.request.id)) {
   stop(session.request.id, "Phone $id permission or connection ended"); return
  }
  val intent = Intent(service, serviceClass).setData(Uri.parse("unity-input://$id/${session.request.id}"))
   .putExtra("request_id", session.request.id)
  if (service.features.privileged.available()) {
   Thread({
    try {
     check(current === session && !session.closed.get() && PhoneInputTrust(service).allowed(id, session.computerPin)) { "Phone input request expired" }
     service.features.privileged.access().startPhoneInput(id, session.request.id)
    } catch (e: Exception) { main.post { if (current === session) notifyApproval(session) } }
   }, "unity-$id-start").start()
  } else {
   try { service.startForegroundService(intent) }
   catch (e: Exception) { notifyApproval(session) }
  }
 }
 internal fun remember(requestId: String) {
  val session = checkNotNull(current?.takeIf { it.request.id == requestId }) { "Phone input request expired" }
  check(service.connection.commandLive(requestId)) { "Requesting computer disconnected" }
  PhoneInputTrust(service).set(id, session.computerPin, true)
  session.remembered = true
 }
 internal fun remembered(requestId: String) = current?.takeIf { it.request.id == requestId }?.let { PhoneInputTrust(service).allowed(id, it.computerPin) } == true
 internal fun authorizeOnce(requestId: String) {
  val session = checkNotNull(current?.takeIf { it.request.id == requestId && !it.started }) { "Phone input request expired" }
  check(enabled() && granted(permission) && service.connection.commandLive(requestId)) { "Phone input permission or connection ended" }
  session.approved = true
 }
 internal fun authorized(requestId: String) = current?.takeIf { it.request.id == requestId && !it.started }?.let {
  enabled() && granted(permission) && service.connection.commandLive(requestId) &&
   (it.approved || it.remembered && PhoneInputTrust(service).allowed(id, it.computerPin))
 } == true
 internal fun launch(requestId: String) {
  val session = synchronized(this) {
   check(authorized(requestId)) { "Phone input permission or local approval ended" }
   checkNotNull(current?.takeIf { it.request.id == requestId && !it.started }) { "Phone input request expired" }
    .also { it.started = true; main.removeCallbacks(it.expired) }
  }
  session.start(); service.uiChanged()
 }
 fun settingsChanged() {
  val session = current
  if (!enabled() || active() && !granted(permission) || session?.remembered == true && !PhoneInputTrust(service).allowed(id, session.computerPin))
   stop(error = "Phone $id permission was disabled")
 }
 fun stop(requestId: String? = null, error: String = "") {
  val session = synchronized(this) {
   current?.takeIf { requestId == null || it.request.id == requestId }?.also { current = null; lastError = error.take(180) }
  } ?: return
  session.close()
  // The captured original channel reports failures even after startup completed.
  runCatching { session.report(error) }
  service.getSystemService(NotificationManager::class.java).cancel(notificationId)
  service.stopService(Intent(service, serviceClass)); service.uiChanged()
 }
 private inner class Session(val request: InputRequest, val endpoint: TlsEndpoint, val computerPin: String) : Closeable {
  val report = service.connection.streamFailureReporter(request.id)
  val expired = Runnable { stop(request.id, "Phone $id approval timed out") }
  val closed = AtomicBoolean(false)
  @Volatile var approved = false
  @Volatile var remembered = false
  @Volatile var started = false
  private val resources = mutableListOf<Closeable>()
  private val queue = ArrayBlockingQueue<ByteArray>(if (id == "camera") 1 else 3)
  private var sender: Thread? = null
  @Synchronized fun hold(resource: Closeable) {
   if (closed.get()) { resource.close(); error("Phone $id sharing ended") }
   resources.add(resource)
  }
  fun start() {
   sender = Thread({
    try {
     val tls = endpoint.open(if (id == "camera") StreamKind.SCREEN else StreamKind.AUDIO, 15000) { hold(it) }; hold(tls)
     val output = DataOutputStream(tls.outputStream)
     Protocol.write(output, JSONObject().put("type", "input_hello").put("version", 1).put("device_id", service.credentials.id).put("feature", id).put("token", request.token))
     check(Protocol.read(DataInputStream(tls.inputStream)).getString("type") == "ready") { "Laptop $id device unavailable" }
     val emit: (ByteArray) -> Unit = { bytes -> while (!closed.get() && !queue.offer(bytes)) queue.poll(); Unit }
     val fail: (String) -> Unit = { error -> main.post { stop(request.id, error) }; Unit }
     val source = if (id == "camera") CameraInputCapture(service, request.facing, emit, fail) else MicrophoneInputCapture(service, emit, fail)
     hold(source)
     source.start()
     var sequence = 0L
     var acknowledged = false
     while (!closed.get()) {
      val bytes = queue.poll(5, TimeUnit.SECONDS) ?: error("Phone $id capture stalled")
      val stalled = Runnable { stop(request.id, "Phone $id connection stalled") }
      main.postDelayed(stalled, 2000)
      try {
       if (id == "camera") output.writeInt(bytes.size) else output.writeLong(sequence++)
       output.write(bytes); output.flush()
      } finally { main.removeCallbacks(stalled) }
      if (!acknowledged) {
       acknowledged = true
       service.result(request.id, true, JSONObject().put("state", "sending"))
      }
     }
    } catch (e: Exception) { if (!closed.get()) main.post { stop(request.id, e.message ?: "Phone $id capture failed") } }
   }, "unity-phone-$id").apply { start() }
  }
  @Synchronized override fun close() {
   if (!closed.compareAndSet(false, true)) return
   main.removeCallbacks(expired); sender?.interrupt()
   resources.asReversed().forEach { runCatching { it.close() } }; resources.clear(); queue.clear()
  }
 }
}

/** Start from a visible activity so Android's while-in-use checks apply. */
class PhoneInputConsentActivity : Activity() {
 private val kind get() = intent.getStringExtra("feature").orEmpty()
 private val request get() = intent.getStringExtra("request_id").orEmpty()
 private fun module() = CompanionService.instance?.features?.let { if (kind == "camera") it.camera else if (kind == "microphone") it.microphone else null }
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  visible = java.lang.ref.WeakReference(this)
  val module = module()
  if (module?.pendingId() != request) { finish(); return }
  if (module.remembered(request) && checkSelfPermission(module.permission) == PackageManager.PERMISSION_GRANTED) { begin(); return }
  val remember = android.widget.CheckBox(this).apply { text = "Allow this computer to start this $kind without asking again"; setPadding(32, 16, 32, 16) }
  AlertDialog.Builder(this).setTitle("Share phone $kind?")
   .setMessage("Your paired computer will receive this phone’s $kind as a selectable device for other apps. Sharing continues when you leave Unity. Stop it from the sharing notification.")
   .setView(remember)
   .setNegativeButton("Cancel") { _, _ -> module.stop(request, "Phone $kind sharing declined"); finish() }
   .setOnCancelListener { module.stop(request, "Phone $kind sharing declined"); finish() }
   .setPositiveButton("Share") { _, _ ->
    if (remember.isChecked) module.remember(request)
    if (checkSelfPermission(module.permission) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(module.permission), 91)
    else begin()
   }.show()
 }
 override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
  super.onRequestPermissionsResult(requestCode, permissions, grantResults)
  if (requestCode == 91 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) begin()
  else { module()?.stop(request, "Phone $kind permission denied"); finish() }
 }
 private fun begin() {
  val module = module()
  try {
   check(module?.pendingId() == request) { "Phone input request expired" }
   module.authorizeOnce(request)
   startForegroundService(Intent(this, module.serviceClass).putExtra("request_id", request))
   // Android checks while-in-use permission when the service actually enters
   // the foreground. Keep this activity visible until that acknowledgment.
   Handler(Looper.getMainLooper()).postDelayed({
    if (!isFinishing && module.pendingId() == request) { module.stop(request, "Phone input service did not start"); finish() }
   }, 5000)
  } catch (e: Exception) { module?.stop(request, e.message ?: "Cannot start phone $kind"); finish() }
 }
 override fun onDestroy() {
  if (visible?.get() === this) visible = null
  if (isFinishing && module()?.pendingId() == request) module()?.stop(request, "Phone input approval closed")
  super.onDestroy()
 }
 companion object {
  private var visible: java.lang.ref.WeakReference<PhoneInputConsentActivity>? = null
  internal fun started(requestId: String) { visible?.get()?.takeIf { it.request == requestId }?.finish() }
 }
}

abstract class PhoneInputService(private val kind: String) : Service() {
 private var requestId: String? = null
 private fun module() = CompanionService.instance?.features?.let { if (kind == "camera") it.camera else it.microphone }
 override fun onBind(intent: Intent?) = null
 override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
  val module = module(); val request = intent?.getStringExtra("request_id")
  if (intent?.action == "stop") { module?.stop(); stopSelf(); return START_NOT_STICKY }
  if (request == null || module?.pendingId() != request || !module.authorized(request)) { stopSelf(); return START_NOT_STICKY }
  requestId = request
  try {
   val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
   val notification = Notification.Builder(this, "unity.actions").setSmallIcon(R.drawable.ic_computer)
    .setContentTitle("Sharing phone $kind").setContentText("Available to apps on your paired computer")
    .setOngoing(true).addAction(Notification.Action.Builder(null, "Stop sharing", stop).build()).build()
   val type = if (Build.VERSION.SDK_INT < 30) 0 else if (kind == "camera") ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
   startForeground(if (kind == "camera") 743 else 744, notification, type)
   module.launch(request)
   PhoneInputConsentActivity.started(request)
  } catch (e: Exception) { module.stop(request, e.message ?: "Cannot start phone $kind"); stopSelf() }
  return START_NOT_STICKY
 }
 override fun onDestroy() { requestId?.let { module()?.stop(it) }; super.onDestroy() }
}
class PhoneCameraService : PhoneInputService("camera")
class PhoneMicrophoneService : PhoneInputService("microphone")
