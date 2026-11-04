package org.unityconnect.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal data class Computer(val fingerprint: String, val host: String, val port: Int = 17161,
 val transport: String = "both", val bluetooth: String = "", val name: String = host.ifBlank { bluetooth })

/** A certificate identifies a computer; addresses may change without replacing trust. */
internal class Computers(context: Context) {
 private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
 private val identity = context.getSharedPreferences("identity", Context.MODE_PRIVATE)
 init { migrate() }
 @Synchronized private fun migrate() {
  if (prefs.contains("computers")) return
  val pin = prefs.getString("fingerprint", "").orEmpty()
  if (!pin.matches(Regex("[0-9a-f]{64}"))) return
  // Copy ciphertext before removing the old slot. No decryption or new key is needed.
  identity.getString("credential", null)?.let {
   check(identity.edit().putString("credential.$pin", it).remove("credential").commit())
  }
  write(listOf(Computer(pin, prefs.getString("host", "").orEmpty(), prefs.getInt("port", 17161),
   prefs.getString("transport", "both").orEmpty(), prefs.getString("bluetooth_address", "").orEmpty())))
 }
 @Synchronized fun all(): List<Computer> {
  val values = JSONArray(prefs.getString("computers", "[]"))
  require(values.length() <= 8)
  return (0 until values.length()).map { i -> values.getJSONObject(i).let {
   Computer(it.getString("fingerprint"), it.getString("host"), it.getInt("port"), it.getString("transport"), it.getString("bluetooth"), it.getString("name"))
  } }
 }
 fun selected() = prefs.getString("fingerprint", "").orEmpty()
 @Synchronized fun save(computer: Computer) {
  require(computer.fingerprint.matches(Regex("[0-9a-f]{64}")))
  require(computer.port in 1024..65535 && computer.transport in listOf("both","lan","bluetooth"))
  require(computer.name.length in 1..128 && computer.name.none { it.code<32 }) { "Enter a computer name of up to 128 characters" }
  val values = all().filterNot { it.fingerprint == computer.fingerprint } + computer
  require(values.size <= 8) { "Forget an unused computer before adding more than eight" }
  write(values); select(computer)
 }
 @Synchronized fun select(computer: Computer) {
  check(prefs.edit().putString("fingerprint", computer.fingerprint).putString("host", computer.host)
   .putInt("port", computer.port).putString("transport", computer.transport).putString("bluetooth_address", computer.bluetooth).commit())
 }
 @Synchronized fun forget(pin: String) {
  write(all().filterNot { it.fingerprint == pin })
  check(identity.edit().remove("credential.$pin").commit())
  if (selected() == pin) {
   val next = all().firstOrNull()
   if (next != null) select(next)
   else check(prefs.edit().remove("fingerprint").remove("host").remove("port").remove("transport").remove("bluetooth_address").commit())
  }
 }
 private fun write(values: List<Computer>) {
  val array = JSONArray()
  values.forEach { array.put(JSONObject().put("fingerprint", it.fingerprint).put("host", it.host).put("port", it.port)
   .put("transport", it.transport).put("bluetooth", it.bluetooth).put("name", it.name)) }
  check(prefs.edit().putString("computers", array.toString()).commit())
 }
}
