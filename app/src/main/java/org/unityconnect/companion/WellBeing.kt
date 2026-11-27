package org.unityconnect.companion

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.util.Base64
import java.io.ByteArrayOutputStream
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Read-only Usage Access integration, plus display summaries for Unity WellBeing. */
internal class WellBeingFeature(service: CompanionService) : Module(service, "wellbeing") {
 private var token = ""
 private var records = emptyList<UsageInterval>()
 private var expires = 0L
 private val iconOffsets = mutableMapOf<String, Int>()
 private val iconCache = android.util.LruCache<String, String>(128)
 override fun capability(): JSONObject {
  val allowed = Continuity.hasUsageAccess(service)
  return status(allowed, if (allowed) "" else "Allow Usage access for screen time")
 }

 @Synchronized override fun command(action: String, data: JSONObject): JSONObject {
  check(enabled() && Continuity.hasUsageAccess(service)) { "Enable Screen time and allow Usage access" }
  check(Looper.myLooper() != Looper.getMainLooper()) { "Read usage on Unity's command worker" }
  require(data.toString().toByteArray().size <= 1024)
  return when (action) {
   "summary" -> WellBeingSummary.send(service, data)
   "read" -> {
    require(data.keys().asSequence().toSet() == setOf("start_ms", "end_ms"))
    val start = integer(data, "start_ms"); val end = integer(data, "end_ms")
    val now = System.currentTimeMillis()
    require(start >= now - 8 * DAY && end > start && end - start <= 26 * 3600000L && end <= now + 120000) { "Invalid usage range or device clock" }
    val usage = service.getSystemService(UsageStatsManager::class.java)
    val events = usage.queryEvents((start - DAY).coerceAtLeast(0), minOf(end, now))
      ?: error("Unlock your phone before syncing screen time")
    val input = mutableListOf<UsagePoint>()
    val event = UsageEvents.Event()
    while (events.getNextEvent(event)) {
     check(input.size < 200000) { "Too many usage events; request a shorter range" }
     input += UsagePoint(event.timeStamp, event.eventType, event.packageName.orEmpty(), event.className.orEmpty())
    }
    records = UsageTimeline.intervals(input, start, minOf(end, now))
    iconOffsets.clear()
    check(records.size <= 30000) { "Too many usage intervals" }
    token = UUID.randomUUID().toString().replace("-", "")
    expires = android.os.SystemClock.elapsedRealtime() + 5 * 60_000
    JSONObject().put("version", 1).put("summary_version", 1).put("source", "android_usage_events").put("token", token)
     .put("count", records.size).put("start_ms", start).put("end_ms", end).put("phone_now_ms", now)
     .put("available", records.isNotEmpty() || input.any { it.at >= start })
     .put("coverage_start_ms", maxOf(start, input.minOfOrNull { it.at } ?: end))
   }
   "page" -> {
    require(data.keys().asSequence().toSet() == setOf("token", "offset"))
    require(data.getString("token") == token && token.isNotEmpty() && android.os.SystemClock.elapsedRealtime() < expires) { "Usage snapshot expired; retry sync" }
    val rawOffset = integer(data, "offset")
    require(rawOffset >= 0 && rawOffset < records.size.toLong())
    val offset = rawOffset.toInt()
    val items = JSONArray()
    val icons = JSONObject()
    var size = 256
    for (index in offset until minOf(offset + 64, records.size)) {
     val record = records[index]
     val manager = service.packageManager
     val app = record.app.take(256)
     val name = runCatching { manager.getApplicationInfo(app, 0).loadLabel(manager).toString() }.getOrDefault(app)
     val item = JSONObject().put("app", app).put("name", Protocol.text(name.filterNot(Char::isISOControl), 256).ifBlank { app })
      .put("start_ms", record.start).put("end_ms", record.end)
     val firstOffset = iconOffsets[app]
     val icon = if (firstOffset == null || firstOffset == offset) appIcon(app) else ""
     val includeIcon = icon.isNotEmpty() && !icons.has(app)
     val json = item.toString()
     val cost = json.length + 5 * json.count { it.code > 127 } + 12 +
      if (includeIcon) icon.length + 2 * app.length + 12 else 0
     // Stay below the desktop's page limit, including escaped names and framing.
     if (size + cost > 32 * 1024) break
     size += cost
     items.put(item)
     if (includeIcon) {
      icons.put(app, icon)
      iconOffsets[app] = offset
     }
    }
    JSONObject().put("token", token).put("offset", offset).put("records", items).put("icons", icons)
   }
   else -> error("Unsupported screen time action")
  }
 }
 private fun appIcon(app: String): String {
  if (!validAppPackage(app)) return ""
  iconCache.get(app)?.let { return it }
  val encoded = runCatching {
   val drawable = service.packageManager.getApplicationIcon(app)
   val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
   try {
    drawable.setBounds(0, 0, bitmap.width, bitmap.height)
    drawable.draw(Canvas(bitmap))
    val out = ByteArrayOutputStream()
    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) && out.size() <= 5000)
    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
   } finally {
    bitmap.recycle()
   }
  }.getOrDefault("")
  iconCache.put(app, encoded)
  return encoded
 }
 private fun integer(data: JSONObject, key: String): Long {
  val value = data.get(key)
  require(value is Long || value is Int) { "Expected integer: $key" }
  return (value as Number).toLong()
 }
 companion object { private const val DAY = 86400000L }
}

internal data class UsagePoint(val at: Long, val type: Int, val app: String = "", val activity: String = "")
internal data class UsageInterval(val app: String, val start: Long, val end: Long)

/** Latest resumed activity wins. Lock, display-off and shutdown end attention. */
internal object UsageTimeline {
 fun intervals(points: List<UsagePoint>, start: Long, end: Long): List<UsageInterval> {
  val result = mutableListOf<UsageInterval>()
  var foreground: UsagePoint? = null
  var interactive = true
  var locked = false
  fun finish(at: Long) {
   foreground?.let {
    val a = maxOf(start, it.at); val b = minOf(end, at)
    if (a < b && it.app.isNotEmpty() && it.app != "com.android.systemui") result += UsageInterval(it.app, a, b)
   }
   foreground = null
  }
  for (point in points.sortedBy { it.at }) {
   if (point.at >= end) break
   when (point.type) {
    UsageEvents.Event.ACTIVITY_RESUMED -> { finish(point.at); if (interactive && !locked) foreground = point }
    UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> {
     if (foreground?.let { it.app == point.app && it.activity == point.activity } == true) finish(point.at)
    }
    UsageEvents.Event.SCREEN_NON_INTERACTIVE -> { finish(point.at); interactive = false }
    UsageEvents.Event.SCREEN_INTERACTIVE -> { interactive = true }
    UsageEvents.Event.KEYGUARD_SHOWN -> { finish(point.at); locked = true }
    UsageEvents.Event.KEYGUARD_HIDDEN -> { locked = false }
    UsageEvents.Event.DEVICE_SHUTDOWN, UsageEvents.Event.DEVICE_STARTUP -> { finish(point.at); interactive = false }
   }
  }
  finish(end)
  return result
 }
}
