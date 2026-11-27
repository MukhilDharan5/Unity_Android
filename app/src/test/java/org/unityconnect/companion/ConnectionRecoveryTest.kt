package org.unityconnect.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConnectionRecoveryTest {
 private val pin = "ab".repeat(32)
 private val nextPin = "cd".repeat(32)
 private fun snapshot(revision: Long = 1, tls: String = pin, host: String = "192.0.2.20", port: Int = 1764) = JSONObject()
  .put("version", 1).put("kind", "snapshot").put("origin", "desktop").put("revision", revision)
  .put("encrypted", true).put("tls", "TLSv1.3").put("tls_fingerprint", tls)
  .put("lan_endpoints", JSONArray().put(JSONObject().put("host", host).put("port", port)))
  .put("bluetooth_addresses", JSONArray().put("AA:BB:CC:DD:EE:FF"))
 private fun event(data: JSONObject) = JSONObject().put("type", "event").put("feature", ConnectionMetadata.FEATURE).put("data", data)

 @Test fun authorizedPinsAndAddressesSurviveRestartAndCannotBeRolledBack() {
  val context = RuntimeEnvironment.getApplication() as Context
  val metadata = ConnectionMetadata(context, pin)
  assertEquals(setOf(pin), metadata.fingerprints())
  assertTrue(metadata.receive(snapshot(1)))
  assertTrue(metadata.receive(snapshot(2, nextPin)))
  val paths = NetworkPaths(context, pin); paths.receive(snapshot(2, nextPin))
  assertEquals(setOf(pin, nextPin), ConnectionMetadata(context, pin).fingerprints())
  assertEquals("AA:BB:CC:DD:EE:FF", ConnectionMetadata(context, pin).bluetoothAddress("11:22:33:44:55:66"))
  assertEquals(LanAddress("192.0.2.20", 1764), NetworkPaths(context, pin).candidates("old.invalid", 17161).first())
  metadata.confirm("ef".repeat(32)); assertEquals(setOf(pin, nextPin), metadata.fingerprints())
  metadata.confirm(nextPin)
  assertEquals(setOf(nextPin), ConnectionMetadata(context, pin).fingerprints())
  assertFalse(metadata.receive(snapshot(1)))
  assertEquals(setOf(nextPin), metadata.fingerprints())
  assertThrows(IllegalArgumentException::class.java) { metadata.receive(snapshot(2, pin)) }
  assertEquals(2, metadata.revision())
  for (bad in listOf(snapshot(3, pin).put("encrypted", false), snapshot(3, "not-a-pin"),
   snapshot(3, pin, "evil.example"), snapshot(3, pin).put("bluetooth_addresses", JSONArray().put("bad")))) {
   assertThrows(IllegalArgumentException::class.java) { metadata.receive(bad) }
   assertEquals(setOf(nextPin), metadata.fingerprints())
  }
  assertEquals(setOf("ef".repeat(32)), ConnectionMetadata(context, "ef".repeat(32)).fingerprints())
  ConnectionMetadata.forget(context, pin)
  assertEquals(setOf(pin), ConnectionMetadata(context, pin).fingerprints())
  assertEquals(LanAddress("old.invalid", 17161), NetworkPaths(context, pin).candidates("old.invalid", 17161).first())
 }

 @Test fun coreRecoveryWorksWithConnectivityFeatureDisabledAndAcknowledgesDurableUpdates() {
  val controller = Robolectric.buildService(CompanionService::class.java).create()
  val service = controller.get()
  try { TestConnection(service, true, savedHost = "").use { fixture ->
   service.getSharedPreferences("settings", 0).edit().putBoolean("enable.connectivity", false).commit()
   fixture.bluetooth.send(event(snapshot(2)))
   val ack = fixture.bluetooth.next { it.optString("feature") == ConnectionMetadata.FEATURE && it.getJSONObject("data").optString("kind") == "ack" }
   assertEquals(2, ack.getJSONObject("data").getLong("revision"))
   assertEquals(2, ConnectionMetadata(service, pin).revision())
   fixture.await { service.connection.lanEndpointLabel == "192.0.2.20:1764" }
   assertFalse(fixture.bluetooth.closed)
   val attempts = fixture.lanAttempts.get()
   fixture.bluetooth.send(event(snapshot(2)))
   fixture.lan.send(event(snapshot(1, host = "192.0.2.99")))
   Thread.sleep(100)
   assertEquals(attempts, fixture.lanAttempts.get())
   assertEquals("192.0.2.20:1764", service.connection.lanEndpointLabel)
   fixture.rejectBluetooth = true; fixture.bluetooth.disconnect()
   fixture.await { service.connection.transportLabel == "Wi-Fi / LAN" }
   fixture.lan.send(event(snapshot(2).put("phone_update", "00".repeat(16))))
   service.connection.networkChanged()
   val request = fixture.lan.next { it.optString("feature") == ConnectionMetadata.FEATURE && it.getJSONObject("data").optString("kind") == "network_changed" }
   assertEquals("phone", request.getJSONObject("data").getString("origin"))
   assertTrue(Protocol.validId(request.getJSONObject("data").getString("update_id")))
   assertTrue(service.connection.ready)
  } } finally { controller.destroy() }
 }

 @Test fun lanRemainsUsableAndRecoversMissingBluetoothWithAFullOrdinaryQueue() {
  val controller = Robolectric.buildService(CompanionService::class.java).create()
  val service = controller.get()
  val blocked = java.util.concurrent.CountDownLatch(1)
  val resume = java.util.concurrent.CountDownLatch(1)
  try { TestConnection(service, true, savedHost = "192.0.2.20", savedBluetooth = "").use { fixture ->
   val lan = fixture.lan
   lan.send(event(snapshot(1).put("encrypted", false)))
   lan.send(event(snapshot(2).put("bluetooth_addresses", JSONArray())))
   lan.next { it.optString("feature") == ConnectionMetadata.FEATURE && it.getJSONObject("data").optLong("revision") == 2L }
   assertEquals(1, fixture.lanAttempts.get())
   assertEquals(0, fixture.attempts.get())

   fun ordinary() = service.connection.send(JSONObject().put("type", "event").put("feature", "files").put("data", JSONObject()))
   lan.beforeWrite = { message ->
    if (message.optString("feature") == "files") { blocked.countDown(); check(resume.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
   }
   assertTrue(ordinary()); assertTrue(blocked.await(5, java.util.concurrent.TimeUnit.SECONDS))
   var queued = 0
   while (ordinary()) queued++
   assertTrue(queued > 0)
   lan.send(event(snapshot(3, port = 17161)))
   fixture.await { service.connection.transportLabel == "Bluetooth + Wi-Fi / LAN" }
   assertEquals(1, fixture.attempts.get())
   assertFalse(lan.closed)
   resume.countDown()
   lan.next { it.optString("feature") == "files" } // The write already in progress completes first.
   val next = lan.next { it.optString("feature") in listOf("files", ConnectionMetadata.FEATURE) }
   assertEquals(ConnectionMetadata.FEATURE, next.getString("feature"))
   assertEquals(3, next.getJSONObject("data").getInt("revision"))
  } } finally { resume.countDown(); controller.destroy() }
 }

 @Test fun tlsRotationMigratesOneRadioAtATimeAndRetiresTheOldPinAfterConfirmation() {
  val controller = Robolectric.buildService(CompanionService::class.java).create()
  val service = controller.get()
  service.connection.stop()
  val computers = Computers(service)
  computers.save(Computer(pin, "192.0.2.20", 1764, "both", "AA:BB:CC:DD:EE:FF"))
  val lan = TestConnection.Peer().apply { fingerprint = pin }
  val bt = TestConnection.Peer().apply { fingerprint = pin }
  val opened = java.util.concurrent.CopyOnWriteArrayList<String>()
  val connection = Connection(service, { "ef".repeat(32) }, {}, { endpoint, opening ->
   opened.add(if (endpoint.bluetooth) "bt" else "lan")
   (if (endpoint.bluetooth) bt else lan).channel().also(opening)
  })
  service.connection = connection
  fun await(test: () -> Boolean) {
   val end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(6)
   while (!test()) { check(System.nanoTime() < end) { "TLS migration timed out" }; Thread.sleep(10) }
  }
  val btHadLanFallback = java.util.concurrent.atomic.AtomicBoolean(false)
  try {
   connection.start(); await { connection.transportLabel == "Bluetooth + Wi-Fi / LAN" }
   lan.fingerprint = nextPin; bt.fingerprint = nextPin
   bt.onClose = { btHadLanFallback.set(!lan.closed && opened.count { it == "lan" } == 2) }
   bt.send(event(snapshot(1, nextPin)))
   await { opened.count { it == "lan" } == 2 && opened.count { it == "bt" } == 2 && connection.transportLabel == "Bluetooth + Wi-Fi / LAN" }
   assertTrue(btHadLanFallback.get())
   assertEquals(setOf(nextPin), ConnectionMetadata(service, pin).fingerprints())
   assertEquals(pin, computers.selected()) // Permissions and credentials keep their stable owner.
  } finally { connection.stop(); controller.destroy() }
 }

 @Test fun fallbackUpdateCancelsAnOpeningSocketWithStaleConnectionDetails() {
  val controller = Robolectric.buildService(CompanionService::class.java).create()
  val service = controller.get(); service.connection.stop()
  Computers(service).save(Computer(pin, "192.0.2.10", 17161, "both", "AA:BB:CC:DD:EE:FF"))
  val bt = TestConnection.Peer(); val lan = TestConnection.Peer()
  val openingOld = java.util.concurrent.CountDownLatch(1)
  val cancelled = java.util.concurrent.CountDownLatch(1)
  val destinations = java.util.concurrent.CopyOnWriteArrayList<String>()
  val connection = Connection(service, { "ef".repeat(32) }, {}, { endpoint, opening ->
   if (endpoint.bluetooth) bt.channel().also(opening) else {
    destinations.add(endpoint.host)
    if (destinations.size == 1) {
     opening(java.io.Closeable { cancelled.countDown() }); openingOld.countDown()
     check(cancelled.await(4, java.util.concurrent.TimeUnit.SECONDS)) { "Stale socket was not cancelled" }
     throw java.io.IOException("Old route was cancelled")
    }
    lan.channel().also(opening)
   }
  })
  service.connection = connection
  try {
   connection.start(); assertTrue(openingOld.await(5, java.util.concurrent.TimeUnit.SECONDS))
   val end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
   while (!connection.ready) { check(System.nanoTime() < end); Thread.sleep(10) }
   bt.send(event(snapshot()))
   assertTrue(cancelled.await(3, java.util.concurrent.TimeUnit.SECONDS))
   while (connection.lanEndpointLabel != "192.0.2.20:1764") { check(System.nanoTime() < end); Thread.sleep(10) }
   assertEquals(listOf("192.0.2.10", "192.0.2.20"), destinations.toList())
   assertFalse(bt.closed)
  } finally { connection.stop(); controller.destroy() }
 }
}
