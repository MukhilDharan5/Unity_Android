package org.unityconnect.companion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Resume an existing requested connection after a data-preserving APK update. */
class CompanionUpdateReceiver : BroadcastReceiver() {
 override fun onReceive(context: Context, intent: Intent) {
  if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
  val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
  if (!prefs.getBoolean("connection_wanted", true) || Computers(context).all().isEmpty()) return
  context.startForegroundService(Intent(context, CompanionService::class.java).setAction("connect"))
 }
}
