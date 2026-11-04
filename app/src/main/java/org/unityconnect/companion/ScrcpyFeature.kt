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

internal data class ScrcpyRequest(val id: String, val token: String, val scid: String, val control: Boolean) {
 companion object {
  fun parse(data: JSONObject): ScrcpyRequest {
   val id = data.getString("request_id"); val token = data.getString("token"); val scid = data.getString("scid")
   require(Protocol.validId(id) && token.matches(Regex("[0-9a-f]{64}")) && scid.matches(Regex("[0-7][0-9a-f]{7}")))
   require(data.getString("version") == ScrcpyFeature.VERSION && data.get("control") is Boolean) { "Update both Unity apps to the same scrcpy version" }
   require(data.keys().asSequence().all { it in listOf("request_id", "token", "scid", "version", "control") })
   return ScrcpyRequest(id, token, scid, data.getBoolean("control"))
  }
 }
}

/** Upstream accepts one video socket and, when requested, one control socket. */
internal fun connectScrcpyChannels(control: Boolean, connect: (Int) -> Unit) {
 for (channel in 0 until (if (control) 2 else 1)) connect(channel)
}

class ScrcpyFeature(service: CompanionService) : Module(service, "scrcpy") {
 private val main = Handler(Looper.getMainLooper())
 @Volatile private var current: Session? = null
 fun active() = current != null
 override fun capability() = status(service.features.privileged.available(), "Start Shizuku and allow Unity for scrcpy screen sharing without a capture prompt")
 fun settingsChanged() { if (active() && (!enabled() || !service.features.privileged.available())) stop("scrcpy or Shizuku access was disabled") }
 override fun command(action: String, data: JSONObject): JSONObject? {
  if (action == "stop") {
   if (!data.has("session_id") || data.optString("session_id") == current?.request?.id) stop()
   return JSONObject().put("state", "stopped")
  }
  require(action == "start"); check(enabled() && service.features.privileged.available()) { "Enable scrcpy screen sharing and allow Unity in Shizuku" }
  val request = ScrcpyRequest.parse(data)
  val session = synchronized(this) {
   check(current == null) { "Stop the current scrcpy session first" }
   Session(request, service.connection.streamEndpoint(request.id, "scrcpy")).also { current = it }
  }
  notifySharing(request.control); service.refreshForeground(); service.uiChanged()
  session.start()
  return null // unityd completes startup only when its scrcpy sockets connect.
 }
 private fun notifySharing(control: Boolean) {
  val stop = PendingIntent.getService(service, 738, Intent(service, CompanionService::class.java).setAction("stop_scrcpy"), PendingIntent.FLAG_IMMUTABLE)
  service.getSystemService(NotificationManager::class.java).notify(738, Notification.Builder(service, "unity.actions")
   .setSmallIcon(R.drawable.ic_computer).setContentTitle("Sharing phone screen with scrcpy")
   .setContentText(if (control) "Your paired computer can view and control this phone" else "Your paired computer can view this phone")
   .addAction(Notification.Action.Builder(null, "Stop sharing", stop).build()).setOngoing(true).build())
 }
 fun stop(error: String = "") {
  val session = synchronized(this) { current.also { current = null } }
  session?.close()
  service.getSystemService(NotificationManager::class.java).cancel(738)
  // Retire the original command's route on normal stop as well as failure.
  if (session != null) runCatching { service.result(session.request.id, error.isEmpty(), JSONObject().put("state", "stopped"), error) }
  service.refreshForeground(); service.uiChanged()
 }
 private inner class Session(val request: ScrcpyRequest, val endpoint: TlsEndpoint) {
  val running = AtomicBoolean(true)
  private val resources = mutableListOf<Closeable>()
  private val ownerToken = Binder()
  private val health = object : Runnable {
   override fun run() {
    if (!running.get() || current !== this@Session) return
    try {
     check(enabled() && service.connection.ready && service.features.privileged.available())
     service.features.privileged.connected()?.heartbeat(request.scid) ?: error("Shizuku service stopped")
     main.postDelayed(this, 2000)
    } catch (_: Exception) { stop("scrcpy connection or Shizuku permission ended") }
   }
  }
  @Synchronized private fun hold(resource: Closeable) {
   if (!running.get()) { resource.close(); error("scrcpy session cancelled") }
   resources.add(resource)
  }
  fun start() { Thread({
   try {
    val access = service.features.privileged.access()
    check(running.get() && current === this)
    val pipe = ParcelFileDescriptor.createPipe()
    // Only the bundled, hashed upstream server crosses this Binder boundary.
    Thread({ runCatching { ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
     service.assets.open("scrcpy/server.jar").use { it.copyTo(output) }
    } } }, "unity-scrcpy-server-copy").start()
    try { access.start(pipe[0], request.scid, request.control, ownerToken) } finally { pipe[0].close() }
    if (!running.get() || current !== this) { access.stop(request.scid); return@Thread }
    main.post(health)
    connectScrcpyChannels(request.control) { channel ->
     var fd: ParcelFileDescriptor? = null
     val deadline = SystemClock.elapsedRealtime() + 8000
     while (running.get() && fd == null && SystemClock.elapsedRealtime() < deadline) {
      fd = runCatching { access.openChannel(request.scid) }.getOrNull()
      if (fd == null) Thread.sleep(100)
     }
     val local = checkNotNull(fd) { "scrcpy server did not open its socket" }; hold(local)
     val tls = endpoint.open(StreamKind.SCREEN, 86400000) { hold(it) }; hold(tls)
     Protocol.write(DataOutputStream(tls.outputStream), JSONObject().put("type", "scrcpy_hello").put("version", 1)
      .put("device_id", service.credentials.id).put("token", request.token).put("channel", channel))
     relay(FileInputStream(local.fileDescriptor), tls.outputStream)
     relay(tls.inputStream, FileOutputStream(local.fileDescriptor))
    }
   } catch (error: Exception) { if (running.get() && current === this) stop(error.message ?: "scrcpy startup failed") }
  }, "unity-scrcpy-start").start() }
  private fun relay(input: java.io.InputStream, output: java.io.OutputStream) { Thread({
   try {
    val bytes = ByteArray(16384)
    while (running.get()) {
     val n = input.read(bytes); if (n < 0) break
     val stalled = Runnable { if (running.get() && current === this) stop("scrcpy stream stalled") }
     main.postDelayed(stalled, 5000)
     try { output.write(bytes, 0, n); output.flush() } finally { main.removeCallbacks(stalled) }
    }
   } catch (_: Exception) { /* Closing either stream releases both scrcpy channels. */ }
   finally { if (running.get() && current === this) stop() }
  }, "unity-scrcpy-relay").start() }
  @Synchronized fun close() {
   if (!running.compareAndSet(true, false)) return
   main.removeCallbacks(health)
   resources.forEach { runCatching { it.close() } }; resources.clear()
   Thread({ runCatching { service.features.privileged.connected()?.stop(request.scid) } }, "unity-scrcpy-stop").start()
  }
 }
 companion object {
  const val VERSION = "5.0.1"
  const val SERVER_SHA256 = "764eb6f79811d5211fe9df341120882ba9994c7a61b897d7bf3fb662e53bc536"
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
  dismiss()
  val manager = service.getSystemService(KeyguardManager::class.java)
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
