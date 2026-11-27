package org.unityconnect.companion

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class UnityKeyboard : InputMethodService() {
 companion object { @Volatile var instance: UnityKeyboard? = null }
 override fun onCreate() { super.onCreate(); instance = this; CompanionService.instance?.features?.publish() }
 override fun onDestroy() { instance = null; CompanionService.instance?.features?.publish(); super.onDestroy() }
 fun commit(text: String): Boolean = currentInputConnection?.commitText(text, 1) ?: false
}
class UnityAccessibility : AccessibilityService() {
 companion object { @Volatile var instance: UnityAccessibility? = null }
 override fun onServiceConnected() { instance = this; CompanionService.instance?.features?.publish() }
 override fun onDestroy() { instance = null; CompanionService.instance?.features?.publish(); super.onDestroy() }
 override fun onAccessibilityEvent(event: AccessibilityEvent?) { }
 override fun onInterrupt() { }
 fun gesture(data: JSONObject, swipe: Boolean, completed: (Boolean) -> Unit) {
  val metrics = resources.displayMetrics
  fun coordinate(key: String): Float { val n = data.getDouble(key); require(n.isFinite() && n in 0.0..1.0); return n.toFloat() }
  val path = Path().apply { moveTo(coordinate("x") * metrics.widthPixels, coordinate("y") * metrics.heightPixels)
   if (swipe) lineTo(coordinate("end_x") * metrics.widthPixels, coordinate("end_y") * metrics.heightPixels) }
  val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, if (swipe) 300 else 60)).build()
  val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
   override fun onCompleted(gesture: GestureDescription?) { completed(true) }
   override fun onCancelled(gesture: GestureDescription?) { completed(false) }
  }, null)
  if (!accepted) completed(false)
 }
}
/** Narrow input commands: argv is passed directly, with no shell interpretation. */
internal object RemoteInputArguments {
 fun command(action: String, data: JSONObject, width: Int, height: Int): List<String> {
  require(width in 1..16384 && height in 1..16384) { "Phone display dimensions are unavailable ($width × $height)" }
  val fields = when (action) { "text" -> setOf("text"); "tap" -> setOf("x", "y"); "swipe" -> setOf("x", "y", "end_x", "end_y"); else -> error("Unsupported remote input") }
  require(data.keys().asSequence().toSet() == fields) { "Invalid remote input fields" }
  if (action == "text") {
   val text = data.getString("text")
   require(text.isNotEmpty() && text.toByteArray(Charsets.UTF_8).size <= 4096)
   require(text.all { it in ' '..'~' } && "%s" !in text) { "Select Unity keyboard and focus a text field for Unicode or special text" }
   return listOf("/system/bin/input", "text", text.replace(" ", "%s"))
  }
  fun point(key: String, edge: Int): String {
   val value = data.getDouble(key)
   require(value.isFinite() && value in 0.0..1.0) { "Touch coordinates must be between 0 and 1" }
   return (value * (edge - 1)).toInt().toString()
  }
  val args = mutableListOf("/system/bin/input", action, point("x", width), point("y", height))
  if (action == "swipe") args.addAll(listOf(point("end_x", width), point("end_y", height), "300"))
  return args
 }
}
class RemoteInputFeature(
 service: CompanionService,
 private val privilegedAvailable: () -> Boolean = { service.features.privileged.available() },
 private val inject: (String, JSONObject) -> Unit = { action, data -> service.features.privileged.access().remoteInput(action, data.toString()) }
) : Module(service, "remote_input") {
 override fun capability() = status(UnityKeyboard.instance != null || UnityAccessibility.instance != null || privilegedAvailable(),
  "Allow Unity in Shizuku for typing and touch, or select Unity keyboard / enable Unity remote touch")
 override fun command(action: String, data: JSONObject): JSONObject {
  check(enabled()) { "Enable Remote keyboard and touch on this phone" }
  require(action in setOf("text", "tap", "swipe"))
  if (action == "text") {
   val text = data.getString("text"); require(text.toByteArray(Charsets.UTF_8).size <= 4096)
   if (UnityKeyboard.instance != null && onMain { JSONObject().put("typed", UnityKeyboard.instance?.commit(text) == true) }.getBoolean("typed"))
    return JSONObject().put("state", "typed")
  }
  if (privilegedAvailable()) {
   // Validate before binding; the owner-authenticated service validates again.
   RemoteInputArguments.command(action, data, 1, 1)
   inject(action, data)
   return JSONObject().put("state", if (action == "text") "typed" else "performed")
  }
  check(action != "text") { "Select Unity keyboard and focus a text field, or start Shizuku and allow Unity" }
  val future = CompletableFuture<Boolean>()
  Handler(Looper.getMainLooper()).post {
   try { (UnityAccessibility.instance ?: error("Enable Unity remote touch or allow Unity in Shizuku")).gesture(data, action == "swipe") { future.complete(it) } }
   catch (e: Exception) { future.completeExceptionally(e) }
  }
  check(future.get(5, TimeUnit.SECONDS)) { "Phone gesture cancelled" }
  return JSONObject().put("state", "performed")
 }
}
