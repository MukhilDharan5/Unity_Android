package org.unityconnect.companion

import android.app.KeyguardManager
import android.os.Looper
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScrcpyTest {
 @Test fun startupOpensExactlyTheUpstreamVideoAndOptionalControlChannels() {
  for (control in listOf(false, true)) {
   val accepted = if (control) listOf(0, 1) else listOf(0)
   val opened = mutableListOf<Int>()
   connectScrcpyChannels(control) { channel ->
    check(channel in accepted) { "Upstream has no extra channel; startup would time out and close a working session" }
    opened.add(channel)
   }
   assertEquals(accepted, opened)
  }
 }
 private fun request() = JSONObject().put("request_id", "ab".repeat(16)).put("token", "cd".repeat(32))
  .put("scid", "1234abcd").put("version", ScrcpyFeature.VERSION).put("control", true)
 @Test fun serverNegotiationPinsVersionAndRejectsExecutableOptions() {
  assertTrue(ScrcpyRequest.parse(request()).control)
  assertFalse(ScrcpyRequest.parse(request().put("control", false)).control)
  for ((field, value) in listOf("version" to "3.0", "scid" to "ffffffff", "scid" to ";id", "token" to "bad",
    "request_id" to "../file", "control" to "true", "shell" to "id")) {
   assertThrows(IllegalArgumentException::class.java) { ScrcpyRequest.parse(request().put(field, value)) }
  }
  val digest = java.security.MessageDigest.getInstance("SHA-256")
  val context = org.robolectric.RuntimeEnvironment.getApplication()
  assertEquals(ScrcpyFeature.SERVER_SHA256, Protocol.hex(digest.digest(context.assets.open("scrcpy/server.jar").use { it.readBytes() })))
 }
 @Test fun scrcpyAndUnlockAreSeparateOptInsAndStoppingNeedsNoPrivilege() {
  val controller = Robolectric.buildService(CompanionService::class.java).create(); val service = controller.get()
  try {
   assertEquals("disabled", service.features.scrcpy.capability().getString("status"))
   assertEquals("disabled", service.features.unlock.capability().getString("status"))
   assertThrows(IllegalStateException::class.java) { service.features.scrcpy.command("start", request()) }
   assertThrows(IllegalStateException::class.java) { service.features.unlock.command("unlock", JSONObject()) }
   service.getSharedPreferences("settings", 0).edit().putBoolean("enable.scrcpy", true).putBoolean("enable.unlock", true).commit()
   assertEquals("permission_required", service.features.scrcpy.capability().getString("status"))
   assertEquals("permission_required", service.features.unlock.capability().getString("status"))
   assertEquals("stopped", service.features.scrcpy.command("stop", JSONObject())!!.getString("state"))
  } finally { controller.destroy(); shadowOf(Looper.getMainLooper()).idle() }
 }
 @Test fun secureKeyguardReportsCredentialRequiredInsteadOfFalseSuccess() {
  val controller = Robolectric.buildService(CompanionService::class.java).create(); val service = controller.get()
  try {
   service.getSharedPreferences("settings", 0).edit().putBoolean("enable.unlock", true).commit()
   val keyguard = shadowOf(service.getSystemService(KeyguardManager::class.java))
   var attempts = 0
   val unlock = PhoneUnlock(service, { true }, { attempts++ })
   keyguard.setKeyguardLocked(true)
   assertEquals("credential_required", unlock.command("unlock", JSONObject()).getString("state"))
   assertEquals(1, attempts)
   val trusted = PhoneUnlock(service, { true }, { keyguard.setKeyguardLocked(false); attempts++ })
   assertEquals("unlocked", trusted.command("unlock", JSONObject()).getString("state"))
   assertEquals(2, attempts)
   assertThrows(IllegalArgumentException::class.java) { trusted.command("unlock", JSONObject().put("pin", "1234")) }
   assertEquals(2, attempts)
   service.getSharedPreferences("settings", 0).edit().putBoolean("enable.unlock", false).commit()
   assertThrows(IllegalStateException::class.java) { trusted.command("unlock", JSONObject()) }
  } finally { controller.destroy(); shadowOf(Looper.getMainLooper()).idle() }
 }
 @Test fun shizukuServiceRejectsAnUnrelatedBinderCaller() {
  val context = org.robolectric.RuntimeEnvironment.getApplication()
  val target = ScrcpyUserService(context)
  val caller = android.os.Binder.getCallingUid()
  try {
   // Robolectric's process identity is controllable; no shell process is launched.
   shadowOf(Looper.getMainLooper()).idle()
   org.robolectric.shadows.ShadowBinder.setCallingUid(context.applicationInfo.uid + 1)
   assertThrows(IllegalStateException::class.java) { target.wakeAndDismiss() }
   assertThrows(IllegalStateException::class.java) { target.mediaOutputs() }
   assertThrows(IllegalStateException::class.java) { target.selectMediaOutput("a".repeat(32)) }
   assertThrows(IllegalStateException::class.java) { target.openChannel("1234abcd") }
   assertThrows(IllegalStateException::class.java) { target.stop("1234abcd") }
  } finally {
   org.robolectric.shadows.ShadowBinder.setCallingUid(caller)
   org.robolectric.util.ReflectionHelpers.getField<android.os.HandlerThread>(target, "thread").quitSafely()
  }
 }
 @Test fun savedCredentialIsUsedOnceOnlyWhileSecurelyLockedAndNeverReturned() {
  val controller = Robolectric.buildService(CompanionService::class.java).create(); val service = controller.get()
  try {
   service.getSharedPreferences("settings", 0).edit().putBoolean("enable.unlock", true).commit()
   val keyguard = shadowOf(service.getSystemService(KeyguardManager::class.java))
   keyguard.setKeyguardLocked(true); keyguard.setIsDeviceLocked(true)
   var entered = 0
   val secret = "12$()34"
   val unlock = PhoneUnlock(service, { true }, {}, { value ->
    assertEquals(secret, value); entered++; keyguard.setKeyguardLocked(false); keyguard.setIsDeviceLocked(false)
   })
   val data = JSONObject().put("credential", secret)
   val result = unlock.command("unlock", data)
   assertEquals("unlocked", result.getString("state")); assertEquals(1, entered)
   assertFalse(result.toString().contains(secret)); assertFalse(data.has("credential"))
   unlock.command("unlock", JSONObject().put("credential", secret)); assertEquals(1, entered)
   keyguard.setKeyguardLocked(true); keyguard.setIsDeviceLocked(true)
   assertThrows(IllegalStateException::class.java) { unlock.command("unlock", JSONObject().put("credential", secret)) }
   assertEquals(1, entered)
   for (invalid in listOf("", "a\nb", "a".repeat(129), "தமிழ்")) {
    assertThrows(IllegalArgumentException::class.java) { unlock.command("unlock", JSONObject().put("credential", invalid)) }
   }
  } finally { controller.destroy(); shadowOf(Looper.getMainLooper()).idle() }
 }
 @Test fun scrcpyCredentialFramingContainsNoShellCommandAndClearsPartialInput() {
  val buffer = java.io.ByteArrayOutputStream()
  ScrcpyUnlockInput.credential(java.io.DataOutputStream(buffer), "12$()34")
  val input = java.io.DataInputStream(buffer.toByteArray().inputStream())
  repeat(128) { for (action in 0..1) {
   assertEquals(0, input.readUnsignedByte()); assertEquals(action, input.readUnsignedByte())
   assertEquals(android.view.KeyEvent.KEYCODE_DEL, input.readInt()); assertEquals(0, input.readInt()); assertEquals(0, input.readInt())
  } }
  assertEquals(1, input.readUnsignedByte()); assertEquals(7, input.readInt())
  val text = ByteArray(7); input.readFully(text); assertEquals("12$()34", String(text)); assertEquals(-1, input.read())
 }
 @Test fun sharingButtonRequestsScrcpyOnTheComputer() {
  val controller = Robolectric.buildService(CompanionService::class.java).create(); val service = controller.get()
  service.getSharedPreferences("settings", 0).edit().putBoolean("enable.scrcpy", true).commit()
  try { TestConnection(service).use { fixture ->
   fixture.lan.send(JSONObject().put("type", "capabilities").put("capabilities", org.json.JSONArray()
    .put(JSONObject().put("id", "scrcpy").put("status", "available"))))
   fixture.await { service.connection.desktopAvailable("scrcpy") }
   // The isolated test has no real Shizuku binder; assert the UI's exact command binding.
   val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
   try {
    val button = activity.get().findViewById<android.view.View>(R.id.share_phone_screen)
    button.isEnabled = true; button.performClick()
    val command = fixture.lan.next { it.optString("type") == "request" && it.optString("feature") == "scrcpy" }
    assertEquals("start", command.getString("action")); assertTrue(command.getJSONObject("data").getBoolean("control"))
    assertFalse(command.getJSONObject("data").has("source"))
   } finally { activity.pause().stop().destroy() }
  } } finally { controller.destroy(); shadowOf(Looper.getMainLooper()).idle() }
 }
}
