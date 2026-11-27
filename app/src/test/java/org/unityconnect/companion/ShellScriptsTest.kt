package org.unityconnect.companion

import android.os.Binder
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShellScriptsTest {
 private fun hostProcess() = ShellProcess("/bin/sh", "/usr/bin/setsid") { group ->
  ProcessBuilder("/bin/kill", "-KILL", "--", "-$group").start().waitFor()
 }

 @Test fun multilineScriptPreservesQuotesExitCodeAndSeparateOutput() {
  val result = hostProcess().run("name='two words'\nprintf '%s\\n' \"\$name\"\nprintf 'error\\n' >&2\nexit 7", 5)
  assertEquals(7, result.getInt("exit_code"))
  assertEquals("two words\n", result.getString("stdout"))
  assertEquals("error\n", result.getString("stderr"))
  assertFalse(result.getBoolean("timed_out"))
 }

 @Test fun timeoutStopsPipelinesAndOutputIsBounded() {
  val started = System.nanoTime()
  val timeout = hostProcess().run("sleep 30 & wait", 1)
  assertTrue(timeout.getBoolean("timed_out"))
  assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started) < 4)
  val output = hostProcess().run("yes x | head -c 20000", 5)
  assertEquals(8192, output.getString("stdout").length)
  assertTrue(output.getBoolean("truncated"))
 }

 @Test fun phoneFeatureRequiresOptInAndShizukuAuthorization() {
  val controller = Robolectric.buildService(CompanionService::class.java).create()
  val companion = controller.get()
  try {
   val feature = companion.features.shell
   assertEquals("disabled", feature.capability().getString("status"))
   val request = JSONObject().put("script", "id").put("request_id", "a".repeat(32))
   assertTrue(runCatching { feature.command("run", request) }.isFailure)
   companion.getSharedPreferences("settings", 0).edit().putBoolean("enable.shell", true).commit()
   assertEquals("available", feature.capability().getString("status"))
   request.put("privilege", "shizuku")
   assertTrue(runCatching { feature.command("run", request) }.isFailure)
   assertTrue(runCatching { ShellRequest.validate("id\u0000", 1) }.isFailure)
   assertTrue(runCatching { ShellRequest.validate("id", 121) }.isFailure)
  } finally { controller.destroy() }
 }
}
