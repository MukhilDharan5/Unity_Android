package org.unityconnect.companion

import android.os.Binder
import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal object ShellRequest {
 const val MAX_SCRIPT = 8192
 const val MAX_OUTPUT = 8192
 fun validate(script: String, seconds: Int) {
  require(script.isNotBlank() && '\u0000' !in script && script.toByteArray(Charsets.UTF_8).size <= MAX_SCRIPT) { "Enter a script of up to 8192 UTF-8 bytes without NUL characters" }
  require(seconds in 1..120) { "Choose a timeout from 1 to 120 seconds" }
 }
}

/** Each script gets its own process group so cancellation also stops pipelines. */
internal class ShellProcess(
 private val shell: String = "/system/bin/sh",
 private val setsid: String = "/system/bin/setsid",
 private val killGroup: (Int) -> Unit = { Os.kill(-it, OsConstants.SIGKILL) }
) {
 private val cancelled = AtomicBoolean()
 private val pid = AtomicInteger()
 @Volatile private var process: Process? = null

 fun cancel() {
  cancelled.set(true)
  if (pid.get() > 0) runCatching { killGroup(pid.get()) }
  process?.destroyForcibly()
 }

 fun run(script: String, seconds: Int): JSONObject {
  ShellRequest.validate(script, seconds)
  check(!cancelled.get()) { "Script cancelled" }
  val child = ProcessBuilder(setsid, shell, "-c", "printf '%s\\n' \"\$\$\"; exec \"\$1\" -c \"\$2\"", "unity-script", shell, script).start()
  process = child
  child.outputStream.close()
  val readers = Executors.newFixedThreadPool(2) { task -> Thread(task, "UnityScriptOutput").apply { isDaemon = true } }
  val truncated = AtomicBoolean()
  fun capture(input: InputStream): String {
   val output = ByteArrayOutputStream()
   val buffer = ByteArray(4096)
   while (true) {
    val count = input.read(buffer)
    if (count < 0) break
    val kept = minOf(count, ShellRequest.MAX_OUTPUT - output.size())
    output.write(buffer, 0, kept)
    if (kept < count) truncated.set(true)
   }
   return output.toString("UTF-8")
  }
  val stdout = readers.submit<String> {
   val header = StringBuilder()
   while (header.length < 20) {
    val value = child.inputStream.read()
    if (value < 0 || value == 10) break
    header.append(value.toChar())
   }
   val group = header.toString().toIntOrNull()
   check(group != null && group > 1) { "Could not create the script process group" }
   pid.set(group)
   if (cancelled.get()) runCatching { killGroup(group) }
   capture(child.inputStream)
  }
  val stderr = readers.submit<String> { capture(child.errorStream) }
  val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds.toLong())
  var timedOut = false
  try {
   if (cancelled.get()) cancel()
   val completed = child.waitFor(seconds.toLong(), TimeUnit.SECONDS)
   if (!completed) { timedOut = true; cancel() }
   fun remaining() = maxOf(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()))
   var out = ""
   var err = ""
   try {
    out = stdout.get(if (timedOut) 500 else remaining(), TimeUnit.MILLISECONDS)
    err = stderr.get(if (timedOut) 500 else remaining(), TimeUnit.MILLISECONDS)
   } catch (_: java.util.concurrent.TimeoutException) {
    timedOut = true
    cancel()
   }
   return JSONObject().put("exit_code", if (completed) child.exitValue() else 124)
    .put("stdout", out).put("stderr", err).put("timed_out", timedOut).put("truncated", truncated.get())
  } finally {
   if (child.isAlive || timedOut || cancelled.get()) cancel()
   child.destroyForcibly()
   readers.shutdownNow()
   process = null
  }
 }
}

internal class ShellScripts(private val companion: CompanionService) : Module(companion, "shell") {
 private val active = ConcurrentHashMap<String, Pair<ShellProcess, String>>()
 private val workers = Executors.newFixedThreadPool(2)
 private val privileged = ShizukuScrcpy(companion, changed = { companion.uiChanged() }, process = "automation")
 private val ownerToken = Binder()

 override fun capability() = status(reason = "Run custom Android sh scripts with app permissions or approved Shizuku shell access")

 override fun command(action: String, data: JSONObject): JSONObject? {
  val request = data.getString("request_id")
  require(Protocol.validId(request))
  if (action == "cancel") {
   require(data.length() == 1)
   cancel(request)
   return JSONObject().put("state", "cancelled")
  }
  require(action == "run" && data.keys().asSequence().all { it in setOf("script", "timeout", "privilege", "request_id") })
  check(enabled()) { "Enable Custom shell scripts in Unity on the phone" }
  val script = data.getString("script")
  val seconds = data.opt("timeout") ?: 60
  require(seconds is Int)
  ShellRequest.validate(script, seconds)
  val permission = data.optString("privilege", "app")
  require(permission in setOf("app", "shizuku"))
  if (permission == "shizuku") check(privileged.available()) { "Start Shizuku and allow Unity for shell access" }
  val execution = ShellProcess()
  synchronized(active) {
   check(active.size < 4 && !active.containsKey(request)) { "A script is already running or the script queue is full" }
   active[request] = execution to permission
  }
  try {
   workers.execute {
    try {
     check(active.containsKey(request) && enabled() && companion.connection.commandLive(request)) { "Script request ended" }
     val result = if (permission == "shizuku") {
      val access = privileged.access()
      check(active.containsKey(request) && enabled()) { "Script request ended" }
      JSONObject(access.runShell(request, script, seconds, ownerToken))
     } else execution.run(script, seconds)
     companion.result(request, true, result)
    } catch (error: Exception) { companion.result(request, false, error = error.message ?: "Shell script failed") }
    finally { active.remove(request) }
   }
  } catch (error: Exception) { active.remove(request); throw error }
  return null
 }

 private fun cancel(request: String) {
  val running = active.remove(request) ?: return
  running.first.cancel()
  if (running.second == "shizuku") runCatching { privileged.connected()?.cancelShell(request) }
 }
 fun settingsChanged() { if (!enabled()) stop() }
 fun stop() { active.keys.toList().forEach(::cancel) }
 fun close() { stop(); workers.shutdownNow(); privileged.close() }
}
