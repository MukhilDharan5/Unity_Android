package org.unityconnect.companion

import android.Manifest
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ContinuityTest {
 @Test fun phoneLockOffersOnlyTheLastLaunchableApp() {
  val controller = Robolectric.buildService(CompanionService::class.java).create()
  val service = controller.get()
  val connection = TestConnection(service)
  val main = shadowOf(Looper.getMainLooper())
  try {
   service.getSharedPreferences("settings", 0).edit().putBoolean("enable.continuity", true).commit()
   val desktop = JSONArray().put(cap("lock")).put(cap(Continuity.ID))
   connection.lan.send(JSONObject().put("type", "capabilities").put("capabilities", desktop))
   connection.await { service.connection.desktopAvailable(Continuity.ID) }

   val component = ComponentName("com.whatsapp", "com.whatsapp.Main")
   val packages = shadowOf(service.packageManager)
   packages.addActivityIfNotPresent(component)
   packages.addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
   val stats = shadowOf(service.getSystemService(UsageStatsManager::class.java))
   val now = System.currentTimeMillis()
   stats.addEvent("test.earlier", now - 20, UsageEvents.Event.ACTIVITY_RESUMED)
   stats.addEvent(component.packageName, now - 10, UsageEvents.Event.ACTIVITY_RESUMED)
   stats.addEvent("com.android.systemui", now - 1, UsageEvents.Event.ACTIVITY_RESUMED)
   shadowOf(service.getSystemService(AppOpsManager::class.java))
    .setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), service.packageName, AppOpsManager.MODE_ALLOWED)
   shadowOf(service.getSystemService(PowerManager::class.java)).setIsInteractive(false)
   shadowOf(service.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(true)
   service.features.continuity.screenOff()
   val isOffer: (JSONObject) -> Boolean = { it.optString("type") == "event" && it.optString("feature") == Continuity.ID }
   connection.await { main.idle(); connection.lan.messages.any(isOffer) }
   val offer = connection.lan.next(isOffer).getJSONObject("data")
   assertEquals("com.whatsapp", offer.getString("package"))
   assertTrue(offer.getString("name").isNotBlank())
   assertTrue(Protocol.validId(offer.getString("id")))
   assertEquals(3, offer.length())
  } finally {
   connection.close()
   controller.destroy()
   main.idle()
  }
 }

 @Test fun negotiatedOffersHaveOneShotContinueAndCancelActions() {
  val controller = Robolectric.buildService(CompanionService::class.java).create()
  val service = controller.get()
  shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
  val connection = TestConnection(service)
  val main = shadowOf(Looper.getMainLooper())
  val manager = service.getSystemService(NotificationManager::class.java)
  val prefs = service.getSharedPreferences("settings", 0)
  fun popup(): Notification? = manager.activeNotifications
   .firstOrNull { it.notification.channelId == "unity.continuity" }?.notification
  fun negotiate(status: String) {
   val capabilities = JSONArray().put(cap("lock")).put(cap(Continuity.ID, status))
   connection.lan.send(JSONObject().put("type", "capabilities").put("capabilities", capabilities))
  }
  fun offer(id: String, desktopId: String = "com.rtosta.zapzap.desktop", name: String = "WhatsApp") {
   val data = JSONObject().put("id", id).put("desktop_id", desktopId).put("name", name)
   connection.lan.send(JSONObject().put("type", "event").put("feature", Continuity.ID).put("data", data))
   connection.lan.send(JSONObject().put("type", "ping"))
   connection.lan.next { it.optString("type") == "pong" }
   main.idle()
  }
  try {
   assertEquals("disabled", service.features.continuity.capability().getString("status"))
   assertTrue(service.features.capabilities().length() <= 40)
   negotiate("available")
   connection.await { service.connection.desktopAvailable(Continuity.ID) }
   offer("a".repeat(32))
   assertNull(popup())

   prefs.edit().putBoolean("enable.continuity", true).commit()
   service.features.publish()
   val capabilities = connection.lan.next {
    it.optJSONArray("capabilities")?.toString()?.contains("\"id\":\"continuity\",\"status\":\"available\"") == true
   }
   assertTrue(capabilities.getJSONArray("capabilities").toString().contains("\"id\":\"health\""))
   offer("b".repeat(32), "https://example.test/", "Unknown")
   assertNull(popup())

   offer("c".repeat(32))
   val first = checkNotNull(popup())
   assertEquals("Continue WhatsApp?", first.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
   assertEquals(listOf("Continue", "Cancel"), first.actions.map { it.title.toString() })
   val previous = shadowOf(first.actions[0].actionIntent).savedIntent.data!!.lastPathSegment!!
   first.actions[1].actionIntent.send()
   main.idle()
   assertNull(popup())
   assertNull(service.features.continuity.take(previous))
   offer("c".repeat(32))
   assertNull(popup())

   offer("d".repeat(32), "com.google.android.apps.youtube.music", "YouTube Music")
   val second = checkNotNull(popup())
   val selected = shadowOf(second.contentIntent).savedIntent.data!!.lastPathSegment!!
   assertEquals("https://music.youtube.com/", service.features.continuity.take(selected)?.dataString)
   assertNull(service.features.continuity.take(selected))
   offer("e".repeat(32))
   assertNotNull(popup())
   negotiate("disabled")
   connection.await { !service.connection.desktopAvailable(Continuity.ID) }
   connection.lan.send(JSONObject().put("type", "ping"))
   connection.lan.next { it.optString("type") == "pong" }
   main.idle()
   assertNull(popup())
  } finally {
   connection.close()
   controller.destroy()
   main.idle()
  }
 }
}
