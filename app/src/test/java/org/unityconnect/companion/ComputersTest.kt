package org.unityconnect.companion

import android.content.Context
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class ComputersTest {
 private val linux="ab".repeat(32)
 private val windows="cd".repeat(32)
 @Test fun migrationPreservesLegacyCiphertextAndIdentity() {
  val context=RuntimeEnvironment.getApplication() as Context
  val prefs=context.getSharedPreferences("settings",0)
  prefs.edit().clear().putString("fingerprint",linux).putString("host","linux.local").putString("transport","lan").commit()
  val identity=context.getSharedPreferences("identity",0)
  identity.edit().clear().putString("credential","existing-encrypted-value").putString("id","phone-identity").commit()
  val computers=Computers(context)
  assertEquals("existing-encrypted-value",identity.getString("credential.$linux",null))
  assertFalse(identity.contains("credential")); assertEquals("phone-identity",identity.getString("id",null))
  computers.save(Computer(windows,"windows.local",transport="lan"))
  assertEquals(2,computers.all().size); assertEquals(windows,computers.selected())
  assertEquals("existing-encrypted-value",identity.getString("credential.$linux",null))
  Computers(context).select(computers.all().first { it.fingerprint==linux })
  assertEquals("linux.local",prefs.getString("host",null))
  computers.forget(windows)
  assertEquals(listOf(linux),Computers(context).all().map { it.fingerprint })
 }
 @Test fun independentComputersRouteActionsRepliesAndDisconnects() {
  val controller=Robolectric.buildService(CompanionService::class.java).create()
  val service=controller.get(); service.connection.stop()
  service.getSharedPreferences("settings",0).edit().clear().putBoolean("enable.find",true).commit()
  val computers=Computers(service)
  computers.save(Computer(linux,"linux.local",transport="lan")); computers.save(Computer(windows,"windows.local",transport="lan"))
  val a=TestConnection.Peer(); val b=TestConnection.Peer()
  val connection=Connection(service,{"ef".repeat(32)},{},{ endpoint,opening -> (if(endpoint.host=="linux.local") a else b).channel().also(opening) })
  service.connection=connection; connection.start()
  fun await(test:()->Boolean) { val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(6); while(!test()) { check(System.nanoTime()<end); Thread.sleep(10) } }
  try {
   await { connection.connectedComputers.size==2 && connection.desktopAvailable("lock") }
   @Suppress("UNCHECKED_CAST") val modules=service.features.modules as MutableMap<String,Feature>
   modules["ringer"]=object:Feature {
    override val id="ringer"
    override fun capability()=cap(id)
    override fun command(action:String,data:JSONObject)=JSONObject().put("origin",data.getString("origin"))
   }
   val left="12".repeat(16); val right="34".repeat(16)
   a.send(JSONObject().put("type","command").put("id",left).put("feature","ringer").put("action","fixture").put("data",JSONObject().put("origin","linux")))
   b.send(JSONObject().put("type","command").put("id",right).put("feature","ringer").put("action","fixture").put("data",JSONObject().put("origin","windows")))
   assertEquals("linux",a.next { it.optString("id")==left }.getJSONObject("data").getString("origin"))
   assertEquals("windows",b.next { it.optString("id")==right }.getJSONObject("data").getString("origin"))
   assertFalse(a.messages.any { it.optString("id")==right }); assertFalse(b.messages.any { it.optString("id")==left })
   connection.request("lock","lock") { _,_-> }
   assertEquals("lock",b.next { it.optString("type")=="request" }.getString("feature"))
   computers.select(computers.all().first { it.fingerprint==linux })
   connection.request("lock","lock") { _,_-> }
   assertEquals("lock",a.next { it.optString("type")=="request" }.getString("feature"))
   val event=JSONObject().put("type","event").put("feature","battery").put("data",JSONObject().put("level",50))
   assertTrue(connection.send(event))
   a.next { it.optString("feature")=="battery" }; b.next { it.optString("feature")=="battery" }
   computers.forget(windows); connection.start()
   await { b.closed && connection.connectedComputers==setOf(linux) }
   assertFalse(a.closed); assertTrue(connection.ready)
  } finally { connection.stop(); controller.destroy() }
 }
 @Test fun transportFallbackNeverSelectsAnotherComputer() {
  val routes=ConnectionRoutes<Any>(); val a=Any(); val b=Any()
  routes.put(LinkKind.BLUETOOTH,a,linux); routes.put(LinkKind.LAN,b,windows)
  assertSame(a,routes.select("files",linux)); assertSame(b,routes.select("lock",windows))
  routes.remove(LinkKind.BLUETOOTH,a)
  assertNull(routes.select("files",linux)); assertSame(b,routes.select("files",windows))
 }
}
