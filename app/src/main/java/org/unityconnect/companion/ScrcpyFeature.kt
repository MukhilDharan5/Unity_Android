package org.unityconnect.companion

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.*
import org.json.JSONObject
import java.io.Closeable
import java.io.DataOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

internal data class ScrcpyRequest(val id: String, val token: String, val scid: String, val control: Boolean, val app: String? = null,
 val desktop: Boolean = false, val resizable: Boolean = false, val desktopMode: String = "android") {
 companion object {
  fun parse(data: JSONObject): ScrcpyRequest {
   val id = data.getString("request_id"); val token = data.getString("token"); val scid = data.getString("scid")
   require(Protocol.validId(id) && token.matches(Regex("[0-9a-f]{64}")) && scid.matches(Regex("[0-7][0-9a-f]{7}")))
   require(data.getString("version") == ScrcpyFeature.VERSION && data.get("control") is Boolean) { "Update both Unity apps to the same scrcpy version" }
   require(data.keys().asSequence().all { it in listOf("request_id", "token", "scid", "version", "control", "app", "screen_off", "desktop", "resizable", "desktop_mode") })
   val app = if (data.has("app")) data.get("app").let { require(it is String && validAppPackage(it)); it } else null
   for (field in listOf("screen_off", "desktop", "resizable")) if (data.has(field)) require(data.get(field) is Boolean)
   val desktop = data.optBoolean("desktop"); val resizable = data.optBoolean("resizable")
   require(!desktop || app == null)
   require(!resizable || app != null || desktop)
   val mode = if (data.has("desktop_mode")) data.get("desktop_mode").let { require(desktop && it is String && it in setOf("android", "samsung_dex")); it } else "android"
   require((app == null && !desktop && !data.optBoolean("screen_off")) || data.getBoolean("control"))
   return ScrcpyRequest(id, token, scid, data.getBoolean("control"), app, desktop, resizable, mode)
  }
 }
}

/** Upstream accepts one video socket and, when requested, one control socket. */
internal fun connectScrcpyChannels(control: Boolean, connect: (Int) -> Unit) {
 for (channel in 0 until (if (control) 2 else 1)) connect(channel)
}

internal fun validateScrcpySessions(existing: List<ScrcpyRequest>, request: ScrcpyRequest) {
 check(existing.none { it.scid == request.scid || it.id == request.id }) { "Duplicate scrcpy session" }
 if (existing.isEmpty()) return
 check(request.app != null && existing.all { it.app != null }) { "Stop screen sharing or the desktop before opening app windows" }
 check(existing.none { it.app == request.app }) { "This phone app is already open" }
}

class ScrcpyFeature(service: CompanionService) : Module(service, "scrcpy") {
 private val main = Handler(Looper.getMainLooper())
 private val sessions = java.util.concurrent.ConcurrentHashMap<String, Session>()
 fun active() = sessions.isNotEmpty()
 internal fun desktopSession(scid: String, displayId: Int) = displayId > 0 && sessions.values.any { it.request.desktop && it.request.scid == scid }
 internal fun launchDesktopApp(scid: String, displayId: Int, packageName: String): JSONObject {
  check(desktopSession(scid, displayId) && enabled()) { "This desktop session has ended" }
  service.features.apps.requireApp(packageName)
  val session = checkNotNull(sessions.values.firstOrNull { it.request.scid == scid })
  return JSONObject(session.access.access().launchDesktopApp(scid, packageName))
 }
 override fun capability() = status(service.features.privileged.available(), "Start Shizuku and allow Unity for scrcpy screen sharing without a capture prompt")
 fun settingsChanged() {
  for (session in sessions.values) {
   if (!enabled() || !service.features.privileged.available() ||
    (session.request.app != null || session.request.desktop) && service.features.apps.capability().optString("status") != "available")
    stopSession(session.request.id, "scrcpy, Phone apps or Shizuku access was disabled")
  }
 }
 override fun command(action: String, data: JSONObject): JSONObject? {
  if (action == "stop") {
   if (data.has("session_id")) stopSession(data.getString("session_id")) else stop()
   return JSONObject().put("state", "stopped")
  }
  require(action == "start"); check(enabled() && service.features.privileged.available()) { "Enable scrcpy screen sharing and allow Unity in Shizuku" }
  val request = ScrcpyRequest.parse(data)
  if (request.app != null || request.desktop) {
   if (request.app != null) service.features.apps.requireApp(request.app)
   check(service.features.apps.capability().optString("status") == "available") { "Enable Phone apps on the phone" }
   if (request.desktopMode == "samsung_dex") check(SamsungDesktop.component(service.packageManager) != null) { "Samsung DeX's secondary launcher is not installed or enabled on this phone. Android desktop remains available." }
   check(!service.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
    "Unlock the phone first. Enable Wake and unlock phone and save its PIN/password in Unity on the laptop for automatic unlock."
   }
  }
  val session = synchronized(this) {
   validateScrcpySessions(sessions.values.map { it.request }, request)
   Session(request, service.connection.streamEndpoint(request.id, "scrcpy")).also { sessions[request.id] = it }
  }
  notifySharing(); service.refreshForeground(); service.uiChanged()
  session.start()
  return null
 }
 private fun notifySharing() {
  val active = sessions.values.map { it.request }
  val manager = service.getSystemService(NotificationManager::class.java)
  if (active.isEmpty()) { manager.cancel(738); return }
  val request = active.first()
  val stop = PendingIntent.getService(service, 738, Intent(service, CompanionService::class.java).setAction("stop_scrcpy"), PendingIntent.FLAG_IMMUTABLE)
  manager.notify(738, Notification.Builder(service, "unity.actions")
   .setSmallIcon(R.drawable.ic_computer).setContentTitle(if (active.size > 1) "${active.size} phone app windows open on your computer" else if (request.desktop) "Phone desktop open on your computer" else if (request.app != null) "Phone app open on your computer" else "Sharing phone screen with scrcpy")
   .setContentText(if (active.size > 1) "Separate app windows · Stop sharing to close all" else if (request.desktop) "Separate resizable desktop · Stop sharing to close" else if (request.app != null) "${request.app} · Separate virtual display" else if (request.control) "Your paired computer can view and control this phone" else "Your paired computer can view this phone")
   .addAction(Notification.Action.Builder(null, "Stop sharing", stop).build()).setOngoing(true).build())
 }
 fun stop(error: String = "") { for (id in sessions.keys.toList()) stopSession(id, error) }
 private fun stopSession(id: String, error: String = "") {
  val session = synchronized(this) { sessions.remove(id) } ?: return
  session.close()
  runCatching { service.result(id, error.isEmpty(), JSONObject().put("state", "stopped"), error) }
  notifySharing(); service.refreshForeground(); service.uiChanged()
 }
 private inner class Session(val request: ScrcpyRequest, val endpoint: TlsEndpoint) {
  val running = AtomicBoolean(true)
  val access = ShizukuScrcpy(service, changed = {}, stopped = { stopSession(request.id, it) }, process = "viewer_${request.scid}")
  private val resources = mutableListOf<Closeable>()
  private val ownerToken = Binder()
  private val health = object : Runnable {
   override fun run() {
    if (!running.get() || sessions[request.id] !== this@Session) return
    try {
     check(enabled() && service.connection.ready && access.available())
     access.connected()?.heartbeat(request.scid) ?: error("Shizuku service stopped")
     main.postDelayed(this, 2000)
    } catch (_: Exception) { stopSession(request.id, "scrcpy connection or Shizuku permission ended") }
   }
  }
  @Synchronized private fun hold(resource: Closeable) {
   if (!running.get()) { resource.close(); error("scrcpy session cancelled") }
   resources.add(resource)
  }
  fun start() { Thread({
   try {
    val remote = access.access()
    check(running.get() && sessions[request.id] === this)
    val pipe = ParcelFileDescriptor.createPipe()
    // Only the bundled, hashed server (with the documented desktop backport) crosses this boundary.
    Thread({ runCatching { ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
     service.assets.open("scrcpy/server.jar").use { it.copyTo(output) }
    } } }, "unity-scrcpy-server-copy").start()
    try {
     if (request.desktop && request.desktopMode == "samsung_dex") remote.startDesktop(pipe[0], request.scid, request.desktopMode, ownerToken)
     else if (request.desktop || request.resizable) remote.startDisplay(pipe[0], request.scid, request.desktop, ownerToken)
     else if (request.app != null) remote.startVirtual(pipe[0], request.scid, ownerToken)
     else remote.start(pipe[0], request.scid, request.control, ownerToken)
    } finally { pipe[0].close() }
    if (!running.get() || sessions[request.id] !== this) { remote.stop(request.scid); return@Thread }
    main.post(health)
    connectScrcpyChannels(request.control) { channel ->
     var fd: ParcelFileDescriptor? = null
     val deadline = SystemClock.elapsedRealtime() + 8000
     while (running.get() && fd == null && SystemClock.elapsedRealtime() < deadline) {
      fd = runCatching { remote.openChannel(request.scid) }.getOrNull()
      if (fd == null) Thread.sleep(100)
     }
     val local = checkNotNull(fd) { "scrcpy server did not open its socket" }; hold(local)
     val tls = endpoint.open(StreamKind.SCREEN, 86400000) { hold(it) }; hold(tls)
     Protocol.write(DataOutputStream(tls.outputStream), JSONObject().put("type", "scrcpy_hello").put("version", 1)
      .put("device_id", service.credentials.id).put("token", request.token).put("channel", channel))
     relay(FileInputStream(local.fileDescriptor), tls.outputStream)
     relay(tls.inputStream, FileOutputStream(local.fileDescriptor))
    }
    if (request.desktop && running.get()) remote.openDesktop(request.scid)
   } catch (error: Exception) {
    android.util.Log.e("UnityScrcpy", "scrcpy startup failed", error)
    if (running.get() && sessions[request.id] === this) stopSession(request.id, error.message ?: "scrcpy startup failed")
   }
  }, "unity-scrcpy-start").start() }
  private fun relay(input: java.io.InputStream, output: java.io.OutputStream) { Thread({
   try {
    val bytes = ByteArray(16384)
    while (running.get()) {
     val n = input.read(bytes); if (n < 0) break
     val stalled = Runnable { if (running.get() && sessions[request.id] === this) stopSession(request.id, "scrcpy stream stalled") }
     main.postDelayed(stalled, 5000)
     try { output.write(bytes, 0, n); output.flush() } finally { main.removeCallbacks(stalled) }
    }
   } catch (_: Exception) { /* Closing either stream releases both scrcpy channels. */ }
   finally { if (running.get() && sessions[request.id] === this) stopSession(request.id) }
  }, "unity-scrcpy-relay").start() }
  @Synchronized fun close() {
   if (!running.compareAndSet(true, false)) return
   main.removeCallbacks(health)
   resources.forEach { runCatching { it.close() } }; resources.clear()
   Thread({ try { runCatching { access.connected()?.stop(request.scid) } } finally { main.post { access.close() } } }, "unity-scrcpy-stop").start()
  }
 }
 companion object {
  const val VERSION = "5.0.1"
  const val SERVER_SHA256 = "bd5bddb41d7519374d63530e23a7bf428edd76fd7a0ac9bc4670524babcc181e"
 }
}

class PhoneUnlock internal constructor(service: CompanionService,
 private val authorized: () -> Boolean = { service.features.privileged.available() },
 private val dismiss: () -> Unit = { service.features.privileged.access().wakeAndDismiss() },
 private val enterCredential: (String) -> Unit = { credential ->
  val pipe = ParcelFileDescriptor.createPipe()
  Thread({ runCatching { ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
   service.assets.open("scrcpy/server.jar").use { it.copyTo(output) }
  } } }, "unity-unlock-server-copy").start()
  try { service.features.privileged.access().unlockWithCredential(pipe[0], credential) } finally { pipe[0].close() }
 }) : Module(service, "unlock") {
 override fun capability() = status(authorized(), "Start Shizuku and allow Unity to wake this phone and request keyguard dismissal")
 override fun command(action: String, data: JSONObject): JSONObject {
  require(action == "unlock" && data.keys().asSequence().all { it == "credential" })
  val credential = if (data.has("credential")) data.get("credential").let { require(it is String && validUnlockCredential(it)) { "Invalid unlock credential" }; it } else null
  check(enabled() && authorized()) { "Enable Wake and unlock phone and allow Unity in Shizuku" }
  check(attempting.compareAndSet(false, true)) { "An unlock attempt is already running" }
  try {
  val manager = service.getSystemService(KeyguardManager::class.java)
  if (!manager.isKeyguardLocked && !manager.isDeviceLocked) {
   return JSONObject().put("state", "unlocked").put("reason", "Phone is already unlocked")
  }
  dismiss()
  for (attempt in 0 until 15) {
   if (!manager.isKeyguardLocked) break
   Thread.sleep(100)
  }
  val initiallyLocked = manager.isKeyguardLocked && manager.isDeviceLocked
  if (credential != null && initiallyLocked) {
   val now = SystemClock.elapsedRealtime()
   check(lastCredentialAttempt == null || now - lastCredentialAttempt!! >= 10000) { "Wait 10 seconds before another credential attempt" }
   lastCredentialAttempt = now
   enterCredential(credential)
  }
  val locked = manager.isKeyguardLocked || manager.isDeviceLocked
  return JSONObject().put("state", if (locked) "credential_required" else "unlocked")
   .put("reason", if (locked) if (credential == null) "Android requires authentication. Set up automatic unlock on the laptop or use the scrcpy window." else "Phone remains locked after one credential attempt. Check the saved credential or authenticate on the phone; Unity will not retry." else "Phone keyguard dismissed")
  } finally { attempting.set(false); data.remove("credential") }
 }
 private val attempting = AtomicBoolean(false)
 private var lastCredentialAttempt: Long? = null
}
