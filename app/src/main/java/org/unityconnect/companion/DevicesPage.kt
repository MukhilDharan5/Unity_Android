package org.unityconnect.companion

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONObject

internal class DevicesPage(
 private val activity: Activity, private val ui: AdwaitaUi, page: LinearLayout,
 private val requestBluetooth: () -> Unit,
 private val requestScan: () -> Unit
) {
 private val laptop = ui.column()
 private val phone = ui.column()
 private val main = Handler(Looper.getMainLooper())
 private var active = false
 private var target: Pair<Connection, String>? = null
 private var laptopInventory: PeripheralInventory? = null
 private var laptopError: String? = null
 private var pending = false
 private var nextQuery = 0L
 private var generation = 0
 private var lastLaptop: Triple<String, PeripheralInventory?, String>? = null
 private var lastPhone: List<Any?>? = null
 private var offlineBluetooth: PhoneBluetooth? = null
 private var offlineShizuku: ShizukuScrcpy? = null
 private var phoneBusy = false
 private val poll = object : Runnable {
  override fun run() {
   if (!active) return
   refresh()
   main.postDelayed(this, 5_000)
  }
 }

 init {
  page.addView(ui.label("Connected accessories on your laptop and phone.", 14f, secondary = true))
  page.addView(ui.button("Refresh devices") { refresh(force = true) }.apply {
   layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = ui.dp(8); bottomMargin = ui.dp(16) }
  })
  page.addView(laptop)
  page.addView(phone)
 }

 fun show(show: Boolean) {
  if (active == show) return
  active = show
  if (show) poll.run() else {
   main.removeCallbacks(poll)
   selectTarget(null)
   phoneBusy = false
  }
 }

 fun refresh(force: Boolean = false) {
  if (!active) return
  phoneBluetooth().refresh()
  renderPhone()
  refreshLaptop(force)
 }

 private fun closeOffline() {
  offlineBluetooth?.close(); offlineBluetooth = null
  offlineShizuku?.close(); offlineShizuku = null
 }
 fun close() { show(false); closeOffline() }

 private fun phoneBluetooth(): PhoneBluetooth {
  CompanionService.instance?.features?.peripherals?.bluetooth?.let {
   closeOffline()
   return it
  }
  offlineBluetooth?.let { return it }
  val context = activity.applicationContext
  val access = ShizukuScrcpy(context, changed = { main.post { if (active) refresh() } }, process = "bluetooth")
  offlineShizuku = access
  return PhoneBluetooth(context, access) { renderPhone() }.also { offlineBluetooth = it }
 }

 fun renderPhone() {
  if (!active) return
  val bluetooth = phoneBluetooth()
  val service = CompanionService.instance
  val inventory = service?.features?.peripherals?.inventory() ?: bluetooth.merge(Peripherals.phone(activity))
  val nearbyAllowed = BluetoothSupport.allowed(activity)
  val signature = listOf(inventory, nearbyAllowed, bluetooth.shizukuAvailable(), bluetooth.error, phoneBusy)
  if (signature != lastPhone) {
   lastPhone = signature
   phone.removeAllViews()
   val card = ui.section(phone, "Phone · ${inventory.name}")
   showDevices(card, inventory, local = true)
   if (!nearbyAllowed) {
    ui.addRow(card, ui.row("Allow Nearby devices", "Show more Bluetooth accessories and open their device settings.",
     R.drawable.ic_shield, action = requestBluetooth).view)
   } else if (!bluetooth.mayScan()) {
    ui.addRow(card, ui.row("Allow Bluetooth discovery", "Find accessories that are in pairing mode.",
     R.drawable.ic_shield, action = requestScan).view)
   } else if (inventory.scan) {
    ui.addRow(card, ui.row("Scan for Bluetooth devices", "Find accessories that are in pairing mode.", R.drawable.ic_link,
     action = { phoneAction(bluetooth, "bluetooth_scan", JSONObject()) }).view)
   }
   if (!bluetooth.shizukuAvailable()) {
    ui.addRow(card, ui.row("Allow Unity in Shizuku", "Enable direct Bluetooth connection and headset controls.",
     R.drawable.ic_shield, action = { runCatching { bluetooth.requestShizuku() }.onFailure { message(it.message) } }).view)
   } else if (bluetooth.error != null) {
    ui.addRow(card, ui.row("Bluetooth controls unavailable", bluetooth.error.orEmpty(), R.drawable.ic_info).view)
   }
   ui.addRow(card, ui.row("Bluetooth settings", "Open Android’s Bluetooth settings.",
    R.drawable.ic_settings, action = { openSettings() }).view)
  }
 }

 fun refreshLaptop(force: Boolean = false) {
  if (!active) return
  val computers = Computers(activity)
  val pin = computers.selected()
  val name = computers.all().firstOrNull { it.fingerprint == pin }?.name
  val connection = CompanionService.instance?.connection
  val sharing = activity.getSharedPreferences("settings", 0).getBoolean("enable.peripherals", false)
  val unavailable = when {
   name == null -> "Pair a laptop in Settings to see its connected devices."
   connection?.selectedReady != true -> "Connect to this laptop to see its devices."
   !sharing -> "Turn on Connected devices below to exchange device lists."
   !connection.desktopAvailable("peripherals") -> "Update Unity on the laptop and enable Connected devices in its Settings."
   else -> null
  }
  selectTarget(if (connection != null && unavailable == null) connection to pin else null)
  val label = laptopInventory?.name ?: name
  renderLaptop(label, unavailable ?: laptopError ?: "Loading connected devices…")
  val peer = target ?: return
  if (pending || !force && SystemClock.elapsedRealtime() < nextQuery) return
  val request = generation
  pending = true
  nextQuery = SystemClock.elapsedRealtime() + 5_000
  fun complete(snapshot: PeripheralInventory?, error: String?) {
   if (!active || request != generation || Computers(activity).selected() != pin ||
    CompanionService.instance?.connection !== peer.first) return
   pending = false
   if (!peer.first.desktopAvailable("peripherals")) {
    refreshLaptop()
    return
   }
   laptopInventory = snapshot
   laptopError = error
   renderLaptop(snapshot?.name ?: name, error ?: "")
  }
  runCatching {
   peer.first.requestResult("peripherals", "refresh") { ok, data, error ->
    val snapshot = if (ok && data != null) runCatching { Peripherals.fromJson(data) }.getOrNull() else null
    complete(snapshot, if (snapshot != null) null else error.ifBlank { "Could not read the laptop’s device list." })
   }
  }.onFailure { complete(null, it.message ?: "Could not read the laptop’s device list.") }
 }

 private fun selectTarget(peer: Pair<Connection, String>?) {
  if (peer == target) return
  target = peer
  generation++
  pending = false
  nextQuery = 0
  laptopInventory = null
  laptopError = null
 }

 private fun renderLaptop(name: String?, message: String) {
  val title = if (name == null) "Laptop" else "Laptop · $name"
  val inventory = laptopInventory
  val signature = Triple(title, inventory, if (inventory == null) message else "")
  if (signature == lastLaptop) return
  lastLaptop = signature
  laptop.removeAllViews()
  val card = ui.section(laptop, title)
  if (inventory == null) ui.addRow(card, ui.row(signature.third, "", R.drawable.ic_computer).view)
  else {
   showDevices(card, inventory)
   if (inventory.scan) {
    val peer = target
    ui.addRow(card, ui.row("Scan for Bluetooth devices", "Find nearby accessories on the laptop.", R.drawable.ic_link,
     action = { laptopAction(peer, "bluetooth_scan", JSONObject()) }).view)
   } else if (!inventory.control && inventory.devices.any { it.transport == "bluetooth" }) {
    ui.addRow(card, ui.row("Laptop Bluetooth controls", "Allow this phone to control Bluetooth in Devices on the laptop.",
     R.drawable.ic_info).view)
   }
  }
 }

 private fun showDevices(card: LinearLayout, inventory: PeripheralInventory, local: Boolean = false) {
  if (inventory.devices.isEmpty()) {
   val text = if (inventory.partial) "No supported accessories detected. The hardware inventory is incomplete." else "No external devices connected."
   ui.addRow(card, ui.row(text, "", R.drawable.ic_info).view)
  }
  for (device in inventory.devices) {
   val (kind, icon) = when (device.kind) {
    "audio" -> "Headphones / audio" to R.drawable.ic_media
    "keyboard" -> "Keyboard" to R.drawable.ic_keyboard
    "mouse" -> "Mouse" to R.drawable.ic_computer
    "webcam" -> "Webcam" to R.drawable.ic_computer
    "storage" -> "USB storage" to R.drawable.ic_folder
    else -> "Bluetooth device" to R.drawable.ic_link
   }
   val transport = when (device.transport) {
    "bluetooth" -> "Bluetooth (wireless)"
    "usb" -> "USB"
    "wired" -> "Wired"
    else -> "External"
   }
   val state = when {
    device.connected == true -> "Connected"
    device.paired == true && device.connected == false -> "Paired · Disconnected"
    device.paired == true -> "Paired"
    device.paired == false && device.connected == false -> "Nearby"
    else -> ""
   }
   val description = listOf(kind, transport, state, modeLabel(device.mode)).filter(String::isNotEmpty).joinToString(" · ")
   val manage = inventory.control && (device.linkControl || device.modes.size > 1 || device.profiles.isNotEmpty())
   val peer = target
   val controller = if (local && manage) phoneBluetooth() else null
   ui.addRow(card, ui.row(device.name, description, icon,
    action = when {
     manage -> ({ deviceActions(device) { action, data ->
      if (controller != null) phoneAction(controller, action, data) else laptopAction(peer, action, data)
     } })
     local && device.bluetoothAudio -> ({ openSettings(device) })
     else -> null
    }).view)
  }
 }

 private fun modeLabel(mode: String) = when (mode) {
  "media" -> "Media audio"
  "calls" -> "Phone calls"
  "media_calls", "le_audio" -> "Media audio and calls"
  "off" -> "Audio off"
  else -> ""
 }

 private fun deviceActions(device: Peripheral, apply: (String, JSONObject) -> Unit) {
  val choices = mutableListOf<Pair<String, () -> Unit>>()
  if (device.linkControl) {
   val action = if (device.connected == true) "bluetooth_disconnect" else "bluetooth_connect"
   val label = when {
    device.connected == true -> "Disconnect"
    device.paired == false -> "Pair and connect"
    else -> "Connect"
   }
   choices.add(label to { apply(action, JSONObject().put("id", device.id)) })
  }
  for ((profile, allowed) in device.profiles) {
   val label = if (allowed) "Turn off ${modeLabel(profile)}" else "Turn on ${modeLabel(profile)}"
   choices.add(label to { apply("headset_profile", JSONObject().put("id", device.id).put("profile", profile).put("enabled", !allowed)) })
  }
  if (device.modes.size > 1) for (mode in device.modes) {
   if (mode != device.mode) choices.add(modeLabel(mode) to {
    apply("headset_mode", JSONObject().put("id", device.id).put("mode", mode))
   })
  }
  if (choices.isNotEmpty()) ui.dialog().setTitle(device.name).setItems(choices.map { it.first }.toTypedArray()) { _, index ->
   choices[index].second()
  }.setNegativeButton("Cancel", null).show()
 }

 private fun phoneAction(controller: PhoneBluetooth, action: String, data: JSONObject) {
  if (!active || phoneBluetooth() !== controller || phoneBusy) return
  phoneBusy = true
  controller.submit(action, data) { result ->
   phoneBusy = false
   if (active) {
    message(result.getOrElse { it.message ?: "Bluetooth control unavailable" })
    refresh()
   }
  }
 }

 private fun laptopAction(peer: Pair<Connection, String>?, action: String, data: JSONObject) {
  if (!active || peer == null || peer != target || laptopInventory?.control != true ||
   Computers(activity).selected() != peer.second) return
  if (pending) { message("Wait for the laptop’s current device request to finish."); return }
  val request = generation
  pending = true
  fun complete(error: String?) {
   if (request != generation || !active) return
   pending = false
   message(error)
   refreshLaptop(force = true)
  }
  runCatching {
   peer.first.requestResult("peripherals", action, data) { ok, state, error ->
    if (request != generation || !active) return@requestResult
    if (ok && state != null) {
     val result = runCatching { Peripherals.fromJson(state) }.getOrNull()
     if (result != null) {
      pending = false
      laptopInventory = result
      renderLaptop(result.name, "")
     } else complete("Laptop sent an unreadable device list.")
    } else complete(error)
   }
  }.onFailure { complete(it.message) }
 }

 private fun message(text: String?) {
  if (!text.isNullOrBlank() && !activity.isDestroyed) Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
 }

 private fun openSettings(device: Peripheral? = null) {
  val opened = runCatching { activity.startActivity(Peripherals.settingsIntent(activity, device)) }.isSuccess
  if (!opened) runCatching { activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }.onFailure {
   Toast.makeText(activity, "Open Bluetooth settings on this phone to review the headset.", Toast.LENGTH_LONG).show()
  }
 }
}
