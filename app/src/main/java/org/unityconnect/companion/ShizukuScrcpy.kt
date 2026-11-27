package org.unityconnect.companion

import android.content.*
import android.content.pm.PackageManager
import android.os.*
import rikka.shizuku.Shizuku
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Shared narrow Shizuku binding for scrcpy, keyguard dismissal and phone media outputs. */
internal class ShizukuScrcpy(
 context: Context, private val changed: () -> Unit, private val stopped: (String) -> Unit = {},
 process: String = "scrcpy"
) {
 constructor(service: CompanionService) : this(service, { service.features.publish() }, { service.features.scrcpy.stop(it) })
 private val main = Handler(Looper.getMainLooper())
 private val args = Shizuku.UserServiceArgs(ComponentName(context, ScrcpyUserService::class.java))
  .daemon(false).processNameSuffix(process).version(62).apply { if (process != "scrcpy") tag(process) }
 private var binding: ServiceConnection? = null
 private var pending: CompletableFuture<IScrcpyAccess>? = null
 @Volatile private var closed = false
 @Volatile private var remote: IScrcpyAccess? = null
 private val received = Shizuku.OnBinderReceivedListener { if (!closed) changed() }
 private val died = Shizuku.OnBinderDeadListener { disconnect(); stopped("Shizuku stopped"); if (!closed) changed() }
 private val permission = Shizuku.OnRequestPermissionResultListener { _, _ -> if (!closed) changed() }
 init {
  Shizuku.addBinderReceivedListener(received); Shizuku.addBinderDeadListener(died); Shizuku.addRequestPermissionResultListener(permission)
 }
 fun available() = !closed && runCatching { Shizuku.pingBinder() && Shizuku.getVersion() >= 13 && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
 fun request() {
  check(Shizuku.pingBinder()) { "Start Shizuku, then allow Unity under Authorized applications" }
  check(Shizuku.getVersion() >= 13) { "Update Shizuku to version 13 or newer" }
  if (!available()) Shizuku.requestPermission(7732) else changed()
 }
 fun access(): IScrcpyAccess {
  check(Looper.myLooper() != Looper.getMainLooper()) { "Shizuku connection must run off the UI thread" }
  check(available()) { "Start Shizuku and allow Unity" }
  remote?.takeIf { it.asBinder().pingBinder() }?.let { return it }
  val future = synchronized(this) {
   pending ?: CompletableFuture<IScrcpyAccess>().also { created ->
    pending = created
    main.post {
     if (closed || pending !== created) { created.completeExceptionally(IllegalStateException("Shizuku binding cancelled")); return@post }
     val connection = object : ServiceConnection {
      override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
       if (closed || pending !== created || binder == null) return
       val access = IScrcpyAccess.Stub.asInterface(binder); remote = access; created.complete(access)
      }
      override fun onServiceDisconnected(name: ComponentName?) { disconnect(); stopped("Shizuku service disconnected"); if (!closed) changed() }
     }
     binding = connection
     runCatching { Shizuku.bindUserService(args, connection) }.onFailure { created.completeExceptionally(it); disconnect() }
    }
   }
  }
  try { return future.get(10, TimeUnit.SECONDS) }
  catch (error: Exception) { main.post { disconnect() }; throw IllegalStateException("Could not start Unity’s Shizuku service", error) }
 }
 fun connected() = remote
 @Synchronized private fun disconnect() {
  remote = null; pending?.completeExceptionally(IllegalStateException("Shizuku disconnected")); pending = null
  val connection = binding; binding = null
  if (connection != null) runCatching { Shizuku.unbindUserService(args, connection, true) }
 }
 fun close() {
  closed = true; disconnect()
  Shizuku.removeBinderReceivedListener(received); Shizuku.removeBinderDeadListener(died); Shizuku.removeRequestPermissionResultListener(permission)
 }
}
