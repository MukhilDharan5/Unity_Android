package org.unityconnect.companion

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import org.json.JSONObject

/** Resolve installed Samsung launchers, including One UI's integrated secondary home. */
internal object SamsungDesktop {
 private val packages = setOf("com.sec.android.app.desktoplauncher", "com.sec.android.app.launcher")
 fun component(manager: PackageManager): ComponentName? {
  val classic = manager.getLaunchIntentForPackage("com.sec.android.app.desktoplauncher")?.component
  if (classic != null) return classic
  return manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_SECONDARY_HOME), 0)
   .firstOrNull { it.activityInfo.packageName in packages && it.activityInfo.enabled && it.activityInfo.applicationInfo.enabled }
   ?.activityInfo?.let { ComponentName(it.packageName, it.name) }
 }
 fun modes(manager: PackageManager): JSONObject {
  val samsung = component(manager)
  return JSONObject().put("android", JSONObject().put("available", true).put("reason", "Unity launcher and Android floating windows"))
   .put("samsung_dex", JSONObject().put("available", samsung != null).put("experimental", true)
    .put("reason", if (samsung != null) "Samsung secondary-display launcher detected. Partial DeX support is experimental."
     else "No enabled Samsung DeX or One UI secondary-display launcher was found on this phone."))
 }
}
