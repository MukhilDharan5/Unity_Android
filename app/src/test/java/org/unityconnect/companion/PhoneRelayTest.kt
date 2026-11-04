package org.unityconnect.companion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class PhoneRelayTest {
 private val id = "12345678-1234-1234-1234-123456789abc"
 private fun state(state: Int = 4): JSONObject = JSONObject().put("calls", JSONArray().put(JSONObject()
  .put("id",id).put("state",state).put("number","15550123").put("name","Test caller").put("parentId",JSONObject.NULL)
  .put("connectedAt",1234L).put("canHold",true).put("canResume",false).put("conference",false)
  .put("direction",1).put("capabilities",65).put("simId","sim-1").put("simLabel","SIM 1").put("children",JSONArray())))
  .put("muted",false).put("endpoints",JSONArray().put(JSONObject().put("id","endpoint-1").put("type",4).put("name","Speaker")))
  .put("currentEndpointId","endpoint-1").put("canAddCall",true)
 private inner class Peer : PhonePeer {
  override var isConnected = true
  var closed = false
  var snapshot = state()
  var requestGate: Pair<java.util.concurrent.CountDownLatch,java.util.concurrent.CountDownLatch>? = null
  val requests = CopyOnWriteArrayList<Pair<String,JSONObject>>()
  lateinit var connected: () -> Unit
  lateinit var disconnected: () -> Unit
  lateinit var event: (JSONObject) -> Unit
  override fun connect() { connected() }
  override fun request(method: String, args: JSONObject): Any? {
   requests += method to JSONObject(args.toString())
   requestGate?.let { (entered,release) -> entered.countDown(); check(release.await(5,java.util.concurrent.TimeUnit.SECONDS)) }
   return when(method) {
    "getCallState" -> JSONObject(snapshot.toString())
    "getContacts", "searchContacts", "getRecentCalls" -> JSONObject().put("items",JSONArray().put(JSONObject().put("id","9").put("name","Contact").put("number","123").put("starred",true))).put("nextOffset",50)
    else -> JSONObject().put("submitted",true)
   }
  }
  override fun close() { closed=true }
 }
 private fun bridge(peer: Peer, received: MutableList<JSONObject>): PhoneDialerBridge = PhoneDialerBridge(RuntimeEnvironment.getApplication(), { received+=it }, PhonePeerFactory { connected, disconnected, event ->
  peer.connected=connected; peer.disconnected=disconnected; peer.event=event; peer
 })
 private fun await(condition: () -> Boolean) {
  repeat(1000) { Shadows.shadowOf(Looper.getMainLooper()).idle(); if(condition()) return; Thread.sleep(5) }
  fail("Relay update did not arrive")
 }
 @Test fun companionNoLongerDeclaresDialerComponentsOrSensitiveProviderPermissions() {
  val app=RuntimeEnvironment.getApplication()
  val permissions=app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
  for(permission in listOf(Manifest.permission.CALL_PHONE,Manifest.permission.READ_CONTACTS,Manifest.permission.READ_CALL_LOG,Manifest.permission.USE_FULL_SCREEN_INTENT)) assertFalse(permission,permission in permissions)
  assertTrue("org.unityconnect.phone.permission.CONTROL_PHONE" in permissions)
  assertTrue(app.packageManager.queryIntentServices(Intent("android.telecom.InCallService").setPackage(app.packageName),0).isEmpty())
  assertTrue(app.packageManager.queryIntentActivities(Intent(Intent.ACTION_DIAL,Uri.parse("tel:123")).setPackage(app.packageName),0).isEmpty())
 }
 @Test fun fullPhoneMetadataSurvivesWhileDesktopIdsAndBackendRemainCompatible() {
  val raw=state(); val value=PhoneDialerBridge.translate(raw)
  assertEquals("android_telecom",value.getString("backend")); assertEquals("unity_phone",value.getString("source"))
  val call=value.getJSONArray("calls").getJSONObject(0)
  assertEquals(id.replace("-",""),call.getString("id")); assertEquals(id,call.getString("phone_call_id"))
  assertEquals("active",call.getString("state")); assertEquals(65,call.getInt("capabilities")); assertEquals("sim-1",call.getString("simId"))
  assertEquals(raw.toString(),value.getJSONObject("phone_state").toString())
  assertEquals("speaker",value.getString("route"))
  assertEquals(id,raw.getJSONArray("calls").getJSONObject(0).getString("id"))
 }
 @Test fun commandsOnlyUsePhoneIpcAndMapDesktopCallIdsBackToTheCurrentPhoneCall() {
  val peer=Peer(); val received=mutableListOf<JSONObject>(); val relay=bridge(peer,received)
  try {
   relay.watch(true); await { received.isNotEmpty() }
   relay.command("answer",JSONObject().put("call_id",id.replace("-","")))
   assertEquals(id,peer.requests.first { it.first=="answerCall" }.second.getString("callId"))
   relay.command("dial",JSONObject().put("number","15550100"))
   assertEquals("15550100",peer.requests.first { it.first=="placeCall" }.second.getString("number"))
   assertThrows(IllegalStateException::class.java) { relay.command("hangup",JSONObject().put("call_id","f".repeat(32))) }
   val contacts=relay.command("contacts",JSONObject().put("query","Contact").put("offset",0).put("limit",50))
   assertTrue(peer.requests.any { it.first=="searchContacts" })
   assertEquals(50,contacts.getInt("next_offset")); assertTrue(contacts.getJSONArray("contacts").getJSONObject(0).getBoolean("starred"))
   assertEquals(50,contacts.getJSONObject("phone_page").getInt("nextOffset"))
  } finally { relay.close() }
  assertTrue(peer.closed)
 }
 @Test fun completePhoneRpcPreservesProviderPayloadsAndRejectsUnknownMethods() {
  val peer=Peer(); val received=mutableListOf<JSONObject>(); val relay=bridge(peer,received)
  try {
   relay.watch(true); await { received.isNotEmpty() }
   val fields=JSONArray().put(JSONObject().put("mime","vnd.android.cursor.item/note").put("value","Full notes").put("type",0))
   val args=JSONObject().put("display","New contact").put("fields",fields)
   val result=relay.command("phone",JSONObject().put("method","saveContact").put("args",args))
   assertEquals("saveContact",result.getString("method")); assertTrue(result.getJSONObject("result").getBoolean("submitted"))
   assertEquals(args.toString(),peer.requests.first { it.first=="saveContact" }.second.toString())
   for(method in listOf("selectCallAccount","continuePostDial","mergeCall","splitCall","getPhoneSettings","getContactGroups","getContactDraft","exportContact")) {
    relay.command("phone",JSONObject().put("method",method).put("args",JSONObject().put("callId",id)))
    assertTrue(peer.requests.any { it.first==method })
   }
   assertThrows(IllegalArgumentException::class.java) { relay.command("phone",JSONObject().put("method","shell").put("args",JSONObject())) }
  } finally { relay.close() }
 }
 @Test fun phoneEventsAreForwardedInOrderAndSequenceGapsTriggerResynchronization() {
  val peer=Peer(); val received=mutableListOf<JSONObject>(); val relay=bridge(peer,received)
  try {
   relay.watch(true); await { received.isNotEmpty() }; received.clear()
   for((sequence,name) in listOf(1 to "CALL_INCOMING",2 to "CALL_ACTIVE",5 to "CONTACT_UPDATED")) {
    peer.event(JSONObject().put("version",1).put("sequence",sequence).put("event",name).put("data",JSONObject().put("callId",id)))
   }
   await { received.count { it.has("phone_event") }==3 }
   assertEquals(listOf("CALL_INCOMING","CALL_ACTIVE","CONTACT_UPDATED"),received.map { it.getJSONObject("phone_event").getString("event") })
   assertTrue(received.last().getBoolean("resynchronized"))
  } finally { relay.close() }
 }
 @Test fun revocationAndDisconnectionClearPrivateSnapshotsAndOldCallbacksCannotRestoreThem() {
  val peer=Peer(); val received=mutableListOf<JSONObject>(); val relay=bridge(peer,received)
  try {
   relay.watch(true); await { received.isNotEmpty() }
   peer.event(JSONObject().put("event","INTEGRATION_DISABLED").put("data",JSONObject()))
   await { received.last().optString("integration_state")=="disabled" }
   assertEquals(0,relay.snapshot().getJSONArray("calls").length()); assertFalse(relay.snapshot().has("phone_state"))
   peer.disconnected(); await { received.last().optString("integration_state")=="disconnected" }
   relay.watch(false); val count=received.size
   peer.event(JSONObject().put("event","CALL_ACTIVE").put("sequence",10))
   Shadows.shadowOf(Looper.getMainLooper()).idle()
   assertEquals(count,received.size); assertEquals(0,relay.snapshot().getJSONArray("calls").length())
  } finally { relay.close() }
 }
 @Test fun disabledAndMissingPhoneFeaturesFailClosedWithoutCompanionCallPermissions() {
  val controller=Robolectric.buildService(CompanionService::class.java).create()
  try {
   val service=controller.get()
   assertEquals("disabled",service.features.callControl.capability().getString("status"))
   service.getSharedPreferences("settings",0).edit().putBoolean("enable.call_control",true).commit()
   assertEquals("user_action_required",service.features.callControl.capability().getString("status"))
   assertThrows(IllegalStateException::class.java) { service.features.callControl.command("dial",JSONObject().put("number","123")) }
  } finally { controller.destroy() }
 }
 private fun installPhone(service: CompanionService) {
  Shadows.shadowOf(service.packageManager).installPackage(android.content.pm.PackageInfo().apply {
   packageName="org.unityconnect.phone"
   applicationInfo=android.content.pm.ApplicationInfo().apply { packageName="org.unityconnect.phone" }
  })
  Shadows.shadowOf(service.getSystemService(android.telecom.TelecomManager::class.java)).setDefaultDialerPackage("org.unityconnect.phone")
 }
 private fun attach(service: CompanionService, peer: Peer): PhoneDialerBridge {
  service.features.callControl.phoneBridge.close()
  val relay=PhoneDialerBridge(service, { value ->
   org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(service.features.callControl,"forward",
    org.robolectric.util.ReflectionHelpers.ClassParameter.from(JSONObject::class.java,value))
  },PhonePeerFactory { connected,disconnected,event -> peer.connected=connected; peer.disconnected=disconnected; peer.event=event; peer })
  org.robolectric.util.ReflectionHelpers.setField(service.features.callControl,"phoneBridge",relay)
  return relay
 }
 @Test fun pairedTransportReceivesPhoneEventsAndReturnsCommandsToPhoneIpcOnceAcrossBothLinks() {
  val controller=Robolectric.buildService(CompanionService::class.java).create(); val service=controller.get(); val peer=Peer()
  installPhone(service)
  service.getSharedPreferences("settings",0).edit().putBoolean("enable.call_control",true).commit()
  attach(service,peer)
  try { TestConnection(service,true).use { link ->
   service.features.callControl.publish()
   await { link.bluetooth.messages.any { it.optString("feature")=="call_control" && it.optJSONObject("data")?.has("phone_state")==true } }
   peer.event(JSONObject().put("version",1).put("sequence",1).put("event","CALL_ACTIVE").put("data",JSONObject().put("callId",id)))
   await { link.bluetooth.messages.any { it.optJSONObject("data")?.optJSONObject("phone_event")?.optString("event")=="CALL_ACTIVE" } }
   val event=link.bluetooth.next { it.optJSONObject("data")?.optJSONObject("phone_event")?.optString("event")=="CALL_ACTIVE" }.getJSONObject("data")
   assertEquals("android_telecom",event.getString("backend")); assertEquals(65,event.getJSONObject("phone_state").getJSONArray("calls").getJSONObject(0).getInt("capabilities"))
   val commandId="ab".repeat(16)
   val command=JSONObject().put("type","command").put("id",commandId).put("feature","call_control").put("action","answer")
    .put("data",JSONObject().put("call_id",id.replace("-","")))
   link.lan.send(command)
   assertTrue(link.lan.next { it.optString("type")=="result" && it.optString("id")==commandId }.getBoolean("ok"))
   link.bluetooth.send(command)
   assertTrue(link.bluetooth.next { it.optString("type")=="result" && it.optString("id")==commandId }.getBoolean("ok"))
   assertEquals(1,peer.requests.count { it.first=="answerCall" })
   assertEquals(id,peer.requests.single { it.first=="answerCall" }.second.getString("callId"))
   service.getSharedPreferences("settings",0).edit().putBoolean("enable.call_control",false).commit()
   link.lan.send(command)
   assertFalse(link.lan.next { it.optString("type")=="result" && it.optString("id")==commandId }.getBoolean("ok"))
   assertEquals(1,peer.requests.count { it.first=="answerCall" })
  } } finally { controller.destroy() }
 }
 @Test fun notificationOnlySharingUsesPhoneEventsWithoutEnablingCommandsOrProviderEventSharing() {
  val controller=Robolectric.buildService(CompanionService::class.java).create(); val service=controller.get(); val peer=Peer()
  installPhone(service)
  service.getSharedPreferences("settings",0).edit().putBoolean("enable.call_notifications",true).commit()
  val relay=attach(service,peer)
  try { TestConnection(service).use { link ->
   service.features.callControl.publish(); await { relay.snapshot().optString("integration_state")=="connected" }
   peer.snapshot=state(2)
   peer.event(JSONObject().put("version",1).put("sequence",1).put("event","CALL_INCOMING").put("data",JSONObject()))
   await { link.lan.messages.any { it.optString("feature")=="call_notifications" && it.getJSONObject("data").optString("state")=="ringing" } }
   val incoming=link.lan.next { it.optString("feature")=="call_notifications" && it.getJSONObject("data").optString("state")=="ringing" }
   assertEquals("15550123",incoming.getJSONObject("data").getString("number"))
   peer.event(JSONObject().put("version",1).put("sequence",2).put("event","CONTACT_UPDATED").put("data",JSONObject()))
   await { relay.snapshot().optJSONObject("phone_event")?.optString("event")=="CONTACT_UPDATED" }
   Shadows.shadowOf(Looper.getMainLooper()).idle()
   assertFalse(link.lan.messages.any { it.optString("feature")=="call_control" || it.optJSONObject("data")?.optJSONObject("phone_event")?.optString("event")=="CONTACT_UPDATED" })
   val commandId="bc".repeat(16)
   link.lan.send(JSONObject().put("type","command").put("id",commandId).put("feature","call_control").put("action","mute").put("data",JSONObject().put("muted",true)))
   assertFalse(link.lan.next { it.optString("type")=="result" && it.optString("id")==commandId }.getBoolean("ok"))
   assertFalse(peer.requests.any { it.first=="setMuted" })
  } } finally { controller.destroy() }
 }

 @Test fun stoppingDuringAnInflightSnapshotCannotRestorePrivateDataOrDeliverOldEvents() {
  val peer=Peer(); val received=mutableListOf<JSONObject>(); val relay=bridge(peer,received)
  val entered=java.util.concurrent.CountDownLatch(1); val release=java.util.concurrent.CountDownLatch(1)
  peer.requestGate=entered to release
  try {
   relay.watch(true); assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS))
   relay.watch(false); release.countDown()
   val worker=org.robolectric.util.ReflectionHelpers.getField<java.util.concurrent.ThreadPoolExecutor>(relay,"executor")
   worker.submit {}.get(5,java.util.concurrent.TimeUnit.SECONDS)
   Shadows.shadowOf(Looper.getMainLooper()).idle()
   assertEquals("disconnected",relay.snapshot().getString("integration_state"))
   assertFalse(relay.snapshot().has("phone_state")); assertTrue(received.isEmpty())
  } finally { release.countDown(); relay.close() }
 }

}
