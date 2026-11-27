package org.unityconnect.companion

import android.media.AudioManager
import android.os.Looper
import android.widget.Spinner
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class MediaOutputTest {
 @Test fun shellPackageContextsKeepANonNullApplicationContext() {
  val app=RuntimeEnvironment.getApplication()
  val base=object : android.content.ContextWrapper(app) { override fun getApplicationContext(): android.content.Context? = null }
  val wrapped=systemApplicationContext(base)
  assertSame(wrapped,wrapped.applicationContext); assertEquals(app.packageName,wrapped.packageName)
 }

 @Test fun systemOutputsIncludeTheSelectedRouteWhenDiscoveryIsEmpty() {
  fun route(id: String,system: Boolean): android.media.MediaRoute2Info {
   val builder=android.media.MediaRoute2Info.Builder(id,id).addFeature(android.media.MediaRoute2Info.FEATURE_LIVE_AUDIO)
   builder.javaClass.getMethod("setSystemRoute",Boolean::class.javaPrimitiveType).invoke(builder,system)
   return builder.build()
  }
  val speaker=route("speaker",true);val bluetooth=route("bluetooth",true);val cast=route("cast",false)
  assertEquals(listOf(speaker),systemMediaChoices(emptyList(),listOf(speaker)))
  assertEquals(listOf(speaker,bluetooth),systemMediaChoices(listOf(speaker,bluetooth,cast),listOf(speaker)))
 }

 private class Outputs : MediaOutputAccess {
  var current="a".repeat(32)
  val writes=mutableListOf<String>()
  override fun snapshot()=JSONObject().put("available",true).put("supported",true).put("selected",current).put("error","").put("routes",JSONArray(listOf("a".repeat(32) to "Phone speaker","b".repeat(32) to "Headphones").map { (id,name) -> JSONObject().put("id",id).put("name",name).put("selected",id==current) }))
  override fun select(id: String): JSONObject { require(id in listOf("a".repeat(32),"b".repeat(32)));writes+=id;current=id;return snapshot() }
 }
 @Test fun readsAndRemoteSnapshotsNeverSelectAnOutputAndCallsBlockMediaChanges() {
  val controller=Robolectric.buildService(CompanionService::class.java).create();val service=controller.get();val outputs=Outputs()
  service.getSharedPreferences("settings",0).edit().putBoolean("enable.media",true).commit();service.features.sound.outputAccess=outputs
  try {
   repeat(3) { service.features.sound.command("outputs",JSONObject().put("source","phone")) }
   assertTrue(outputs.writes.isEmpty())
   service.features.sound.command("media_output",JSONObject().put("source","phone").put("output","b".repeat(32)))
   assertEquals(listOf("b".repeat(32)),outputs.writes)
   assertEquals("b".repeat(32),service.features.sound.phoneState().getJSONObject("media_output").getString("selected"))
   val audio=service.getSystemService(AudioManager::class.java);audio.mode=AudioManager.MODE_IN_COMMUNICATION
   assertThrows(IllegalStateException::class.java) { service.features.sound.command("media_output",JSONObject().put("source","phone").put("output","a".repeat(32))) }
   assertEquals(1,outputs.writes.size)
   assertThrows(IllegalArgumentException::class.java) { service.features.sound.command("outputs",JSONObject().put("source","desktop")) }
  } finally { controller.destroy();Shadows.shadowOf(Looper.getMainLooper()).idle() }
 }
 @Test fun changingThePickerAloneDoesNotChangePhoneRouting() {
  val controller=Robolectric.buildService(CompanionService::class.java).create();val service=controller.get();val outputs=Outputs()
  service.getSharedPreferences("settings",0).edit().putBoolean("enable.media",true).commit();service.features.sound.outputAccess=outputs
  service.features.sound.command("outputs",JSONObject().put("source","phone"))
  val activity=Robolectric.buildActivity(MediaActivity::class.java).setup()
  try {
   val picker=activity.get().findViewById<Spinner>(R.id.phone_media_output)
   assertEquals(2,picker.count);picker.setSelection(1);Shadows.shadowOf(Looper.getMainLooper()).idle()
   service.features.sound.command("outputs",JSONObject().put("source","phone"));Shadows.shadowOf(Looper.getMainLooper()).idle()
   assertTrue(outputs.writes.isEmpty());assertEquals(AudioManager.MODE_NORMAL,service.getSystemService(AudioManager::class.java).mode)
  } finally { activity.pause().stop().destroy();controller.destroy();Shadows.shadowOf(Looper.getMainLooper()).idle() }
 }
}
