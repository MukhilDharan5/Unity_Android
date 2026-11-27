package org.unityconnect.companion

import android.content.Context
import android.media.AudioManager
import android.media.MediaRoute2Info
import android.media.MediaRouter2
import android.media.RouteDiscoveryPreference
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.Executor

/** Package contexts in shell processes have no Application object. MediaRouter2
 * retains applicationContext, so keep this correctly attributed context alive. */
internal fun systemApplicationContext(base: Context): Context = object : android.content.ContextWrapper(base) {
 override fun getApplicationContext(): Context = this
}

@android.annotation.TargetApi(31)
internal fun systemMediaChoices(discovered: List<MediaRoute2Info>, selected: List<MediaRoute2Info>): List<MediaRoute2Info> =
 (selected+discovered).filter { it.isSystemRoute }.distinctBy { it.id }.take(64)

internal interface MediaOutputAccess {
 fun snapshot(): JSONObject
 fun select(id: String): JSONObject
}

/** Fixed media-routing API, executed by the already-authorized Shizuku shell service. */
@android.annotation.TargetApi(31)
@android.annotation.SuppressLint("MissingPermission") // Shell user service holds media routing permissions, verified below.
internal class SystemMediaOutput(context: Context) : MediaOutputAccess {
 private val shell = systemApplicationContext(context.createPackageContext("com.android.shell", 0))
 private val audio = shell.getSystemService(AudioManager::class.java)
 init {
  check(android.os.Process.myUid() in listOf(0,2000)) { "Media routing requires the Shizuku shell service" }
  check(shell.checkSelfPermission(android.Manifest.permission.MEDIA_CONTENT_CONTROL)==android.content.pm.PackageManager.PERMISSION_GRANTED ||
   android.os.Build.VERSION.SDK_INT>=35 && shell.checkSelfPermission(android.Manifest.permission.MEDIA_ROUTING_CONTROL)==android.content.pm.PackageManager.PERMISSION_GRANTED) { "Android did not grant shell media routing control" }
 }
 private val executor = Executor { command -> android.os.Handler(android.os.Looper.getMainLooper()).post(command) }
 private val callback = object : MediaRouter2.RouteCallback() {}
 private val router: MediaRouter2 by lazy {
  check(Build.VERSION.SDK_INT >= 31) { "Phone media output selection requires Android 12 or newer" }
  val value = if (Build.VERSION.SDK_INT >= 35) MediaRouter2.getInstance(shell,"android",executor,Runnable {})
   else MediaRouter2::class.java.getMethod("getInstance",Context::class.java,String::class.java).invoke(null,shell,"android") as MediaRouter2
  value.registerRouteCallback(executor,callback,RouteDiscoveryPreference.Builder(emptyList(),false).build())
  value
 }
 private fun key(route: MediaRoute2Info) = MessageDigest.getInstance("SHA-256").digest(route.id.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
 private fun routes(): List<MediaRoute2Info> {
  // Proxy getRoutes() is filtered by the target package's discovery preferences.
  // The android package can have no preferences, hiding connected BT outputs.
  // This system API is intentionally used only inside the authorized shell service.
  val discovered = MediaRouter2::class.java.getMethod("getAllRoutes").invoke(router) as List<*>
  return systemMediaChoices(discovered.filterIsInstance<MediaRoute2Info>(),router.systemController.selectedRoutes)
 }
 override fun snapshot(): JSONObject {
  val selected = router.systemController.selectedRoutes
  val choices = routes()
  return JSONObject().put("available",audio.mode==AudioManager.MODE_NORMAL).put("supported",true)
   .put("in_call",audio.mode!=AudioManager.MODE_NORMAL).put("selected",selected.firstOrNull()?.let(::key) ?: "")
   .put("routes",JSONArray(choices.map { route -> JSONObject().put("id",key(route)).put("name",route.name.toString().take(256)).put("type",if(Build.VERSION.SDK_INT>=34) route.type else 0).put("selected",selected.any { it.id==route.id }) }))
   .put("error",if(audio.mode==AudioManager.MODE_NORMAL) "" else "End the call before changing phone media output")
 }
 override fun select(id: String): JSONObject {
  require(Protocol.validId(id)) { "Invalid media output identity" }
  check(audio.mode==AudioManager.MODE_NORMAL) { "Call audio is managed in Unity Phone; end the call to change media output" }
  val route = routes().singleOrNull { key(it)==id } ?: error("This phone media output is no longer available")
  if (router.systemController.selectedRoutes.any { it.id==route.id }) return snapshot()
  // One explicit transfer. Reading state and recovery never reapply a route.
  router.transferTo(route)
  repeat(30) {
   if (router.systemController.selectedRoutes.any { it.id==route.id }) return snapshot()
   if(audio.mode!=AudioManager.MODE_NORMAL) error("A call started; media output selection was cancelled")
   Thread.sleep(100)
  }
  error("Android did not switch media output. Check the device connection and try again")
 }
}

internal class ShizukuMediaOutput(private val service: CompanionService) : MediaOutputAccess {
 override fun snapshot(): JSONObject {
  check(service.features.privileged.available()) { "Start Shizuku and allow Unity to choose phone media outputs" }
  return JSONObject(service.features.privileged.access().mediaOutputs())
 }
 override fun select(id: String): JSONObject {
  require(Protocol.validId(id)); check(service.features.privileged.available()) { "Allow Unity in Shizuku" }
  return JSONObject(service.features.privileged.access().selectMediaOutput(id))
 }
}
