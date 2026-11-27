package org.unityconnect.companion

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import org.json.JSONObject
import java.security.MessageDigest

/** Updates only Unity WellBeing's private display cache, never Android usage records. */
internal object WellBeingSummary {
 fun send(context: Context, summary: JSONObject): JSONObject {
  require(summary.toString().toByteArray().size <= 1024) { "Screen time summary is too large" }
  val info = context.packageManager.getPackageInfo("org.unityconnect.health", PackageManager.GET_SIGNING_CERTIFICATES)
  val signatures = info.signingInfo?.apkContentsSigners.orEmpty()
  check(signatures.size == 1) { "Unexpected Unity WellBeing signer" }
  val actual = MessageDigest.getInstance("SHA-256").digest(signatures.single().toByteArray()).joinToString("") { "%02x".format(it) }
  check(actual == "1aebf4a1c2dd1d84961f788a0b5a66eaee8f05eee4229104418febf0b67071b3") { "Unity WellBeing signing certificate is not trusted" }
  val result = context.contentResolver.call(Uri.parse("content://org.unityconnect.health.screen_time"),
   "summary", summary.toString(), null) ?: error("Update Unity WellBeing to receive combined screen time")
  check(result.getBoolean("stored") && result.getString("day") == summary.getString("day")) {
   "Combined screen time could not be saved in Unity WellBeing"
  }
  return JSONObject().put("stored", true).put("day", result.getString("day"))
 }
}
