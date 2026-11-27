package org.unityconnect.companion

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.AttributionSource
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.ConcurrentHashMap

/** Runs only in Unity's owner-checked Shizuku service, with shell attribution. */
@SuppressLint("MissingPermission")
internal class SystemBluetooth(context: Context) {
 private val shell = systemApplicationContext(context.createPackageContext("com.android.shell", 0))
 init {
  check(android.os.Process.myUid() in listOf(0, 2000) &&
   granted("android.permission.BLUETOOTH_PRIVILEGED")) { "This Shizuku session lacks Android Bluetooth control permission" }
 }
 private val adapter = bluetoothAdapter()
 private val canConnect = hasMethod("connect", "connectAllEnabledProfiles") &&
  (Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.MODIFY_PHONE_STATE))
 private val canDisconnect = hasMethod("disconnect", "disconnectAllEnabledProfiles")
 private val proxies = ConcurrentHashMap<Int, BluetoothProfile>()
 private val requested = ConcurrentHashMap.newKeySet<Int>()
 private val profileIds = buildMap {
  put("media", BluetoothProfile.A2DP)
  put("calls", BluetoothProfile.HEADSET)
  if (Build.VERSION.SDK_INT >= 33) put("le_audio", BluetoothProfile.LE_AUDIO)
 }

 private fun granted(permission: String) = shell.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

 private fun bluetoothAdapter(): BluetoothAdapter {
  shell.getSystemService(BluetoothManager::class.java)?.adapter?.let { return it }
  if (Build.VERSION.SDK_INT >= 33) {
   // Shell app_process sessions may lack the mainline module's normal app bootstrap.
   val initializer = Class.forName("android.bluetooth.BluetoothFrameworkInitializer")
   synchronized(initializer) {
    if (initializer.getMethod("getBluetoothServiceManager").invoke(null) == null) {
     val manager = Class.forName("android.os.BluetoothServiceManager")
     initializer.getMethod("setBluetoothServiceManager", manager).invoke(null, manager.getConstructor().newInstance())
    }
   }
  }
  val value = if (Build.VERSION.SDK_INT >= 31) {
   BluetoothAdapter::class.java.getMethod("createAdapter", AttributionSource::class.java)
    .invoke(null, shell.attributionSource) as? BluetoothAdapter
  } else {
   @Suppress("DEPRECATION")
   BluetoothAdapter.getDefaultAdapter()
  }
  return value ?: error("Bluetooth is unavailable on this phone")
 }
 private fun hasMethod(deviceMethod: String, adapterMethod: String) =
  runCatching { BluetoothDevice::class.java.getMethod(deviceMethod) }.isSuccess ||
   runCatching { adapter.javaClass.getMethod(adapterMethod, BluetoothDevice::class.java) }.isSuccess

 private fun openProfiles() {
  if (!adapter.isEnabled) return
  for (id in profileIds.values) {
   if (!requested.add(id)) continue
   val listener = object : BluetoothProfile.ServiceListener {
    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { proxies[profile] = proxy }
    override fun onServiceDisconnected(profile: Int) { proxies.remove(profile) }
   }
   if (!runCatching { adapter.getProfileProxy(shell, listener, id) }.getOrDefault(false)) requested.remove(id)
  }
 }

 private fun connected(device: BluetoothDevice): Boolean? =
  runCatching { BluetoothDevice::class.java.getMethod("isConnected").invoke(device) as Boolean }.getOrNull()

 private fun policy(device: BluetoothDevice, profile: String): Boolean? {
  val proxy = profileIds[profile]?.let(proxies::get) ?: return null
  val state = runCatching {
   proxy.javaClass.getMethod("getConnectionPolicy", BluetoothDevice::class.java).invoke(proxy, device) as Int
  }.getOrNull()
  return when (state) { 100 -> true; 0 -> false; else -> null }
 }

 fun inventory(): JSONObject {
  val on = adapter.isEnabled
  openProfiles()
  val devices = if (on) adapter.bondedDevices.orEmpty().sortedBy { it.address }.take(64) else emptyList()
  val rows = devices.map { device ->
   val profiles = profileIds.keys.mapNotNull { profile -> policy(device, profile)?.let { profile to it } }.toMap()
   val connected = connected(device)
   val address = device.address
   val name = Peripherals.bluetoothName(device)
   val kind = if (profiles.isNotEmpty()) "audio" else Peripherals.bluetoothKind(device)
   Peripheral(Peripherals.bluetoothId(address), name, kind, "bluetooth", bluetoothAddress = address,
    connected = connected, paired = true, linkControl = if (connected == true) canDisconnect else canConnect,
    profiles = profiles).json(extended = true, controls = true).put("address", address)
  }
  return JSONObject().put("available", on).put("devices", JSONArray(rows))
 }

 @Synchronized fun control(action: String, id: String, profile: String, enabled: Boolean): JSONObject {
  require(Protocol.validId(id))
  check(adapter.isEnabled) { "Turn on Bluetooth on your phone" }
  val device = adapter.bondedDevices.orEmpty().firstOrNull { Peripherals.bluetoothId(it.address) == id }
   ?: error("This Bluetooth device is no longer paired to the phone")
  try {
   when (action) {
    "bluetooth_connect", "bluetooth_disconnect" -> {
     val connect = action == "bluetooth_connect"
     check(if (connect) canConnect else canDisconnect) { "Android does not expose this Bluetooth connection control" }
     if (connected(device) != connect) {
      val result = try {
       BluetoothDevice::class.java.getMethod(if (connect) "connect" else "disconnect").invoke(device)
      } catch (_: NoSuchMethodException) {
       adapter.javaClass.getMethod(if (connect) "connectAllEnabledProfiles" else "disconnectAllEnabledProfiles",
        BluetoothDevice::class.java).invoke(adapter, device)
      }
      check(result == true || result == 0) { "Android declined the Bluetooth connection request ($result)" }
     }
    }
    "headset_profile" -> {
     val proxy = profileIds[profile]?.let(proxies::get) ?: error("This headset profile is unavailable on the phone")
     val before = policy(device, profile) ?: error("This headset does not expose that profile")
     if (before != enabled) {
      check(proxy.javaClass.getMethod("setConnectionPolicy", BluetoothDevice::class.java, Int::class.javaPrimitiveType)
       .invoke(proxy, device, if (enabled) 100 else 0) == true) { "Android did not change the headset profile" }
      check(policy(device, profile) == enabled) { "Android did not confirm the headset profile change" }
     }
    }
    else -> error("Unsupported Android Bluetooth action")
   }
  } catch (error: InvocationTargetException) {
   throw IllegalStateException(error.targetException.message ?: "Android rejected the Bluetooth operation")
  }
  return inventory()
 }
}
