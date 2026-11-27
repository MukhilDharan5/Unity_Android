package org.unityconnect.companion

import android.content.Context
import android.net.ConnectivityManager
import org.json.JSONArray
import org.json.JSONObject

/** Only the coordinator may supply snapshots received on a live authenticated channel.
 * The original computer fingerprint remains its stable settings/permission identity.
 */
internal class ConnectionMetadata(context: Context, private val computer: String) {
 private val prefs = context.getSharedPreferences("connection_metadata", Context.MODE_PRIVATE)
 private fun stored(): JSONObject? = prefs.getString(computer, null)?.let(::JSONObject)
 @Synchronized fun fingerprints(): Set<String> {
  val value = stored() ?: return setOf(computer)
  return setOf(value.getString("tls_fingerprint"), value.getString("confirmed_fingerprint"))
 }
 @Synchronized fun currentFingerprint() = stored()?.getString("tls_fingerprint") ?: computer
 @Synchronized fun bluetoothAddress(saved: String): String {
  val values = stored()?.getJSONArray("bluetooth_addresses") ?: return saved
  val addresses = (0 until values.length()).map { values.getString(it) }
  return if (saved in addresses || addresses.isEmpty()) saved else addresses.first()
 }
 @Synchronized fun revision() = stored()?.getLong("revision") ?: 0L
 @Synchronized fun receive(data: JSONObject): Boolean {
  require(data.toString().toByteArray(Charsets.UTF_8).size <= 16384) { "Connection update is too large" }
  require(data.optInt("version") == 1 && data.optString("kind") == "snapshot" && data.optString("origin") == "desktop") { "Invalid connection update" }
  require(data.opt("revision") is Int || data.opt("revision") is Long) { "Invalid connection revision" }
  val revision = data.getLong("revision"); require(revision > 0) { "Invalid connection revision" }
  val pin = data.getString("tls_fingerprint")
  require(pin.length == 64 && Protocol.unhex(pin).size == 32) { "Invalid TLS identity update" }
  val paths = NetworkPaths().also { it.receive(data) } // Validate everything before saving trust.
  val input = data.getJSONArray("bluetooth_addresses"); require(input.length() <= 8)
  val addresses = (0 until input.length()).map { input.getString(it) }
  require(addresses.all { BluetoothSupport.validAddress(it) && it == it.uppercase(java.util.Locale.ROOT) }) { "Invalid Bluetooth address update" }
  val old = stored()
  if (old != null && revision < old.getLong("revision")) return false
  if (old != null && revision == old.getLong("revision")) {
   val oldPaths = NetworkPaths().also { it.receive(old) }
   val oldAddresses = old.getJSONArray("bluetooth_addresses").let { a -> (0 until a.length()).map { a.getString(it) } }
   require(pin == old.getString("tls_fingerprint") && paths.candidates("", 17161) == oldPaths.candidates("", 17161) &&
    addresses == oldAddresses) { "Connection revision was reused with different contents" }
   return false
  }
  val saved = JSONObject(data.toString()).put("confirmed_fingerprint", old?.getString("confirmed_fingerprint") ?: computer)
  check(prefs.edit().putString(computer, saved.toString()).commit()) { "Could not save connection update" }
  return true
 }
 @Synchronized fun confirm(fingerprint: String?) {
  val value = stored() ?: return
  if (fingerprint == value.getString("tls_fingerprint") && fingerprint != value.getString("confirmed_fingerprint")) {
   value.put("confirmed_fingerprint", fingerprint)
   check(prefs.edit().putString(computer, value.toString()).commit()) { "Could not confirm TLS identity" }
  }
 }
 companion object {
  const val FEATURE = "_connection"
  fun phoneUpdate(context: Context): JSONObject {
   val manager = context.getSystemService(ConnectivityManager::class.java)
   val addresses = manager.allNetworks.flatMap { manager.getLinkProperties(it)?.linkAddresses.orEmpty() }
    .map { it.address }.filter { !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isMulticastAddress && !it.isLinkLocalAddress }
    .mapNotNull { it.hostAddress?.substringBefore('%') }.distinct().sorted().take(16)
   return JSONObject().put("version", 1).put("origin", "phone").put("kind", "network_changed")
    .put("update_id", java.util.UUID.randomUUID().toString().replace("-", ""))
    .put("lan_addresses", JSONArray(addresses))
  }
  fun forget(context: Context, computer: String) {
   check(context.getSharedPreferences("connection_metadata", Context.MODE_PRIVATE).edit().remove(computer).commit())
   check(context.getSharedPreferences("connection_paths", Context.MODE_PRIVATE).edit().remove(computer).commit())
  }
 }
}
