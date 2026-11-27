package org.unityconnect.companion

import android.content.pm.PackageManager
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhoneInputTest {
 @Test fun sensorServicesRequireLocalConsentInAdditionToAndroidPermission() {
  val app = org.robolectric.RuntimeEnvironment.getApplication()
  shadowOf(app).grantPermissions(android.Manifest.permission.CAMERA)
  val controller = Robolectric.buildService(CompanionService::class.java).create()
  val service = controller.get()
  shadowOf(service.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
  try {
   service.getSharedPreferences("settings", 0).edit().putBoolean("enable.camera", true).commit()
   TestConnection(service, true).use { fixture ->
    val id = "78".repeat(16)
    fixture.lan.send(JSONObject().put("type", "command").put("id", id).put("feature", "camera").put("action", "start").put("data", request(id)))
    fixture.await { service.features.camera.pendingId() == id }
    assertFalse(service.features.camera.authorized(id))
    assertThrows(IllegalStateException::class.java) { service.features.camera.launch(id) }
    service.features.camera.authorizeOnce(id)
    assertTrue(service.features.camera.authorized(id))
    shadowOf(app).denyPermissions(android.Manifest.permission.CAMERA)
    assertFalse(service.features.camera.authorized(id))
   }
  } finally { controller.destroy() }
 }
 @Test fun appUpdatesResumeTheSavedConnectionButRespectExplicitDisconnect() {
  val app = org.robolectric.RuntimeEnvironment.getApplication()
  val receiver = CompanionUpdateReceiver()
  val update = android.content.Intent(android.content.Intent.ACTION_MY_PACKAGE_REPLACED)
  receiver.onReceive(app, update)
  assertNull(shadowOf(app).nextStartedService)
  Computers(app).save(Computer("ab".repeat(32), "192.168.50.20"))
  receiver.onReceive(app, update)
  assertEquals(CompanionService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
  app.getSharedPreferences("settings", 0).edit().putBoolean("connection_wanted", false).commit()
  receiver.onReceive(app, update)
  assertNull(shadowOf(app).nextStartedService)
 }
 @Test fun rememberedConsentBelongsToOneComputerAndOneSensor() {
  val app = org.robolectric.RuntimeEnvironment.getApplication()
  val trust = PhoneInputTrust(app)
  val first = "ab".repeat(32); val second = "cd".repeat(32)
  assertFalse(trust.allowed("camera", first))
  trust.set("camera", first, true)
  assertTrue(trust.allowed("camera", first))
  assertFalse(trust.allowed("camera", second))
  assertFalse(trust.allowed("microphone", first))
  trust.set("microphone", first, true)
  trust.set("camera", second, true)
  trust.forget(first)
  assertFalse(trust.allowed("camera", first)); assertFalse(trust.allowed("microphone", first))
  assertTrue(trust.allowed("camera", second))
  assertThrows(IllegalArgumentException::class.java) { trust.set("camera", "bad", true) }
 }
 @Test fun trustedCameraStartsWithoutApprovalAndRevocationCancelsThePendingStart() {
  val app = org.robolectric.RuntimeEnvironment.getApplication()
  shadowOf(app).grantPermissions(android.Manifest.permission.CAMERA, android.Manifest.permission.RECORD_AUDIO)
  val controller = Robolectric.buildService(CompanionService::class.java).create()
  val service = controller.get()
  val main = shadowOf(android.os.Looper.getMainLooper())
  shadowOf(service.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
  shadowOf(service.packageManager).setSystemFeature(PackageManager.FEATURE_MICROPHONE, true)
  try {
   service.getSharedPreferences("settings", 0).edit().putBoolean("enable.camera", true).putBoolean("enable.microphone", true).commit()
   val trust = PhoneInputTrust(service); val pin = "ab".repeat(32)
   trust.set("camera", pin, true)
   TestConnection(service, true).use { fixture ->
    val camera = "12".repeat(16); val microphone = "34".repeat(16)
    fixture.lan.send(JSONObject().put("type", "command").put("id", camera).put("feature", "camera").put("action", "start").put("data", request(camera)))
    fixture.await { service.features.camera.pendingId() == camera }; main.idle()
    assertEquals(PhoneCameraService::class.java.name, shadowOf(service).nextStartedService.component!!.className)
    val notifications = service.getSystemService(android.app.NotificationManager::class.java)
    assertFalse(notifications.activeNotifications.any { it.id == 741 })
    fixture.lan.send(JSONObject().put("type", "command").put("id", microphone).put("feature", "microphone").put("action", "start").put("data", request(microphone)))
    fixture.await { service.features.microphone.pendingId() == microphone }; main.idle()
    assertTrue(notifications.activeNotifications.any { it.id == 742 })
    trust.set("camera", pin, false); service.features.camera.settingsChanged()
    assertNull(service.features.camera.pendingId())
    assertEquals(microphone, service.features.microphone.pendingId())
    assertThrows(IllegalStateException::class.java) { service.features.camera.launch(camera) }
   }
  } finally { controller.destroy() }
 }
 private fun request(id: String = "ab".repeat(16)) = JSONObject().put("version", 1).put("request_id", id)
  .put("token", "cd".repeat(32)).put("facing", "back").put("rate", 48000).put("channels", 1).put("frames", 480).put("format", "s16le")
 @Test fun sensorRequestsAreBoundedAndCannotSupplyDevicePathsOrRecordingFormats() {
  InputRequest.parse(request())
  for ((key, value) in listOf("request_id" to "../id", "token" to "short", "facing" to "external", "rate" to 192000,
   "channels" to 8, "frames" to 100000, "version" to 2, "format" to "mp3", "device" to "/dev/video0")) {
   assertThrows(IllegalArgumentException::class.java) { InputRequest.parse(request().put(key, value)) }
  }
 }
 @Test fun cameraPlanesPreservePaddedRowsAndSharedChromaPixelStrides() {
  val y = ByteBuffer.wrap(byteArrayOf(99, 1, 2, 3, 4, 88, 88, 5, 6, 7, 8)).apply { position(1) }
  val uv = byteArrayOf(21, 11, 22, 12)
  val u = ByteBuffer.wrap(uv).apply { position(1) }
  val v = ByteBuffer.wrap(uv)
  val packed = cameraNv21(4, 2, listOf(Triple(y, 6, 1), Triple(u, 4, 2), Triple(v, 4, 2)))
  assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 21, 11, 22, 12), packed)
  assertEquals(1, y.position()); assertEquals(1, u.position())
  assertThrows(IllegalArgumentException::class.java) { cameraNv21(4, 4, listOf(Triple(y, 6, 1), Triple(u, 4, 2), Triple(v, 4, 2))) }
 }
 @Test fun sensorsRemainOffUntilApprovalAndTheirLifecyclesAreIndependent() {
  val controller = Robolectric.buildService(CompanionService::class.java).create()
  val service = controller.get()
  shadowOf(service.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
  shadowOf(service.packageManager).setSystemFeature(PackageManager.FEATURE_MICROPHONE, true)
  try {
   assertEquals("disabled", service.features.camera.capability().getString("status"))
   assertEquals("disabled", service.features.microphone.capability().getString("status"))
   service.getSharedPreferences("settings", 0).edit().putBoolean("enable.camera", true).putBoolean("enable.microphone", true).commit()
   assertEquals("user_action_required", service.features.camera.capability().getString("status"))
   TestConnection(service, true).use { fixture ->
    fun send(feature: String, id: String) = fixture.lan.send(JSONObject().put("type", "command").put("id", id)
     .put("feature", feature).put("action", "start").put("data", request(id)))
    val camera = "ab".repeat(16); val microphone = "ef".repeat(16)
    send("camera", camera); fixture.await { service.features.camera.pendingId() == camera }
    send("microphone", microphone); fixture.await { service.features.microphone.pendingId() == microphone }
    assertFalse(service.features.camera.active()); assertFalse(service.features.microphone.active())
    service.features.camera.command("stop", JSONObject().put("request_id", "01".repeat(16)))
    assertEquals(camera, service.features.camera.pendingId())
    service.features.camera.stop(camera, "Phone camera sharing declined")
    val failure = fixture.lan.next { it.optString("id") == camera && it.optString("type") == "result" }
    assertFalse(failure.getBoolean("ok")); assertEquals("Phone camera sharing declined", failure.getString("error"))
    assertEquals(microphone, service.features.microphone.pendingId())
    fixture.bluetooth.disconnect(); Thread.sleep(50)
    assertEquals(microphone, service.features.microphone.pendingId())
    fixture.lan.disconnect(); fixture.await { service.features.microphone.pendingId() == null }
    assertFalse(service.features.microphone.active())
   }
  } finally { controller.destroy() }
 }
 @Test fun olderPeersDoNotReceiveUnknownSensorCapabilities() {
  val controller = Robolectric.buildService(CompanionService::class.java).create()
  try {
   val features = controller.get().features
   fun ids(inputs: Boolean) = features.capabilities(inputsSupported = inputs).let { array -> (0 until array.length()).map { array.getJSONObject(it).getString("id") } }
   assertFalse(ids(false).contains("camera")); assertFalse(ids(false).contains("microphone"))
   assertTrue(ids(true).containsAll(listOf("camera", "microphone")))
  } finally { controller.destroy() }
 }
}
