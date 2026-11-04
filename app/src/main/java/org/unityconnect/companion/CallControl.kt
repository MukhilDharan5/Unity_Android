package org.unityconnect.companion

import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/** All phone operations are delegated to the independently installed Unity Phone app. */
class CallControl(service: CompanionService) : Module(service, "call_control") {
 internal val phoneBridge = PhoneDialerBridge(service, ::forward)
 private val main = Handler(Looper.getMainLooper())
 private var lastCapabilities = ""
 internal fun dependencyProblem() = phoneBridge.problem()
 override fun capability() = if (!enabled()) status() else dependencyProblem()?.let { cap(id, "user_action_required", it) } ?: status()
 fun settingsChanged() {
  if (Looper.myLooper() != Looper.getMainLooper()) { main.post { settingsChanged() }; return }
  phoneBridge.watch(enabled() || service.features.calls.sharingEnabled())
 }
 fun publish() {
  if (Looper.myLooper() != Looper.getMainLooper()) { main.post { publish() }; return }
  settingsChanged(); forward(phoneBridge.snapshot())
 }
 private fun forward(snapshot: JSONObject) {
  service.uiChanged()
  if (!service.connection.ready) return
  // Clear stale call state on revocation/disconnection as well as publishing live updates.
  if (enabled()) runCatching { service.event(id, snapshot) }
  service.features.calls.publish(snapshot)
  val capabilities = service.features.capabilities()
  if (capabilities.toString() != lastCapabilities) {
   lastCapabilities = capabilities.toString()
   service.connection.send(JSONObject().put("type", "capabilities").put("capabilities", capabilities))
  }
 }
 override fun command(action: String, data: JSONObject): JSONObject {
  check(enabled()) { "Enable call management in Unity" }
  check(PhoneDialerBridge.requirement(service) == null) { PhoneDialerBridge.requirement(service).orEmpty() }
  return phoneBridge.command(action, data)
 }
 fun close() { phoneBridge.close() }
}
