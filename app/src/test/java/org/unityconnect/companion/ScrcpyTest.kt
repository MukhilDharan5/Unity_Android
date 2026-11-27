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
 @Test fun concurrentAppSessionsHaveNoAppCountCapAndRemainSeparateFromDesktop() {
  fun app(n: Int) = ScrcpyRequest("%032x".format(n), "ab".repeat(32), "%08x".format(n), true, "org.example.app$n", resizable = true)
  validateScrcpySessions(listOf(app(1)), app(2))
  validateScrcpySessions(listOf(app(1), app(2), app(3)), app(4))
  assertThrows(IllegalStateException::class.java) { validateScrcpySessions(listOf(app(1)), app(1)) }
  assertThrows(IllegalStateException::class.java) { validateScrcpySessions(listOf(app(1)), app(2).copy(app = app(1).app)) }
  validateScrcpySessions((1..20).map(::app), app(21))
  assertThrows(IllegalStateException::class.java) { validateScrcpySessions(listOf(app(1)), app(2).copy(app = null, desktop = true)) }
  assertThrows(IllegalStateException::class.java) { validateScrcpySessions(listOf(app(1).copy(app = null)), app(2)) }
 }
 @Test fun desktopFreeformPolicyNeverTargetsThePhoneOrAcceptsArbitraryCommands() {
  assertEquals(listOf("/system/bin/wm", "set-display-windowing-mode", "-d", "35", "5"), desktopWindowModeCommand(35, 5))
  assertEquals(listOf("/system/bin/wm", "get-display-windowing-mode", "-d", "35"), desktopWindowModeCommand(35))
  assertThrows(IllegalArgumentException::class.java) { desktopWindowModeCommand(0, 5) }
  assertThrows(IllegalArgumentException::class.java) { desktopWindowModeCommand(-1, 5) }
  assertThrows(IllegalArgumentException::class.java) { desktopWindowModeCommand(35, 99) }
  assertEquals(5, desktopWindowMode("display windowing mode=freeform for displayId=35"))
  assertEquals(1, desktopWindowMode("display windowing mode=fullscreen for displayId=35"))
  assertEquals(0, desktopWindowMode("display windowing mode=undefined for displayId=35"))
 }
 @Test fun samsungDexUsesOnlyAnEnabledSamsungSecondaryLauncher() {
  val controller = Robolectric.buildService(CompanionService::class.java).create(); val service = controller.get()
  try {
   assertFalse(SamsungDesktop.modes(service.packageManager).getJSONObject("samsung_dex").getBoolean("available"))
   val secondary = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_SECONDARY_HOME)
   val info = android.content.pm.ResolveInfo().apply { activityInfo = android.content.pm.ActivityInfo().apply {
    packageName = "com.sec.android.app.launcher"; name = "com.honeyspace.dexservice.SecondaryLauncher"; enabled = true
    applicationInfo = android.content.pm.ApplicationInfo().apply { enabled = true; packageName = "com.sec.android.app.launcher" }
   } }
   shadowOf(service.packageManager).addResolveInfoForIntent(secondary, info)
   assertEquals("com.honeyspace.dexservice.SecondaryLauncher", SamsungDesktop.component(service.packageManager)!!.className)
   assertTrue(SamsungDesktop.modes(service.packageManager).getJSONObject("samsung_dex").getBoolean("available"))
   assertEquals("samsung_dex", ScrcpyRequest.parse(request().put("desktop", true).put("desktop_mode", "samsung_dex")).desktopMode)
   assertThrows(IllegalArgumentException::class.java) { ScrcpyRequest.parse(request().put("desktop_mode", "samsung_dex")) }
   val command = scrcpyServerCommand("1234abcd", true, virtual = true, desktop = true, resizable = true, desktopMode = "samsung_dex")
   assertTrue(command.contains("vd_system_decorations=true"))
   assertTrue(command.contains("display_ime_policy=hide"))
  } finally { controller.destroy(); shadowOf(Looper.getMainLooper()).idle() }
 }
 @Test fun anAlreadyUnlockedPhoneDoesNotNeedAWakeOrCredentialAttempt() {
  val controller = Robolectric.buildService(CompanionService::class.java).create(); val service = controller.get()
  try {
   service.getSharedPreferences("settings", 0).edit().putBoolean("enable.unlock", true).commit()
   val manager = shadowOf(service.getSystemService(KeyguardManager::class.java))
   manager.setKeyguardLocked(false); manager.setIsDeviceLocked(false)
   val unlock = PhoneUnlock(service, { true }, { error("Already unlocked: must not wake") }, { error("Must not type") })
   val data = JSONObject().put("credential", "fixture-only")
   assertEquals("unlocked", unlock.command("unlock", data).getString("state"))
   assertFalse(data.has("credential"))
  } finally { controller.destroy(); shadowOf(Looper.getMainLooper()).idle() }
 }
 @Test fun desktopAndAppResizingAreBoundToVirtualDisplays() {
  assertTrue(ScrcpyRequest.parse(request().put("desktop", true).put("resizable", true)).desktop)
  assertTrue(ScrcpyRequest.parse(request().put("app", "com.android.settings").put("resizable", true)).resizable)
  for (bad in listOf(request().put("desktop", "true"), request().put("desktop", true).put("app", "com.android.settings"),
    request().put("desktop", true).put("control", false), request().put("resizable", true), request().put("resizable", "true"))) {
   assertThrows(IllegalArgumentException::class.java) { ScrcpyRequest.parse(bad) }
  }
  val command = scrcpyServerCommand("1234abcd", true, virtual = true, desktop = true, resizable = true)
  assertTrue(command.contains("new_display=1920x1080/160"))
  assertTrue(command.contains("vd_system_decorations=true"))
  assertTrue(command.contains("flex_display=true"))
  assertTrue(command.contains("display_ime_policy=hide"))
  assertTrue(command.contains("max_size=2560"))
  assertFalse(command.contains("display_id=0"))
  assertThrows(IllegalArgumentException::class.java) { scrcpyServerCommand("1234abcd", true, desktop = true) }
 }
 @Test fun desktopLauncherCannotRunOnThePhysicalPhoneWithoutAnActiveSession() {
  val activity = Robolectric.buildActivity(PhoneDesktopActivity::class.java,
   android.content.Intent().putExtra("scid", "1234abcd")).create()
  try { assertTrue(activity.get().isFinishing) } finally { activity.destroy() }
 }
 @Test fun virtualAppsRequireControlAndUseOnlyTheNewDisplay() {
  val app = ScrcpyRequest.parse(request().put("app", "com.android.settings").put("screen_off", true))
  assertEquals("com.android.settings", app.app)
  for ((field, value) in listOf("app" to "+com.android.settings", "app" to "org.example;id", "app" to "", "app" to 1,
    "control" to false, "screen_off" to "true")) {
   assertThrows(IllegalArgumentException::class.java) { ScrcpyRequest.parse(request().put("app", "com.android.settings").put(field, value)) }
  }
  val command = scrcpyServerCommand("1234abcd", true, virtual = true)
  assertTrue(command.contains("new_display=1080x1920/420"))
  assertTrue(command.contains("vd_destroy_content=true"))
  assertTrue(command.contains("vd_system_decorations=false"))
  assertTrue(command.contains("display_ime_policy=hide"))
  assertTrue(command.contains("keep_active=true"))
  assertTrue(command.contains("power_on=false"))
  assertTrue(command.contains("cleanup=true"))
  assertFalse(command.contains("display_id=0"))
  assertFalse(scrcpyServerCommand("1234abcd", true).any { it.startsWith("new_display=") })
  assertFalse(scrcpyServerCommand("1234abcd", true).any { it.startsWith("display_ime_policy=") })
 }
 @Test fun phoneAppInventoryIsOptInAndOnlyListsLauncherApps() {
  val controller = Robolectric.buildService(CompanionService::class.java).create(); val service = controller.get()
  try {
   assertEquals("disabled", service.features.apps.capability().getString("status"))
   assertThrows(IllegalStateException::class.java) { service.features.apps.command("list", JSONObject()) }
   service.getSharedPreferences("settings", 0).edit().putBoolean("enable.apps", true).commit()
   val launcher = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
   val info = android.content.pm.ResolveInfo().apply {
    nonLocalizedLabel = "Example app"
    activityInfo = android.content.pm.ActivityInfo().apply {
     packageName = "org.example.app"; name = "org.example.app.MainActivity"; enabled = true; exported = true
     applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "org.example.app"; enabled = true }
    }
   }
   shadowOf(service.packageManager).addResolveInfoForIntent(launcher, info)
   val result = service.features.apps.command("list", JSONObject())
   val apps = result.getJSONArray("apps")
   assertTrue((0 until apps.length()).any { apps.getJSONObject(it).getString("package") == "org.example.app" })
   assertFalse(result.getBoolean("truncated"))
   assertThrows(IllegalArgumentException::class.java) { service.features.apps.command("list", JSONObject().put("shell", "id")) }
   assertThrows(IllegalArgumentException::class.java) { service.features.apps.command("icon", JSONObject().put("package", "../icon.png")) }
   assertThrows(IllegalArgumentException::class.java) { service.features.apps.command("icon", JSONObject().put("package", "org.example.app").put("path", "/data")) }
   assertThrows(IllegalArgumentException::class.java) { service.features.apps.requireApp("+org.example.app") }
   assertThrows(IllegalStateException::class.java) { service.features.apps.requireApp("org.example.missing") }
  } finally { controller.destroy(); shadowOf(Looper.getMainLooper()).idle() }
 }
 @Test fun phoneIconsAreBoundedPngsFromAnInstalledLauncherApp() {
  val controller = Robolectric.buildService(CompanionService::class.java).create(); val service = controller.get()
  try {
   service.getSharedPreferences("settings", 0).edit().putBoolean("enable.apps", true).commit()
   shadowOf(service.packageManager).setApplicationIcon(service.packageName, android.graphics.drawable.ColorDrawable(android.graphics.Color.BLUE))
   val result = service.features.apps.command("icon", JSONObject().put("package", service.packageName))
   assertEquals(service.packageName, result.getString("package"))
   val icon = result.getJSONObject("icon")
   assertEquals("image/png", icon.getString("mime"))
   assertEquals(64, icon.getInt("width")); assertEquals(64, icon.getInt("height"))
   val bytes = android.util.Base64.decode(icon.getString("data"), android.util.Base64.NO_WRAP)
   assertTrue(bytes.isNotEmpty() && bytes.size <= 24576)
  } finally { controller.destroy(); shadowOf(Looper.getMainLooper()).idle() }
 }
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
   assertThrows(IllegalStateException::class.java) { target.startPhoneInput("camera", "ab".repeat(16)) }
   assertThrows(IllegalStateException::class.java) { target.remoteInput("tap", "{}") }
   assertThrows(IllegalStateException::class.java) { target.wakeAndDismiss() }
   assertThrows(IllegalStateException::class.java) { target.mediaOutputs() }
   assertThrows(IllegalStateException::class.java) { target.selectMediaOutput("a".repeat(32)) }
   assertThrows(IllegalStateException::class.java) { target.openChannel("1234abcd") }
   assertThrows(IllegalStateException::class.java) { target.stop("1234abcd") }
   assertThrows(IllegalStateException::class.java) { target.openDesktop("1234abcd") }
   assertThrows(IllegalStateException::class.java) { target.launchDesktopApp("1234abcd", "com.android.settings") }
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
