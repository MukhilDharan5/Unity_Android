package org.unityconnect.companion

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import org.json.JSONArray
import org.json.JSONObject
import org.unityconnect.phone.ipc.UnityPhoneClient
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal interface PhonePeer : AutoCloseable {
 val isConnected: Boolean
 fun connect()
 fun request(method: String, args: JSONObject = JSONObject()): Any?
}
internal fun interface PhonePeerFactory {
 fun create(connected: () -> Unit, disconnected: () -> Unit, event: (JSONObject) -> Unit): PhonePeer
}

/** Unity Phone owns calls and providers; this class authenticates, translates and relays. */
internal class PhoneDialerBridge(private val context: Context, private val updated: (JSONObject) -> Unit, factory: PhonePeerFactory? = null) : AutoCloseable {
 companion object {
  private const val CERTIFICATE = "a9e9a00dd9af56b78121ca5a83a03c3c0ea826b62d720253b52ed4c0eb191a02"
  fun requirement(context: Context): String? = when {
   Build.VERSION.SDK_INT < 31 -> "Unity Phone requires Android 12 or newer"
   runCatching { context.packageManager.getPackageInfo(UnityPhoneClient.PACKAGE, 0) }.isFailure -> "Install Unity Phone to share calls, contacts and history"
   context.getSystemService(TelecomManager::class.java).defaultDialerPackage != UnityPhoneClient.PACKAGE -> "Choose Unity Phone as the default Phone app"
   else -> null
  }
  fun transportId(id: String): String = id.replace("-", "").also { require(it.matches(Regex("[a-fA-F0-9]{32}"))) { "Invalid Unity Phone call identity" } }
  private fun empty(state: String, error: String? = null) = JSONObject().put("backend", "android_telecom").put("source", "unity_phone").put("integration_state", state)
   .put("calls", JSONArray()).put("muted", false).put("route", "phone").put("routes", JSONArray()).put("error", error ?: "")
  private fun route(endpoint: JSONObject): String = if (endpoint.getString("id").startsWith("legacy:")) when(endpoint.getInt("type")) {
   8 -> "speaker"; 2 -> "bluetooth"; 4 -> "wired"; else -> "phone"
  } else when(endpoint.getInt("type")) { 2 -> "bluetooth"; 3 -> "wired"; 4 -> "speaker"; else -> "phone" }
  fun translate(raw: JSONObject): JSONObject {
   val result = empty("connected").put("muted", raw.getBoolean("muted")).put("error", raw.optString("error", "")).put("phone_state", JSONObject(raw.toString()))
   val calls = JSONArray(); val input = raw.getJSONArray("calls")
   for (i in 0 until input.length()) {
    val c = input.getJSONObject(i)
    if (c.has("parentId") && !c.isNull("parentId")) continue
    val state = when(c.getInt("state")) { 2,13 -> "ringing"; 1 -> "dialing"; 9 -> "connecting"; 4 -> "active"; 3 -> "held"; 7 -> "disconnected"; 10 -> "disconnecting"; 8 -> "select_account"; else -> "new" }
    if (state == "disconnected") continue
    check(calls.length() < 16) { "Too many calls for the desktop protocol" }
    calls.put(JSONObject(c.toString()).put("id", transportId(c.getString("id"))).put("phone_call_id", c.getString("id")).put("state", state)
     .put("number", Protocol.text(c.getString("number"), 64)).put("name", Protocol.text(c.getString("name"), 256))
     .put("connect_time", c.getLong("connectedAt")).put("can_hold", c.getBoolean("canHold") || c.getBoolean("canResume")))
   }
   val routes = linkedSetOf<String>(); val endpoints = raw.getJSONArray("endpoints"); var current = "phone"
   for (i in 0 until endpoints.length()) {
    val endpoint = endpoints.getJSONObject(i); val name = route(endpoint); routes += name
    if (endpoint.getString("id") == raw.optString("currentEndpointId")) current = name
   }
   return result.put("calls", calls).put("routes", JSONArray(routes.toList())).put("route", current)
  }
 }
 private val main = Handler(Looper.getMainLooper())
 private val executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS, ArrayBlockingQueue(64))
 private val lifecycle = Any()
 private val resync = AtomicBoolean()
 private val refreshPending = AtomicBoolean()
 @Volatile private var closed = false
 @Volatile private var generation = 0L
 @Volatile private var client: PhonePeer? = null
 @Volatile private var cached = empty("disconnected")
 @Volatile private var lastSequence: Long? = null
 private val peerFactory = factory ?: PhonePeerFactory { connected, disconnected, event ->
  val peer = UnityPhoneClient(context, CERTIFICATE, connected, disconnected, event)
  object : PhonePeer {
   override val isConnected get() = peer.isConnected
   override fun connect() = peer.connect()
   override fun request(method: String, args: JSONObject) = peer.request(method, args)
   override fun close() = peer.close()
  }
 }
 fun snapshot() = JSONObject(cached.toString())
 fun problem(): String? = requirement(context) ?: when(cached.optString("integration_state")) {
  "connected" -> null
  else -> cached.optString("error").ifBlank { "Enable companion access in Unity Phone settings and reconnect" }
 }
 fun watch(active: Boolean) {
  check(Looper.myLooper() == Looper.getMainLooper())
  if (closed) return
  if (!active) { if (client != null) stop(); return }
  if (client == null) {
   val token = synchronized(lifecycle) { generation++; cached = empty("connecting"); generation }
   client = peerFactory.create(
    connected = { if (generation == token && !closed) refresh() },
    disconnected = { enqueue(token) { store(token, empty("disconnected", "Unity Phone disconnected")) } },
    event = { event -> enqueue(token) {
     if (event.optString("event") == "INTEGRATION_DISABLED") {
      store(token, empty("disabled", "Companion access was disabled in Unity Phone").put("phone_event", JSONObject(event.toString())))
     } else {
      val sequence = event.optLong("sequence", -1); val gap = lastSequence?.let { sequence != it + 1 } == true
      lastSequence = sequence; update(token, event, gap)
     }
    } }
   )
   client?.connect()
  } else refresh()
 }
 private fun enqueue(token: Long, work: () -> Unit): Boolean {
  if (closed || token != generation) return false
  return try { executor.execute {
   if (!closed && token == generation) {
    work()
    if (resync.getAndSet(false)) update(token, null, true)
   }
  }; true } catch (_: java.util.concurrent.RejectedExecutionException) { resync.set(true); false }
 }
 private fun store(token: Long, value: JSONObject) {
  val accepted = synchronized(lifecycle) {
   if (closed || token != generation) false else { cached = value; true }
  }
  if (accepted) emit(token)
 }
 private fun emit(token: Long) {
  val value = snapshot()
  main.post { if (!closed && token == generation) updated(value) }
 }
 private fun update(token: Long, event: JSONObject? = null, resynchronized: Boolean = false) {
  try {
   val state = request("getCallState") as JSONObject
   if (token != generation || closed) return
   val value = translate(state)
   event?.let { value.put("phone_event", JSONObject(it.toString())) }
   if (resynchronized) value.put("resynchronized", true)
   store(token, value)
  } catch (e: Exception) {
   if (token != generation || closed) return
   store(token, empty("unavailable", e.message?.take(180) ?: "Unity Phone unavailable"))
  }
 }
 fun refresh() {
  if (closed || client == null) return
  if (!refreshPending.compareAndSet(false, true)) { resync.set(true); return }
  val token = generation
  if (!enqueue(token) { try { update(token, resynchronized = true) } finally { if (token == generation) refreshPending.set(false) } }) refreshPending.set(false)
 }
 private fun request(method: String, args: JSONObject = JSONObject()): Any? {
  check(!closed) { "Phone relay is closed" }
  return (client ?: error("Unity Phone is disconnected")).request(method, args)
 }
 fun command(action: String, data: JSONObject): JSONObject {
  check(!closed)
  if (action == "phone") {
   val method = data.getString("method")
   require(method in setOf("getCallState","getActiveCalls","getAvailableAudioEndpoints","getCurrentAudioEndpoint","getSimAccounts","getContacts","searchContacts","getFavoriteContacts","getContact","getRecentCalls","answerCall","rejectCall","endCall","holdCall","resumeCall","mergeCall","splitCall","swapCalls","setMuted","setAudioEndpoint","sendDtmf","stopDtmf","placeCall","selectCallAccount","continuePostDial","getPhoneSettings","setPhoneSettings","getContactDraft","saveContact","setContactFavorite","deleteContact","linkContacts","getContactGroups","setContactGroup","createContactGroup","deleteRecentCall","clearRecentCalls","getContactPhoto","getCallPhoto","exportContact","editContactOnPhone","openPhoneSettings","composeSms")) { "Unsupported Unity Phone method" }
   require(data.keys().asSequence().all { it in setOf("method","args") })
   val result = request(method, data.optJSONObject("args") ?: JSONObject())
   if (!method.startsWith("get") && method != "searchContacts" && method != "exportContact") refresh()
   return JSONObject().put("method", method).put("result", result ?: JSONObject.NULL)
  }
  if (action == "refresh") { refresh(); return JSONObject().put("state", "refreshed") }
  if (action == "contacts" || action == "history") {
   val args = JSONObject().put("offset", data.optInt("offset", 0)).put("limit", data.optInt("limit", 50))
   val query = data.optString("query", ""); if (query.isNotEmpty()) args.put("query", query)
   val page = request(if (action == "history") "getRecentCalls" else if (query.isNotEmpty()) "searchContacts" else "getContacts", args) as JSONObject
   val input = page.getJSONArray("items"); val items = JSONArray()
   for (i in 0 until input.length()) {
    val item = input.getJSONObject(i)
    items.put(JSONObject(item.toString()).put("name", Protocol.text(item.optString("name"), 256)).put("number", Protocol.text(item.optString("number"), 64)))
   }
   return JSONObject().put(if (action == "history") "calls" else "contacts", items).put("next_offset", page.opt("nextOffset") ?: JSONObject.NULL).put("phone_page", page)
  }
  val args = JSONObject()
  val method = when(action) {
   "dial" -> { args.put("number", data.getString("number")); if (data.has("sim_id")) args.put("simId", data.getString("sim_id")); "placeCall" }
   "mute" -> { args.put("enabled", data.getBoolean("muted")); "setMuted" }
   "route" -> if (data.getString("route") == "desktop") {
    val address = context.getSharedPreferences("settings", 0).getString("bluetooth_address", "").orEmpty()
    check(address.isNotEmpty()) { "Pair and save your computer's Bluetooth connection first" }; args.put("address", address); "setPairedBluetoothDevice"
   } else {
    val state = request("getCallState") as JSONObject; val endpoints = state.getJSONArray("endpoints")
    val matches = (0 until endpoints.length()).map { endpoints.getJSONObject(it) }.filter { route(it) == data.getString("route") }
    check(matches.size == 1) { "Select a specific audio endpoint in Unity Phone" }; args.put("endpointId", matches.single().getString("id")); "setAudioEndpoint"
   }
   else -> {
    val state = request("getCallState") as JSONObject; val all = state.getJSONArray("calls"); val requested = data.optString("call_id")
    val calls = (0 until all.length()).map { all.getJSONObject(it) }.filter { call ->
     if (requested.isNotEmpty()) transportId(call.getString("id")) == requested || call.getString("id") == requested
     else (call.isNull("parentId") || !call.has("parentId")) && call.getInt("state") != 7
    }
    check(calls.size == 1) { "Select a current call to control" }; args.put("callId", calls.single().getString("id"))
    when(action) { "answer" -> "answerCall"; "reject" -> "rejectCall"; "hangup" -> "endCall"; "hold" -> "holdCall"; "unhold" -> "resumeCall"; "merge" -> "mergeCall"; "split" -> "splitCall"; "swap" -> "swapCalls"; "stop_dtmf" -> "stopDtmf"; "dtmf" -> { args.put("digit", data.getString("tone")); "sendDtmf" }; else -> error("Unsupported phone command") }
   }
  }
  val reply = request(method, args)
  if (method == "sendDtmf") {
   val token = generation
   main.postDelayed({ enqueue(token) { runCatching { request("stopDtmf", JSONObject().put("callId", args.getString("callId"))) } } }, 200)
  }
  refresh(); return JSONObject().put("state", "submitted").apply { if(method=="setPairedBluetoothDevice") { put("bluetooth_address",args.getString("address")); put("selectionVersion",(reply as? JSONObject)?.optLong("selectionVersion",-1) ?: -1) } }
 }
 private fun stop() {
  val peer = synchronized(lifecycle) {
   generation++; executor.queue.clear(); refreshPending.set(false); resync.set(false); lastSequence = null
   val old = client; client = null; cached = empty("disconnected"); old
  }
  peer?.close()
 }
 override fun close() { if (!closed) { stop(); closed = true; executor.shutdownNow() } }
}
