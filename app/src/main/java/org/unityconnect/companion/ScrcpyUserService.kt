package org.unityconnect.companion

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.*
import java.io.File
import java.util.concurrent.TimeUnit

/** Owner-authenticated Shizuku actions for Unity's enabled features. */
class ScrcpyUserService(private val context: Context) : IScrcpyAccess.Stub() {
 private val owner = context.applicationInfo.uid
 private val media: MediaOutputAccess by lazy { if(Build.VERSION.SDK_INT>=31) SystemMediaOutput(context) else error("Phone media outputs require Android 12 or newer") }
 private val bluetooth by lazy { SystemBluetooth(context) }
 private val hotspot by lazy { SystemHotspot(context) }
 private var process: java.lang.Process? = null
 private val scripts = java.util.concurrent.ConcurrentHashMap<String, ShellProcess>()
 private val cancelledScripts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
 private var jar: File? = null
 private var session = ""
 private var channels = 0
 private var maxChannels = 0
 private var desktopMode = false
 private var desktopKind = "android"
 private var displaysBefore = emptySet<Int>()
 private var desktopDisplay = -1
 private var previousWindowMode: Int? = null
 private var windowModeCheck: Runnable? = null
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
  startSession(server, scid, control, ownerToken, false)
 }
 @Synchronized override fun startVirtual(server: ParcelFileDescriptor, scid: String, ownerToken: IBinder) {
  startSession(server, scid, true, ownerToken, true)
 }
 @Synchronized override fun startDisplay(server: ParcelFileDescriptor, scid: String, desktop: Boolean, ownerToken: IBinder) {
  startSession(server, scid, true, ownerToken, true, desktop, true)
 }
 @Synchronized override fun startDesktop(server: ParcelFileDescriptor, scid: String, mode: String, ownerToken: IBinder) {
  requireOwner(); require(mode in setOf("android", "samsung_dex"))
  startSession(server, scid, true, ownerToken, true, true, true, mode)
 }
 private fun startSession(server: ParcelFileDescriptor, scid: String, control: Boolean, ownerToken: IBinder, virtual: Boolean,
  desktop: Boolean = false, resizable: Boolean = false, mode: String = "android") {
  requireOwner(); require(scid.matches(Regex("[0-7][0-9a-f]{7}"))); stopInternal()
  try {
   val file = stageScrcpyServer(server); jar = file
   displaysBefore = context.getSystemService(android.hardware.display.DisplayManager::class.java).displays.map { it.displayId }.toSet()
   desktopMode = desktop
   desktopKind = mode
   process = launchScrcpyServer(file, scid, control, virtual = virtual, desktop = desktop, resizable = resizable, desktopMode = mode)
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
  windowModeCheck?.let { handler.removeCallbacks(it) }; windowModeCheck = null
  if (desktopDisplay > 0 && previousWindowMode != null) {
   runCatching { desktopCommand(desktopWindowModeCommand(desktopDisplay, previousWindowMode)) }
  }
  previousWindowMode = null
  process?.destroy(); process = null
  jar?.delete(); jar = null
  death?.let { callback -> client?.let { runCatching { it.unlinkToDeath(callback, 0) } } }; client = null; death = null
  session = ""; channels = 0; desktopMode = false; desktopDisplay = -1; displaysBefore = emptySet()
 }
 private fun requireDesktop(scid: String) { check(session == scid && desktopMode && process?.isAlive == true) { "Phone desktop session ended" } }
 override fun openDesktop(scid: String): Int {
  requireOwner()
  val manager = context.getSystemService(android.hardware.display.DisplayManager::class.java)
  repeat(60) {
   val found = synchronized(this) {
    requireDesktop(scid)
    manager.displays.firstOrNull { it.displayId > 0 && it.displayId !in displaysBefore && it.name == "scrcpy" }?.displayId
   }
   if (found != null) {
    synchronized(this) {
     requireDesktop(scid); desktopDisplay = found
     if (context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)) {
      previousWindowMode = desktopWindowMode(desktopCommand(desktopWindowModeCommand(found)))
      desktopCommand(desktopWindowModeCommand(found, 5))
     }
     val component = if (desktopKind == "samsung_dex") checkNotNull(SamsungDesktop.component(context.packageManager)) { "Samsung DeX launcher is unavailable" }.flattenToString()
      else context.packageName + "/" + PhoneDesktopActivity::class.java.name
     val arguments = mutableListOf("/system/bin/am", "start", "--user", (owner / 100000).toString(), "--display", found.toString(),
      "--windowingMode", "1", "-f", "0x10000000", "-n", component)
     if (desktopKind == "samsung_dex") arguments.addAll(listOf("-a", android.content.Intent.ACTION_MAIN, "-c", android.content.Intent.CATEGORY_SECONDARY_HOME))
     else arguments.addAll(listOf("--es", "scid", scid))
     desktopCommand(arguments)
     // Samsung's secondary home can finish initialization after am start returns.
     // Reapply once, to this exact session/display, after that initialization.
     if (previousWindowMode != null) {
      val check = Runnable { synchronized(this) {
       if (session == scid && desktopMode && desktopDisplay == found && process?.isAlive == true) {
        runCatching { desktopCommand(desktopWindowModeCommand(found, 5)) }
       }
      } }
      windowModeCheck = check; handler.postDelayed(check, 1000)
     }
    }
    return found
   }
   Thread.sleep(100)
  }
  error("The phone did not create its desktop display")
 }
 @Synchronized override fun launchDesktopApp(scid: String, packageName: String): String {
  requireOwner(); requireDesktop(scid); require(validAppPackage(packageName))
  check(desktopDisplay > 0 && context.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(desktopDisplay) != null)
  val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: error("App is no longer available")
  val component = checkNotNull(intent.component).flattenToString()
  val floating = context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)
  fun start(mode: Int) = desktopCommand(listOf("/system/bin/am", "start", "--user", (owner / 100000).toString(), "--display", desktopDisplay.toString(),
   "--windowingMode", mode.toString(), "-f", "0x10000000", "-n", component))
  start(if (floating) 5 else 1)
  return org.json.JSONObject().put("state", "opened").put("floating", floating).toString()
 }
 private fun desktopCommand(arguments: List<String>): String {
  val child = ProcessBuilder(arguments).redirectErrorStream(true).start()
  try {
   check(child.waitFor(5, TimeUnit.SECONDS)) { "Phone desktop launch timed out" }
   val result = child.inputStream.bufferedReader().readText().take(4096)
   check(child.exitValue() == 0 && !result.contains("Error:") && !result.contains("Exception")) { "Android could not open this desktop window: $result" }
   return result
  } finally { child.destroy() }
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
 override fun bluetoothInventory(): String {
  requireOwner()
  val token = Binder.clearCallingIdentity()
  try { return bluetooth.inventory().toString() } finally { Binder.restoreCallingIdentity(token) }
 }
 override fun controlBluetooth(action: String, id: String, profile: String, enabled: Boolean): String {
  requireOwner()
  val token = Binder.clearCallingIdentity()
  try { return bluetooth.control(action, id, profile, enabled).toString() } finally { Binder.restoreCallingIdentity(token) }
 }
 override fun remoteInput(action: String, data: String) {
  requireOwner()
  require(data.toByteArray(Charsets.UTF_8).size <= 32768) { "Remote input payload is too large" }
  val token = Binder.clearCallingIdentity()
  try {
   // A Shizuku package context has no window token. WindowMetrics can be empty;
   // query the actual default display instead, including system bars and rotation.
   val display = context.getSystemService(android.hardware.display.DisplayManager::class.java)
    .getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: error("Phone display is unavailable")
   val metrics = android.util.DisplayMetrics()
   @Suppress("DEPRECATION")
   display.getRealMetrics(metrics)
   val arguments = RemoteInputArguments.command(action, org.json.JSONObject(data), metrics.widthPixels, metrics.heightPixels)
   val child = ProcessBuilder(arguments).redirectErrorStream(true).start()
   try { check(child.waitFor(4, TimeUnit.SECONDS) && child.exitValue() == 0) { "Android denied remote input" } }
   finally { child.destroy() }
  } finally { Binder.restoreCallingIdentity(token) }
 }
 override fun startPhoneInput(kind: String, requestId: String) {
  requireOwner()
  require(kind in setOf("camera", "microphone") && Protocol.validId(requestId))
  val component = context.packageName + "/" + if (kind == "camera") PhoneCameraService::class.java.name else PhoneMicrophoneService::class.java.name
  val token = Binder.clearCallingIdentity()
  try {
   // Start as the real privileged shell caller. Sending an app PendingIntent
   // attributes the start to the background app on recent Android versions.
   // The exported endpoint requires the platform signature permission and
   // validates the live request plus local consent again before capture.
   val child = ProcessBuilder("/system/bin/am", "start-foreground-service", "--user", (owner / 100000).toString(),
    "-n", component, "--es", "request_id", requestId).redirectErrorStream(true).start()
   try {
    check(child.waitFor(5, TimeUnit.SECONDS)) { "Phone input service start timed out" }
    val response = child.inputStream.bufferedReader().readText().take(2048)
    check(child.exitValue() == 0 && !response.contains("Error", true) && !response.contains("Exception")) { "Android denied the authorized phone input start: $response" }
   } finally { child.destroy() }
  } finally { Binder.restoreCallingIdentity(token) }
 }
 override fun setWifiTethering(enabled: Boolean): Boolean {
  requireOwner()
  if (Build.VERSION.SDK_INT < 36) return false
  val token = Binder.clearCallingIdentity()
  try { return hotspot.setEnabled(enabled) }
  finally { Binder.restoreCallingIdentity(token) }
 }
 override fun destroy() {
  check(Binder.getCallingUid() in listOf(owner, 0, 2000))
  scripts.values.forEach { it.cancel() }; scripts.clear()
  synchronized(this) { stopInternal() }; thread.quitSafely(); kotlin.system.exitProcess(0)
 }
 override fun runShell(requestId: String, script: String, timeoutSeconds: Int, ownerToken: IBinder): String {
  requireOwner()
  require(Protocol.validId(requestId))
  ShellRequest.validate(script, timeoutSeconds)
  val execution = ShellProcess()
  synchronized(scripts) {
   check(!cancelledScripts.remove(requestId)) { "Script cancelled" }
   check(scripts.size < 4 && scripts.putIfAbsent(requestId, execution) == null) { "Script queue is full" }
  }
  val died = IBinder.DeathRecipient { execution.cancel() }
  val token = Binder.clearCallingIdentity()
  try { ownerToken.linkToDeath(died, 0); return execution.run(script, timeoutSeconds).toString() }
  finally { scripts.remove(requestId); runCatching { ownerToken.unlinkToDeath(died, 0) }; Binder.restoreCallingIdentity(token) }
 }
 override fun cancelShell(requestId: String) {
  requireOwner()
  require(Protocol.validId(requestId))
  synchronized(scripts) {
   val running = scripts.remove(requestId)
   if (running != null) running.cancel()
   else { if (cancelledScripts.size >= 128) cancelledScripts.clear(); cancelledScripts.add(requestId) }
  }
 }
}
