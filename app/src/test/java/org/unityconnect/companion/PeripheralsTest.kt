package org.unityconnect.companion

import android.Manifest
import android.app.NotificationManager
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PeripheralsTest {
 @Test fun sharingReportsConnectedHeadsetsAndSettingsRequestsStayDeviceSpecific() {
  val app = RuntimeEnvironment.getApplication()
  shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.BLUETOOTH_CONNECT)
  val adapter = app.getSystemService(BluetoothManager::class.java).adapter
  shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
  val headset = adapter.getRemoteDevice("11:22:33:44:55:66").also { shadowOf(it).setName("Test headphones") }
  val proxy = Shadow.newInstanceOf(BluetoothA2dp::class.java)
  shadowOf(proxy).addDevice(headset, BluetoothProfile.STATE_CONNECTED)
  shadowOf(adapter).setProfileProxy(BluetoothProfile.A2DP, proxy)
  val controller = Robolectric.buildService(CompanionService::class.java).create()
  val service = controller.get()
  try {
   TestConnection(service).use { connection ->
    val feature = service.features.peripherals
    assertEquals("disabled", feature.capability().getString("status"))
    assertTrue(service.features.capabilities().length() <= 40)
    connection.lan.send(JSONObject().put("type", "capabilities").put("capabilities", JSONArray()
     .put(cap("lock")).put(cap("peripherals"))))
    connection.await { service.connection.desktopAvailable("peripherals") }
    val main = shadowOf(Looper.getMainLooper())
    main.idle()
    assertFalse(connection.lan.messages.any { it.optString("feature") == "peripherals" })
    service.getSharedPreferences("settings", 0).edit().putBoolean("enable.peripherals", true).commit()
    service.features.publish()
    connection.await {
     main.idle()
     feature.inventory().devices.any { it.name == "Test headphones" }
    }
    feature.command("refresh", JSONObject())
    val report = connection.lan.next { it.optString("feature") == "peripherals" &&
     it.optJSONObject("data")?.toString()?.contains("Test headphones") == true }
    val device = report.getJSONObject("data").getJSONArray("devices").getJSONObject(0)
    assertEquals("bluetooth", device.getString("transport"))
    assertFalse(report.toString().contains(headset.address))
    assertEquals(2, feature.capability().getInt("revision"))
    assertTrue(runCatching { feature.command("bluetooth_disconnect", JSONObject().put("id", device.getString("id"))) }.isFailure)
    assertEquals("disabled", service.features.phoneConnectivity.capability().getString("status"))
    feature.command("headset_settings", JSONObject().put("id", device.getString("id")))
    val manager = app.getSystemService(NotificationManager::class.java)
    assertTrue(manager.activeNotifications.any { it.tag == "peripherals" && it.notification.contentIntent != null })
    assertTrue(runCatching { feature.command("headset_settings", JSONObject().put("id", "ab".repeat(16))) }.isFailure)
   }
  } finally { controller.destroy(); shadowOf(Looper.getMainLooper()).idle() }
 }

 @Test fun bluetoothSnapshotsCarryOnlyExplicitControlsAndStayCompatible() {
  val headset = Peripheral("ab".repeat(16), "Headset", "audio", "bluetooth", connected = false, paired = true,
   linkControl = true, profiles = mapOf("media" to true, "calls" to false))
  val inventory = PeripheralInventory("Phone", listOf(headset), control = true, scan = true)
  assertTrue(Peripherals.fromJson(inventory.json(extended = false, controls = false)).devices.isEmpty())
  val readOnly = Peripherals.fromJson(inventory.json(extended = true, controls = false))
  assertFalse(readOnly.control)
  assertTrue(readOnly.devices.single().profiles.isEmpty())
  val authorized = Peripherals.fromJson(inventory.json(extended = true, controls = true))
  assertTrue(authorized.control)
  assertTrue(authorized.devices.single().linkControl)
  assertEquals(mapOf("media" to true, "calls" to false), authorized.devices.single().profiles)
 }
}
