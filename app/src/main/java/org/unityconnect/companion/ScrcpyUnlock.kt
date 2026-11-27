package org.unityconnect.companion

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest

internal fun validUnlockCredential(value: String) = value.length in 1..128 && value.all { it.code in 32..126 }

/** Use the exact same upstream server for mirroring and a short control-only unlock. */
internal fun stageScrcpyServer(server: ParcelFileDescriptor): File {
 val file = File("/data/local/tmp/unity-scrcpy-${java.util.UUID.randomUUID()}.jar")
 check(file.createNewFile())
 try {
  android.system.Os.chmod(file.path, 0x180)
  val digest = MessageDigest.getInstance("SHA-256")
  ParcelFileDescriptor.AutoCloseInputStream(server).use { input -> file.outputStream().use { output ->
   val bytes = ByteArray(16384); var total = 0
   while (true) {
    val n = input.read(bytes); if (n < 0) break
    total += n; require(total <= 1048576) { "scrcpy server exceeds size limit" }
    digest.update(bytes, 0, n); output.write(bytes, 0, n)
   }
  } }
  android.system.Os.chmod(file.path, 0x100)
  check(Protocol.hex(digest.digest()) == ScrcpyFeature.SERVER_SHA256) { "scrcpy server checksum mismatch" }
  return file
 } catch (error: Exception) { file.delete(); throw error }
}

internal fun scrcpyServerCommand(scid: String, control: Boolean, video: Boolean = true, virtual: Boolean = false, desktop: Boolean = false, resizable: Boolean = false, desktopMode: String = "android"): List<String> {
 require(!virtual || video && control)
 require(!desktop || virtual); require(!resizable || virtual)
 require(desktopMode in setOf("android", "samsung_dex") && (desktop || desktopMode == "android"))
 val command = mutableListOf("/system/bin/app_process", "/", "com.genymobile.scrcpy.Server", ScrcpyFeature.VERSION,
  "scid=$scid", "tunnel_forward=true", "video=$video", "audio=false", "control=$control", "max_size=${if (virtual) 2560 else 1280}", "max_fps=30",
  "video_bit_rate=4000000", "cleanup=$virtual", "clipboard_autosync=false", "power_on=${video && !virtual}", "log_level=warn")
 if (virtual) command.addAll(listOf("new_display=${if (desktop) "1920x1080/160" else if (resizable) "960x1280/160" else "1080x1920/420"}", "vd_destroy_content=true", "vd_system_decorations=$desktop", "keep_active=true", "display_ime_policy=hide", "flex_display=$resizable"))
 return command
}

internal fun launchScrcpyServer(file: File, scid: String, control: Boolean, video: Boolean = true, virtual: Boolean = false, desktop: Boolean = false, resizable: Boolean = false, desktopMode: String = "android"): java.lang.Process {
 val builder = ProcessBuilder(scrcpyServerCommand(scid, control, video, virtual, desktop, resizable, desktopMode))
 builder.environment()["CLASSPATH"] = file.path
 val child = builder.redirectErrorStream(true).start()
 Thread({ runCatching { child.inputStream.bufferedReader().useLines { lines ->
  lines.forEach { android.util.Log.w("UnityScrcpyServer", it.take(2048)) }
 } } }, "unity-scrcpy-log").start()
 return child
}

/** Only scrcpy wire framing lives here; upstream scrcpy performs all input injection. */
internal object ScrcpyUnlockInput {
 fun key(output: DataOutputStream, code: Int) {
  for (action in 0..1) { output.writeByte(0); output.writeByte(action); output.writeInt(code); output.writeInt(0); output.writeInt(0) }
  output.flush()
 }
 fun credential(output: DataOutputStream, credential: String) {
  require(validUnlockCredential(credential)) { "Use a PIN or a password of 1–128 printable ASCII characters" }
  // Start with an empty authentication field, including when it already had partial input.
  repeat(128) { key(output, android.view.KeyEvent.KEYCODE_DEL) }
  val bytes = credential.toByteArray(Charsets.UTF_8)
  try { output.writeByte(1); output.writeInt(bytes.size); output.write(bytes); output.flush() }
  finally { bytes.fill(0) }
 }
 fun attempt(server: ParcelFileDescriptor, credential: String, stillLocked: () -> Boolean) {
  require(validUnlockCredential(credential))
  val file = stageScrcpyServer(server)
  val scid = "%08x".format(java.security.SecureRandom().nextInt(Int.MAX_VALUE))
  var process: java.lang.Process? = null
  var socket: LocalSocket? = null
  try {
   process = launchScrcpyServer(file, scid, control = true, video = false)
   for (attempt in 0 until 60) {
    check(process.isAlive) { "scrcpy unlock controller exited" }
    val candidate = LocalSocket()
    try { candidate.connect(LocalSocketAddress("scrcpy_$scid", LocalSocketAddress.Namespace.ABSTRACT)); socket = candidate; break }
    catch (_: java.io.IOException) { candidate.close(); Thread.sleep(100) }
   }
   val connection = checkNotNull(socket) { "scrcpy unlock controller did not start" }
   connection.soTimeout = 3000
   val input = DataInputStream(connection.inputStream)
   check(input.readUnsignedByte() == 0) { "Unexpected scrcpy handshake" }; input.readFully(ByteArray(64))
   val output = DataOutputStream(connection.outputStream)
   key(output, android.view.KeyEvent.KEYCODE_MENU)
   Thread.sleep(300)
   // Never type a saved credential into an already unlocked application.
   if (!stillLocked()) return
   credential(output, credential)
   Thread.sleep(250)
   if (stillLocked()) key(output, android.view.KeyEvent.KEYCODE_ENTER)
   // Let the upstream reader apply its queued messages before closing the channel.
   repeat(20) { if (!stillLocked()) return; Thread.sleep(100) }
  } finally { runCatching { socket?.close() }; process?.destroy(); file.delete() }
 }
}
