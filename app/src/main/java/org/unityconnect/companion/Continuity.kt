package org.unityconnect.companion

import android.app.*
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.*
import android.widget.Toast
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors

internal class Continuity(service: CompanionService) : Module(service, ID) {
 private val main = Handler(Looper.getMainLooper())
 private val usage = Executors.newSingleThreadExecutor()
 private val notices = service.getSystemService(NotificationManager::class.java)
 private val seen = linkedSetOf<Pair<String, String>>()
 private var screenGeneration = 0
 private var pending: Offer? = null
 private data class Offer(val id: String, val pin: String, val target: ContinuityTargets.App, val until: Long)

 init {
  notices.createNotificationChannel(NotificationChannel(CHANNEL, "App continuity", NotificationManager.IMPORTANCE_DEFAULT).apply {
   description = "Continue apps from your paired laptop"
   lockscreenVisibility = Notification.VISIBILITY_PRIVATE
  })
  notices.cancel(NOTIFICATION)
 }

 override fun capability() = status(reason = if (!hasUsageAccess(service)) "Allow Usage access to send phone apps" else "")

 fun screenOn() { screenGeneration++ }

 fun screenOff() {
  val pin = service.connection.continuityComputer() ?: return
  if (!enabled() || !hasUsageAccess(service)) return
  val generation = ++screenGeneration
  val captureTime = System.currentTimeMillis()
  val until = SystemClock.elapsedRealtime() + LIFETIME
  runCatching {
   usage.execute {
    val app = runCatching {
     val stats = service.getSystemService(UsageStatsManager::class.java)
     val events = stats.queryEvents(captureTime - 3 * 60 * 60_000L, captureTime + 1) ?: return@runCatching null
     var latest: String? = null
     val event = UsageEvents.Event()
     while (events.getNextEvent(event)) {
      if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED && event.packageName != "com.android.systemui")
       latest = event.packageName
     }
     latest?.let { pkg -> ContinuityTargets.foregroundApp(service, pkg)?.let { pkg to it } }
    }.getOrNull() ?: return@execute
    main.post { offerWhenLocked(generation, pin, app, until) }
   }
  }
 }

 private fun offerWhenLocked(generation: Int, pin: String, app: Pair<String, String>, until: Long) {
  if (generation != screenGeneration || SystemClock.elapsedRealtime() >= until || !enabled() ||
   !hasUsageAccess(service) || service.connection.continuityComputer() != pin ||
   service.getSystemService(PowerManager::class.java).isInteractive) return
  val keyguard = service.getSystemService(KeyguardManager::class.java)
  if (!keyguard.isKeyguardLocked && !keyguard.isDeviceLocked) {
   main.postDelayed({ offerWhenLocked(generation, pin, app, until) }, 500)
   return
  }
  val name = Protocol.text(app.second.filterNot(Char::isISOControl).trim(), 256)
  if (name.isNotEmpty()) service.connection.sendContinuity(pin, JSONObject()
   .put("id", UUID.randomUUID().toString().replace("-", "")).put("package", app.first).put("name", name))
 }

 fun receive(pin: String, data: JSONObject) {
  val id = data.optString("id")
  val desktopId = data.optString("desktop_id")
  val name = data.optString("name").trim()
  if (data.length() != 3 || !Protocol.validId(id) || !desktopId.matches(DESKTOP_ID) ||
   name.isEmpty() || name.toByteArray().size > 256 || name.any(Char::isISOControl)) return
  val until = SystemClock.elapsedRealtime() + LIFETIME
  main.post {
   if (!canReceive() || service.connection.continuityComputer() != pin || !seen.add(pin to id)) return@post
   if (seen.size > 128) seen.remove(seen.first())
   val target = ContinuityTargets.resolve(service, desktopId, name) ?: return@post
   if (SystemClock.elapsedRealtime() >= until) return@post
   val identity = Uri.parse("unity-continuity://offer/$id")
   val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT
   val open = PendingIntent.getActivity(service, 0, Intent(service, ContinuityActivity::class.java).setData(identity), flags)
   val cancel = PendingIntent.getBroadcast(service, 0, Intent(service, ContinuityCancel::class.java).setData(identity), flags)
   pending = Offer(id, pin, target, until)
   val notification = Notification.Builder(service, CHANNEL).setSmallIcon(R.drawable.ic_unity_symbolic)
    .setContentTitle("Continue " + target.name + "?").setContentText("From your laptop")
    .setVisibility(Notification.VISIBILITY_PRIVATE).setCategory(Notification.CATEGORY_EVENT)
    .setContentIntent(open).setDeleteIntent(cancel).setAutoCancel(true).setTimeoutAfter(LIFETIME)
    .addAction(Notification.Action.Builder(null, "Continue", open).build())
    .addAction(Notification.Action.Builder(null, "Cancel", cancel).build()).build()
   runCatching { notices.notify(NOTIFICATION, notification) }
    .onSuccess { main.postDelayed({ dismiss(id) }, LIFETIME) }
    .onFailure { pending = null }
  }
 }

 // Notification actions run on the main thread. Take an offer before opening it.
 fun take(id: String): Intent? {
  val offer = pending?.takeIf { it.id == id } ?: return null
  dismiss(id)
  return offer.target.intent.takeIf {
   canReceive() && SystemClock.elapsedRealtime() < offer.until && service.connection.continuityComputer() == offer.pin
  }
 }

 fun dismiss(id: String) {
  if (pending?.id != id) return
  pending = null
  notices.cancel(NOTIFICATION)
 }

 fun settingsChanged() {
  main.post {
   val offer = pending ?: return@post
   if (!canReceive() || service.connection.continuityComputer() != offer.pin) dismiss(offer.id)
  }
 }

 fun close() {
  usage.shutdownNow()
  main.removeCallbacksAndMessages(null)
  notices.cancel(NOTIFICATION)
 }

 private fun canReceive() = enabled() && notices.areNotificationsEnabled() &&
  notices.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

 companion object {
  const val ID = "continuity"
  private const val CHANNEL = "unity.continuity"
  private const val NOTIFICATION = 84
  private const val LIFETIME = 60_000L
  private val DESKTOP_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,255}")

  fun hasUsageAccess(context: Context): Boolean = context.getSystemService(AppOpsManager::class.java)
   .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
 }
}

class ContinuityActivity : Activity() {
 override fun onCreate(saved: Bundle?) {
  super.onCreate(saved)
  val id = intent.data?.lastPathSegment.orEmpty()
  val target = CompanionService.instance?.features?.continuity?.take(id)
  if (target != null && runCatching { startActivity(target) }.isFailure)
   Toast.makeText(this, "This app is unavailable", Toast.LENGTH_SHORT).show()
  finish()
 }
}

class ContinuityCancel : BroadcastReceiver() {
 override fun onReceive(context: Context, intent: Intent) {
  CompanionService.instance?.features?.continuity?.dismiss(intent.data?.lastPathSegment.orEmpty())
 }
}
