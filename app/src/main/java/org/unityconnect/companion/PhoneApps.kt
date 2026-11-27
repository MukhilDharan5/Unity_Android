package org.unityconnect.companion

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import java.io.ByteArrayOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal fun validAppPackage(value: String) = value.length in 1..255 &&
 value.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*"))

/** Only launcher apps in the current Android profile are shared. */
class PhoneApps(service: CompanionService) : Module(service, "apps") {
 override fun capability() = status(service.features.privileged.available(), "Start Shizuku and allow Unity to open phone apps in a virtual display")
 fun requireApp(packageName: String) {
  check(enabled()) { "Enable Phone apps on the phone" }
  require(validAppPackage(packageName)) { "Invalid app package" }
  check(service.packageManager.getLaunchIntentForPackage(packageName) != null) { "This app is no longer installed or cannot be opened" }
 }
 override fun command(action: String, data: JSONObject): JSONObject {
  check(enabled()) { "Enable Phone apps on the phone" }
  if (action == "icon") {
   require(data.length() == 1 && data.get("package") is String)
   val pkg = data.getString("package"); requireApp(pkg)
   val drawable = service.packageManager.getApplicationIcon(pkg)
   val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
   try {
    drawable.setBounds(0, 0, 64, 64); drawable.draw(Canvas(bitmap))
    val output = ByteArrayOutputStream()
    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "Could not load app icon" }
    val bytes = output.toByteArray(); check(bytes.size <= 24576) { "App icon exceeds size limit" }
    return JSONObject().put("package", pkg).put("icon", JSONObject().put("mime", "image/png")
     .put("width", 64).put("height", 64).put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)))
   } finally { bitmap.recycle() }
  }
  require(action == "list" && data.length() == 0)
  val manager = service.packageManager
  val apps = manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
   .filter { it.activityInfo.enabled && it.activityInfo.applicationInfo.enabled && validAppPackage(it.activityInfo.packageName) }
   .distinctBy { it.activityInfo.packageName }
   .map { it.activityInfo.packageName to it.loadLabel(manager).toString().take(128) }
   .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.second })
  // Bound replies below the control protocol frame limit, even with many apps.
  val page = JSONArray()
  var bytes = 0
  for ((pkg, name) in apps) {
   val item = JSONObject().put("package", pkg).put("name", name)
   bytes += item.toString().toByteArray(Charsets.UTF_8).size + 1
   if (bytes > 60000 || page.length() >= 500) break
   page.put(item)
  }
  return JSONObject().put("apps", page).put("truncated", apps.size > page.length()).put("desktop_modes", SamsungDesktop.modes(manager))
 }
}
