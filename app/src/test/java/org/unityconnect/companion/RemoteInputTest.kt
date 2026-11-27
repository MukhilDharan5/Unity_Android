package org.unityconnect.companion

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemoteInputTest {
 @Test fun authorizedShizukuWorksWithoutChangingKeyboardOrAccessibility() {
  val controller = Robolectric.buildService(CompanionService::class.java).create()
  val service = controller.get()
  var authorized = true
  val sent = mutableListOf<String>()
  val feature = RemoteInputFeature(service, { authorized }, { action, _ -> sent.add(action) })
  try {
   assertEquals("disabled", feature.capability().getString("status"))
   assertThrows(IllegalStateException::class.java) { feature.command("tap", JSONObject().put("x", .5).put("y", .5)) }
   assertTrue(sent.isEmpty())
   service.getSharedPreferences("settings", 0).edit().putBoolean("enable.remote_input", true).commit()
   assertEquals("available", feature.capability().getString("status"))
   assertEquals("performed", feature.command("tap", JSONObject().put("x", .5).put("y", .5)).getString("state"))
   assertEquals("typed", feature.command("text", JSONObject().put("text", "hello phone")).getString("state"))
   assertEquals(listOf("tap", "text"), sent)
   authorized = false
   assertEquals("permission_required", feature.capability().getString("status"))
   assertThrows(IllegalStateException::class.java) { feature.command("text", JSONObject().put("text", "blocked")) }
   assertEquals(2, sent.size)
  } finally { controller.destroy() }
 }

 @Test fun physicalTouchBoundsAndSpecialTextAreValidatedBeforeInjection() {
  assertThrows(IllegalArgumentException::class.java) {
   RemoteInputArguments.command("tap", JSONObject().put("x", .5).put("y", .5), 0, 0)
  }
  assertEquals(listOf("/system/bin/input", "tap", "1079", "0"),
   RemoteInputArguments.command("tap", JSONObject().put("x", 1).put("y", 0), 1080, 2340))
  assertEquals(listOf("/system/bin/input", "swipe", "0", "2339", "1079", "0", "300"),
   RemoteInputArguments.command("swipe", JSONObject().put("x", 0).put("y", 1).put("end_x", 1).put("end_y", 0), 1080, 2340))
  val literal = "hello; $() `id`"
  assertEquals(listOf("/system/bin/input", "text", literal.replace(" ", "%s")),
   RemoteInputArguments.command("text", JSONObject().put("text", literal), 1080, 2340))
  for (text in listOf("தமிழ்", "literal%s", "line\nbreak", "x".repeat(4097)))
   assertThrows(IllegalArgumentException::class.java) { RemoteInputArguments.command("text", JSONObject().put("text", text), 1080, 2340) }
  for (data in listOf(JSONObject().put("x", 1.1).put("y", 0), JSONObject().put("x", 0).put("y", 0).put("script", "id")))
   assertThrows(IllegalArgumentException::class.java) { RemoteInputArguments.command("tap", data, 1080, 2340) }
 }
}
