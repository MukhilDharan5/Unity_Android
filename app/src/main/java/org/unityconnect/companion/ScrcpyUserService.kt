package org.unityconnect.companion

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.*
import java.io.File
import java.util.concurrent.TimeUnit

/** Shizuku shell process: runs the pinned upstream server, never accepts shell text. */
class ScrcpyUserService(private val context: Context) : IScrcpyAccess.Stub() {
 private val owner = context.applicationInfo.uid
 private val media: MediaOutputAccess by lazy { if(Build.VERSION.SDK_INT>=31) SystemMediaOutput(context) else error("Phone media outputs require Android 12 or newer") }
 private var process: java.lang.Process? = null
 private var jar: File? = null
 private var session = ""
 private var channels = 0
 private var maxChannels = 0
 private var client: IBinder? = null
 private var death: IBinder.DeathRecipient? = null
 private var lastBeat = 0L
 private val thread = HandlerThread("UnityScrcpyGuard").apply { start() }
 private val handler = Handler(thread.looper)
 private val guard = object : Runnable {
  override fun run() { synchronized(this@ScrcpyUserService) {
   if (session.isEmpty()) return
   if (SystemClock.elapsedRealtime() - lastBeat > 10000 || process?.isAlive != true) { stopInternal(); return }
   handler.postDelayed(this, 2000)
  } }
 }
 private fun requireOwner() { check(Binder.getCallingUid() == owner) { "scrcpy client identity mismatch" } }
 @Synchronized override fun start(server: ParcelFileDescriptor, scid: String, control: Boolean, ownerToken: IBinder) {
  requireOwner(); require(scid.matches(Regex("[0-7][0-9a-f]{7}"))); stopInternal()
  try {
   val file = stageScrcpyServer(server); jar = file
   process = launchScrcpyServer(file, scid, control)
   session = scid; channels = 0; maxChannels = if (control) 2 else 1; lastBeat = SystemClock.elapsedRealtime()
   val died = IBinder.DeathRecipient { synchronized(this) { stopInternal() } }
   client = ownerToken; death = died; ownerToken.linkToDeath(died, 0)
   handler.postDelayed(guard, 2000)
  } catch (error: Exception) { stopInternal(); throw error }
 }
 @Synchronized override fun openChannel(scid: String): ParcelFileDescriptor {
  requireOwner(); check(session == scid && process?.isAlive == true && channels < maxChannels) { "scrcpy session ended" }
  val socket = LocalSocket()
  try {
   socket.connect(LocalSocketAddress("scrcpy_$scid", LocalSocketAddress.Namespace.ABSTRACT))
   val fd = ParcelFileDescriptor.dup(socket.fileDescriptor)
   channels++; return fd
  } finally { socket.close() }
 }
 @Synchronized override fun heartbeat(scid: String) { requireOwner(); check(session == scid && process?.isAlive == true); lastBeat = SystemClock.elapsedRealtime() }
 @Synchronized override fun stop(scid: String) { requireOwner(); if (session == scid) stopInternal() }
 @Synchronized private fun stopInternal() {
  handler.removeCallbacks(guard)
  process?.destroy(); process = null
  jar?.delete(); jar = null
  death?.let { callback -> client?.let { runCatching { it.unlinkToDeath(callback, 0) } } }; client = null; death = null
  session = ""; channels = 0
 }
 override fun wakeAndDismiss() {
  requireOwner()
  // Dismisses only a non-secure/trusted keyguard. Android retains credential checks.
  for (command in listOf(listOf("/system/bin/input", "keyevent", "KEYCODE_WAKEUP"), listOf("/system/bin/wm", "dismiss-keyguard"))) {
   val child = ProcessBuilder(command).redirectErrorStream(true).start()
   try { check(child.waitFor(3, TimeUnit.SECONDS) && child.exitValue() == 0) { "Android denied wake/keyguard dismissal" } }
   finally { child.destroy() }
  }
 }
 override fun unlockWithCredential(server: ParcelFileDescriptor, credential: String) {
  requireOwner()
  val manager = context.getSystemService(android.app.KeyguardManager::class.java)
  if (!manager.isKeyguardLocked || !manager.isDeviceLocked) { server.close(); return }
  ScrcpyUnlockInput.attempt(server, credential) { manager.isKeyguardLocked && manager.isDeviceLocked }
 }
 override fun mediaOutputs(): String { requireOwner(); val token=Binder.clearCallingIdentity(); try { return media.snapshot().toString() } finally { Binder.restoreCallingIdentity(token) } }
 override fun selectMediaOutput(id: String): String { requireOwner(); val token=Binder.clearCallingIdentity(); try { return media.select(id).toString() } finally { Binder.restoreCallingIdentity(token) } }
 override fun destroy() {
  check(Binder.getCallingUid() in listOf(owner, 0, 2000))
  synchronized(this) { stopInternal() }; thread.quitSafely(); kotlin.system.exitProcess(0)
 }
}
