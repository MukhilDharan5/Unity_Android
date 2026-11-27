package org.unityconnect.companion

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.InputDevice
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

internal data class Peripheral(
 val id: String, val name: String, val kind: String, val transport: String,
 val mode: String = "", val bluetoothAddress: String? = null, val connected: Boolean? = null,
 val paired: Boolean? = null, val linkControl: Boolean = false, val modes: List<String> = emptyList(),
 val profiles: Map<String, Boolean> = emptyMap()
) {
 val bluetoothAudio get() = kind == "audio" && transport == "bluetooth"
 fun json(extended: Boolean, controls: Boolean) =
  JSONObject().put("id", id).put("name", name).put("kind", kind).put("transport", transport).apply {
   if (extended) {
    connected?.let { put("connected", it) }; paired?.let { put("paired", it) }
    if (mode.isNotEmpty()) put("mode", mode)
    if (controls) {
     if (linkControl) put("link_control", true)
     if (modes.isNotEmpty()) put("modes", JSONArray(modes))
     if (profiles.isNotEmpty()) put("profiles", JSONObject(profiles))
    }
   }
  }
}

internal data class PeripheralInventory(
 val name: String, val devices: List<Peripheral>, val partial: Boolean = false,
 val control: Boolean = false, val scan: Boolean = false
) {
 fun json(extended: Boolean, controls: Boolean): JSONObject {
  val visible = if (extended) devices else devices.filter {
   it.kind != "bluetooth" && (it.paired == null || it.connected == true)
  }
  return JSONObject().put("name", name).put("devices", JSONArray(visible.map { it.json(extended, controls) })).apply {
   if (extended) put("control", controls && control).put("scan", controls && scan)
  }
 }
}

internal object Peripherals {
 private const val LIMIT = 64
 private val kinds = setOf("audio", "keyboard", "mouse", "webcam", "storage", "bluetooth")
 private val transports = setOf("bluetooth", "usb", "wired", "external")
 val modes = listOf("media", "calls", "media_calls", "off")
 val profiles = listOf("media", "calls", "le_audio")
 val controlActions = setOf("bluetooth_connect", "bluetooth_disconnect", "bluetooth_scan", "headset_profile")
 private fun displayName(name: String?, fallback: String) =
  Protocol.text(name.orEmpty().filterNot(Char::isISOControl).trim(), 256).ifBlank { fallback }
 private fun address(value: String?) = value?.uppercase(Locale.ROOT)?.takeIf(BluetoothAdapter::checkBluetoothAddress)
 private fun id(kind: String, key: String) =
  UUID.nameUUIDFromBytes("$kind\u0000$key".toByteArray()).toString().replace("-", "")
 fun bluetoothId(address: String) = id("bluetooth", address.uppercase(Locale.ROOT))
 fun bluetoothName(device: BluetoothDevice) = displayName(deviceName(device), "Bluetooth device")
 fun bluetoothKind(device: BluetoothDevice): String {
  val type = try { device.bluetoothClass?.deviceClass ?: 0 } catch (_: SecurityException) { 0 }
  return when {
   type in setOf(BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET, BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
    BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE, BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
    BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO, BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO) -> "audio"
   type and 0x1f40 == 0x0540 -> "keyboard"
   type and 0x1f80 == 0x0580 -> "mouse"
   else -> "bluetooth"
  }
 }

 private fun UsbDevice.hasClass(type: Int) = deviceClass == type ||
  (0 until interfaceCount).any { getInterface(it).interfaceClass == type }

 fun phone(context: Context, bluetoothAudio: List<BluetoothDevice> = emptyList()): PeripheralInventory {
  val name = displayName(runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull(),
   displayName(Build.MODEL, "Phone"))
  val usb = runCatching { context.getSystemService(UsbManager::class.java)?.deviceList?.values.orEmpty() }.getOrDefault(emptyList())
  val bluetoothAllowed = BluetoothSupport.allowed(context)
  val bonded = if (bluetoothAllowed) try {
   BluetoothSupport.adapter(context)?.bondedDevices.orEmpty().mapNotNull { device ->
    val label = deviceName(device) ?: return@mapNotNull null
    device.address to label
   }
  } catch (_: SecurityException) { emptyList() } else emptyList()
  fun matchingBluetoothAddress(label: String) = bonded.singleOrNull { it.second.equals(label, ignoreCase = true) }?.first
  val devices = linkedMapOf<String, Peripheral>()
  fun add(kind: String, transport: String, key: String, name: String, address: String? = null) {
   val id = if (address != null) bluetoothId(address) else id(kind, "$transport\u0000$key")
   devices.putIfAbsent(id, Peripheral(id, name, kind, transport, bluetoothAddress = address))
  }

  for (device in usb) {
   if (device.hasClass(UsbConstants.USB_CLASS_VIDEO)) {
    add("webcam", "usb", device.deviceName, displayName(device.productName, "USB webcam"))
   }
   if (device.hasClass(UsbConstants.USB_CLASS_MASS_STORAGE)) {
    add("storage", "usb", device.deviceName, displayName(device.productName, "USB storage"))
   }
  }
  val input = context.getSystemService(InputManager::class.java)
  for (inputId in input?.inputDeviceIds ?: intArrayOf()) {
   val device = input?.getInputDevice(inputId) ?: continue
   if (device.isVirtual || !device.isExternal) continue
   val usbMatch = usb.any { it.vendorId == device.vendorId && it.productId == device.productId }
   val btAddress = if (usbMatch) null else matchingBluetoothAddress(device.name)
   val transport = when {
    usbMatch -> "usb"
    btAddress != null -> "bluetooth"
    else -> "external"
   }
   val key = btAddress ?: device.descriptor
   if (device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
    add("keyboard", transport, key, displayName(device.name, "Keyboard"), btAddress)
   }
   if (device.supportsSource(InputDevice.SOURCE_MOUSE) && !device.supportsSource(InputDevice.SOURCE_TOUCHPAD)) {
    add("mouse", transport, key, displayName(device.name, "Mouse"), btAddress)
   }
  }
  if (bluetoothAllowed) for (device in bluetoothAudio) {
   val btAddress = address(device.address) ?: continue
   add("audio", "bluetooth", btAddress, displayName(deviceName(device), "Bluetooth headset"), btAddress)
  }
  val outputs = runCatching { context.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
  for (device in outputs.orEmpty()) {
   when (device.type) {
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET ->
     add("audio", "wired", device.id.toString(), if (device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET) "Wired headset" else "Wired headphones")
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE ->
     add("audio", "usb", device.address.ifBlank { device.id.toString() }, displayName(device.productName?.toString(), "USB audio"))
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_HEARING_AID,
    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> {
     val label = displayName(device.productName?.toString(), "Bluetooth headset")
     val btAddress = address(device.address) ?: matchingBluetoothAddress(label)
     // Some audio ports omit the address even when a profile reports it.
     if (btAddress != null || devices.values.none { it.bluetoothAudio && it.name == label }) {
      add("audio", "bluetooth", btAddress ?: label, label, btAddress)
     }
    }
   }
  }
  return PeripheralInventory(name, devices.values.sortedWith(compareBy({ it.kind }, { it.name }, { it.id })).take(LIMIT))
 }

 private fun deviceName(device: BluetoothDevice) = try {
  (if (Build.VERSION.SDK_INT >= 30) device.alias else null) ?: device.name
 } catch (_: SecurityException) { null }

 fun fromJson(data: JSONObject, localBluetooth: Boolean = false): PeripheralInventory {
  val devices = data.getJSONArray("devices")
  require(devices.length() <= LIMIT)
  val rows = (0 until devices.length()).map { index ->
   val row = devices.getJSONObject(index)
   val id = row.getString("id"); val kind = row.getString("kind"); val transport = row.getString("transport")
   require(Protocol.validId(id) && kind in kinds && transport in transports)
   val choices = row.optJSONArray("modes")
   val availableModes = (0 until (choices?.length() ?: 0)).mapNotNull { choices?.optString(it)?.takeIf(modes::contains) }.distinct()
   val permissions = row.optJSONObject("profiles")
   val profileStates = profiles.mapNotNull { profile -> (permissions?.opt(profile) as? Boolean)?.let { profile to it } }.toMap()
   Peripheral(id, displayName(row.getString("name"), "Accessory"), kind, transport,
    row.optString("mode").takeIf(modes::contains).orEmpty(), if (localBluetooth) address(row.optString("address")) else null,
    connected = row.opt("connected") as? Boolean, paired = row.opt("paired") as? Boolean,
    linkControl = row.optBoolean("link_control"), modes = availableModes, profiles = profileStates)
  }
  require(rows.map { it.id }.toSet().size == rows.size)
  return PeripheralInventory(displayName(data.optString("name"), "Laptop"), rows, data.optBoolean("partial"),
   data.optBoolean("control"), data.optBoolean("scan"))
 }

 fun settingsIntent(context: Context, device: Peripheral? = null): Intent {
  val general = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
  val manager = context.packageManager
  val settings = manager.resolveActivity(general, PackageManager.MATCH_SYSTEM_ONLY)?.activityInfo ?: return general
  general.setPackage(settings.packageName)
  val address = device?.bluetoothAddress?.takeIf { BluetoothSupport.allowed(context) } ?: return general
  // AOSP offers a device details screen. OEMs may only expose the public settings action.
  val details = Intent("com.android.settings.BLUETOOTH_DEVICE_DETAIL_SETTINGS").setPackage(settings.packageName)
   .putExtra(":settings:show_fragment_args", Bundle().apply { putString("device_address", address) })
  val activity = manager.resolveActivity(details, PackageManager.MATCH_SYSTEM_ONLY)?.activityInfo
  return if (activity?.exported == true && (activity.permission == null ||
    context.checkSelfPermission(activity.permission) == PackageManager.PERMISSION_GRANTED)) details else general
 }
}

internal class PhonePeripherals(service: CompanionService) : Module(service, "peripherals") {
 private val main = Handler(Looper.getMainLooper())
 val bluetooth by lazy { PhoneBluetooth(service, service.features.privileged) { publish(); service.uiChanged() } }
 private var lastPublished = ""
 private val poll = object : Runnable {
  override fun run() {
   if (!sharing() || !service.connection.ready) { lastPublished = ""; return }
   bluetooth.refresh(); publish()
   main.postDelayed(this, 6_000)
  }
 }

 fun sharing() = enabled()
 private fun remoteControl() = sharing() && service.getSharedPreferences("settings", 0).getBoolean("enable.peripheral_control", false)
 override fun capability() = status(reason = "Share connected accessories with compatible computers").put("revision", 2)
 fun inventory() = bluetooth.merge(Peripherals.phone(service, service.features.phoneConnectivity.connectedAudioDevices()))
 fun watch() { main.removeCallbacks(poll); main.post(poll) }
 fun stop() { main.post { main.removeCallbacks(poll); lastPublished = "" } }
 fun close() { stop(); bluetooth.close() }
 fun peerReady() { main.post { if (sharing()) bluetooth.refresh(); publish(force = true) } }

 private fun publish(force: Boolean = false): Boolean {
  if (!sharing() || !service.connection.desktopOffersPeripherals()) return false
  val inventory = inventory()
  val snapshot = inventory.json(extended = true, controls = remoteControl())
  val text = snapshot.toString()
  if (!force && text == lastPublished) return true
  val sent = service.connection.sendPeripherals(inventory.json(extended = false, controls = false), snapshot)
  if (sent) lastPublished = text
  return sent
 }

 override fun command(action: String, data: JSONObject): JSONObject {
  if (action in Peripherals.controlActions) {
   check(remoteControl()) { "Allow paired computers to control Bluetooth in Unity on the phone" }
   val reason = bluetooth.control(action, data, ::remoteControl)
   return onMain { publish(force = true); JSONObject().put("reason", reason) }
  }
  return onMain {
  check(sharing()) { "Enable Connected devices in Unity on your phone" }
  when (action) {
   "refresh" -> {
    require(data.length() == 0)
    check(publish(force = true)) { "Could not send the phone device list. Try refreshing again." }
    JSONObject().put("reason", "Phone device list refreshed")
   }
   "headset_settings" -> {
    val id = data.getString("id")
    require(data.length() == 1 && Protocol.validId(id))
    val device = inventory().devices.firstOrNull { it.id == id && it.bluetoothAudio }
     ?: error("This Bluetooth headset is no longer connected. Refresh the device list.")
    val manager = service.getSystemService(NotificationManager::class.java)
    check(manager.areNotificationsEnabled() && manager.getNotificationChannel("unity.actions")?.importance != NotificationManager.IMPORTANCE_NONE) {
     "Allow Unity’s Phone actions notifications or open Bluetooth settings on your phone."
    }
    val settings = Peripherals.settingsIntent(service, device).setIdentifier("unity.peripherals.${device.id}")
    val intent = PendingIntent.getActivity(service, 390, settings,
     PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    manager.notify("peripherals", 0, Notification.Builder(service, "unity.actions")
     .setSmallIcon(R.drawable.ic_unity_symbolic).setContentTitle(device.name)
     .setContentText("Tap to change Media audio and Phone calls in Bluetooth settings.")
     .setContentIntent(intent).setAutoCancel(true).build())
    JSONObject().put("reason", "Tap the headset notification on your phone to open Bluetooth settings.")
   }
   else -> error("Unsupported connected devices action")
  }
  }
 }
}
