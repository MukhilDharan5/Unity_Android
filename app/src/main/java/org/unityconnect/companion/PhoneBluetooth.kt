package org.unityconnect.companion

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

@SuppressLint("MissingPermission")
internal class PhoneBluetooth(
 private val context: Context, private val shizuku: ShizukuScrcpy, private val changed: () -> Unit
) {
 private data class Nearby(val device: BluetoothDevice, val seen: Long)
 private data class PendingPair(val expires: Long, val permitted: () -> Boolean)
 private val nearby = linkedMapOf<String, Nearby>()
 private val pairing = mutableMapOf<String, PendingPair>()
 private val main = Handler(Looper.getMainLooper())
 private val worker = Executors.newSingleThreadExecutor()
 private val reading = AtomicBoolean()
 private val operating = ReentrantLock()
 private val adapter get() = BluetoothSupport.adapter(context)
 @Volatile private var inventory: PeripheralInventory? = null
 @Volatile private var closed = false
 @Volatile var error: String? = null
  private set
 private var receiverRegistered = false
 private var scanning = false
 private val receiver = object : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
   val device = if (BluetoothSupport.allowed(context)) {
    if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
    else @Suppress("DEPRECATION") intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
   } else null
   val id = device?.let { Peripherals.bluetoothId(it.address) }
   var connect: PendingPair? = null
   synchronized(nearby) {
    if (closed) return
    if (intent.action == BluetoothAdapter.ACTION_DISCOVERY_FINISHED) scanning = false
    if (intent.action == BluetoothDevice.ACTION_FOUND && scanning && device != null && id != null && nearby.size < 64) {
     nearby[id] = Nearby(device, SystemClock.elapsedRealtime())
    }
    if (intent.action == BluetoothDevice.ACTION_BOND_STATE_CHANGED && id != null) {
     when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) {
      BluetoothDevice.BOND_BONDED -> connect = pairing.remove(id)?.takeIf { it.expires > SystemClock.elapsedRealtime() }
      BluetoothDevice.BOND_NONE -> pairing.remove(id)
      else -> Unit
     }
    }
   }
   val approved = connect
   if (approved != null && shizuku.available() && approved.permitted()) {
    worker.execute {
     runCatching { control("bluetooth_connect", JSONObject().put("id", id), approved.permitted) }
    }
   }
   changed()
  }
 }

 companion object {
  fun scanPermission() = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_SCAN else Manifest.permission.ACCESS_FINE_LOCATION
 }
 fun mayScan() = BluetoothSupport.allowed(context) &&
  context.checkSelfPermission(scanPermission()) == PackageManager.PERMISSION_GRANTED
 fun mayControl() = shizuku.available() && inventory?.control == true
 fun shizukuAvailable() = shizuku.available()
 fun requestShizuku() = shizuku.request()
 fun bluetoothOn() = runCatching { adapter?.isEnabled == true }.getOrDefault(false)

 private fun accept(data: String) {
  val value = JSONObject(data)
  inventory = Peripherals.fromJson(value, localBluetooth = true).copy(control = value.optBoolean("available"))
  error = null
 }

 fun refresh() {
  if (closed) return
  if (!shizuku.available()) { inventory = null; error = null; return }
  if (!reading.compareAndSet(false, true)) return
  worker.execute {
   val previous = inventory to error
   try {
    if (operating.tryLock()) try { accept(shizuku.access().bluetoothInventory()) } finally { operating.unlock() }
   } catch (failure: Exception) {
    inventory = null
    error = failure.message ?: "Android Bluetooth control is unavailable"
   } finally {
    reading.set(false)
    if (previous != (inventory to error)) main.post { if (!closed) changed() }
   }
  }
 }

 private fun currentNearby(): Map<String, Nearby> = synchronized(nearby) {
  val cutoff = SystemClock.elapsedRealtime() - 90_000
  nearby.entries.removeAll { it.value.seen < cutoff }
  nearby.toMap()
 }

 fun merge(base: PeripheralInventory): PeripheralInventory {
  val system = inventory?.takeIf { shizuku.available() }
  val rows = base.devices.associateByTo(linkedMapOf()) { it.id }
  val bonds = if (BluetoothSupport.allowed(context)) runCatching { adapter?.bondedDevices.orEmpty() }.getOrDefault(emptySet()) else emptySet()
  for (device in bonds) {
   val id = Peripherals.bluetoothId(device.address)
   val previous = rows[id]
   rows[id] = previous?.copy(connected = true, paired = true) ?: Peripheral(
    id, Peripherals.bluetoothName(device), Peripherals.bluetoothKind(device), "bluetooth",
    bluetoothAddress = device.address, paired = true)
  }
  for (device in system?.devices.orEmpty()) {
   val previous = rows[device.id]
   rows[device.id] = if (previous != null && device.kind == "bluetooth" && previous.kind != "bluetooth") device.copy(kind = previous.kind) else device
  }
  if (mayScan()) for ((id, seen) in currentNearby()) {
   if (id in rows || runCatching { seen.device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(true)) continue
   rows[id] = Peripheral(id, Peripherals.bluetoothName(seen.device), Peripherals.bluetoothKind(seen.device),
    "bluetooth", bluetoothAddress = seen.device.address, connected = false, paired = false, linkControl = true)
  }
  val knownNames = rows.values.filter { it.bluetoothAddress != null }.map { it.kind to it.name }.toSet()
  val devices = rows.values.filterNot { it.transport == "bluetooth" && it.bluetoothAddress == null &&
   (it.kind to it.name) in knownNames }
   .sortedWith(compareBy({ it.connected == false || it.paired != null && it.connected == null }, { it.kind }, { it.name }, { it.id })).take(64)
  return base.copy(devices = devices, control = mayControl() || mayScan(), scan = mayScan() && bluetoothOn())
 }

 private fun scan(): String = synchronized(nearby) {
  check(mayScan()) { "Allow Bluetooth discovery in Unity on the phone" }
  val radio = adapter?.takeIf { it.isEnabled } ?: error("Turn on Bluetooth on your phone")
  if (scanning) return "Phone is already scanning for nearby Bluetooth devices"
  if (!receiverRegistered) {
   val filter = IntentFilter(BluetoothDevice.ACTION_FOUND).apply {
    addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
    addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
   }
   if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
   else context.registerReceiver(receiver, filter)
   receiverRegistered = true
  }
  nearby.clear()
  check(radio.startDiscovery()) { "Android could not start Bluetooth discovery" }
  scanning = true
  "Scanning for nearby Bluetooth devices on the phone"
 }

 fun control(action: String, data: JSONObject, permitted: () -> Boolean = { true }): String {
  check(!closed && operating.tryLock()) { "Another phone Bluetooth action is in progress" }
  try {
   check(permitted()) { "Phone Bluetooth control permission changed" }
   require(action in Peripherals.controlActions)
   if (action == "bluetooth_scan") { require(data.length() == 0); return scan() }
   val id = data.getString("id")
   require(Protocol.validId(id))
   val profile = if (action == "headset_profile") data.getString("profile") else ""
   require(if (action == "headset_profile") data.length() == 3 && profile in Peripherals.profiles &&
    data.opt("enabled") is Boolean else data.length() == 1)
   if (action == "bluetooth_connect" && mayScan()) {
    val device = currentNearby()[id]?.device
    if (device != null && device.bondState != BluetoothDevice.BOND_BONDED) {
     if (device.bondState == BluetoothDevice.BOND_NONE) {
      synchronized(nearby) {
       if (scanning) { adapter?.cancelDiscovery(); scanning = false }
       pairing.entries.removeAll { it.value.expires <= SystemClock.elapsedRealtime() }
       pairing[id] = PendingPair(SystemClock.elapsedRealtime() + 60_000, permitted)
       if (!device.createBond()) {
        pairing.remove(id)
        error("Android could not start pairing with this device")
       }
      }
     }
     return "Complete the Bluetooth pairing prompt on the phone"
    }
   }
   check(shizuku.available()) { "Start Shizuku and allow Unity to control phone Bluetooth" }
   accept(shizuku.access().controlBluetooth(action, id, profile, data.optBoolean("enabled")))
   return when (action) {
    "headset_profile" -> "Headset permission updated"
    "bluetooth_connect" -> "Phone Bluetooth connection requested"
    else -> "Phone Bluetooth disconnection requested"
   }
  } finally { operating.unlock(); main.post { if (!closed) changed() } }
 }

 fun submit(action: String, data: JSONObject, complete: (Result<String>) -> Unit) {
  worker.execute {
   val result = runCatching { control(action, data) }
   main.post { if (!closed) complete(result) }
  }
 }

 fun close() = synchronized(nearby) {
  closed = true
  if (scanning) runCatching { adapter?.cancelDiscovery() }
  if (receiverRegistered) runCatching { context.unregisterReceiver(receiver) }
  nearby.clear()
  pairing.clear()
  worker.shutdownNow()
  Unit
 }
}
