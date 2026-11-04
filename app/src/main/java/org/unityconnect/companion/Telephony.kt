package org.unityconnect.companion

import android.Manifest
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.app.Activity
import android.app.PendingIntent
import android.os.Build
import android.telephony.SmsMessage
import java.util.UUID
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telephony.SmsManager
import android.provider.Telephony
import org.json.JSONArray
import org.json.JSONObject

internal fun smsAddress(raw: String): String {
 require(raw.length in 1..64 && raw.all { it in '0'..'9' || it in "+ -()" }) { "Invalid SMS recipient" }
 val number = raw.filter { it in '0'..'9' || it == '+' }
 require(number.any { it in '0'..'9' } && number.count { it == '+' } <= 1 && (!number.contains('+') || number.startsWith('+'))) { "Invalid SMS recipient" }
 return number
}

/** Compatibility notification feature, sourced exclusively from Unity Phone's IPC stream. */
class CallNotifications(service: CompanionService) : Module(service, "call_notifications") {
 internal fun sharingEnabled() = enabled()
 override fun capability() = if (!enabled()) status() else service.features.callControl.dependencyProblem()?.let { cap(id, "user_action_required", it) } ?: status()
 fun publish(snapshot: JSONObject) {
  if (!enabled()) return
  val event = snapshot.optJSONObject("phone_event")
  if (event != null && !event.optString("event").startsWith("CALL_") && event.optString("event") != "INTEGRATION_DISABLED") return
  val calls = snapshot.getJSONArray("calls")
  val all = (0 until calls.length()).map { calls.getJSONObject(it) }
  val incoming = all.firstOrNull { it.optString("state") == "ringing" }
  val current = incoming ?: all.firstOrNull()
  val value = JSONObject().put("source", "unity_phone").put("integration_state", snapshot.optString("integration_state"))
   .put("state", if (incoming != null) "ringing" else if (all.isNotEmpty()) "offhook" else "idle")
   .put("number", current?.optString("number") ?: "").put("name", current?.optString("name") ?: "")
  event?.let { value.put("phone_event", it) }
  runCatching { service.event(id, value) }
 }
 override fun command(action: String, data: JSONObject): JSONObject {
  check(enabled()) { "Enable call status sharing in Unity" }; require(action == "refresh")
  service.features.callControl.phoneBridge.refresh()
  return JSONObject().put("state", "refreshed")
 }
}

/** Multipart reports are idempotent and delivery never means only one part succeeded. */
internal class SmsProgress(private val parts: Int) {
 private val sent = mutableSetOf<Int>()
 private val delivered = mutableSetOf<Int>()
 private var failed = false
 private var deliveryFailed = false
 fun update(part: Int, delivery: Boolean, ok: Boolean, modemStatus: Int?): String {
  require(part in 0 until parts)
  if (!delivery) { if (ok) sent.add(part) else failed = true }
  else if (!ok || (modemStatus != null && modemStatus >= 64)) deliveryFailed = true
  else if (modemStatus != null && modemStatus in 0..31) delivered.add(part)
  return when { failed -> "failed"; deliveryFailed -> "delivery_failed"; delivered.size == parts -> "delivered"; sent.size == parts -> "sent"; else -> "submitted_to_modem" }
 }
}
