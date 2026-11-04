package org.unityconnect.messages.ipc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** Local Binder only. Unity owns all network transport and paired-computer authorization. */
class UnityMessagesClient(private val context: Context, private val serverCertificate: String,
    private val connected: ()->Unit, private val disconnected: ()->Unit, private val event: (JSONObject)->Unit) : AutoCloseable {
    companion object { const val PACKAGE="org.unityconnect.messages"; const val SERVICE="org.unityconnect.messages.MessagesIpcService"; const val PERMISSION="org.unityconnect.messages.permission.CONTROL_MESSAGES" }
    private val main=Handler(Looper.getMainLooper())
    @Volatile private var remote: IUnityMessages?=null
    @Volatile private var closed=false
    private var bound=false
    private var listening=false
    private val lock=Any()
    val isConnected get()=remote!=null
    private fun verify() {
        val signatures=context.packageManager.getPackageInfo(PACKAGE,PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners.orEmpty()
        check(signatures.size==1 && MessageDigest.getInstance("SHA-256").digest(signatures.single().toByteArray()).joinToString("") { "%02x".format(it) }.equals(serverCertificate,true)) { "Unity Messages certificate is not trusted" }
    }
    private val callback=object : IMessageEvents.Stub() {
        override fun onEvent(raw: String) { if(!closed && raw.toByteArray().size<=60000) runCatching { val value=JSONObject(raw); if(value.optString("event")=="INTEGRATION_DISABLED") listening=false; event(value) } }
    }
    private fun unbind() { if(bound) runCatching { context.unbindService(connection) }; bound=false }
    private val connection=object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) { runCatching { verify(); remote=IUnityMessages.Stub.asInterface(binder); listening=false; connected() }.onFailure { remote=null; unbind(); disconnected() } }
        override fun onServiceDisconnected(name: ComponentName) { remote=null; listening=false; disconnected() }
        override fun onBindingDied(name: ComponentName) { remote=null; listening=false; unbind(); disconnected(); main.postDelayed({ if(!closed) connect() },750) }
        override fun onNullBinding(name: ComponentName) { remote=null; unbind(); disconnected() }
    }
    fun connect() { main.post { if(!closed && !bound) runCatching { verify(); bound=context.bindService(Intent().setComponent(ComponentName(PACKAGE,SERVICE)),connection,Context.BIND_AUTO_CREATE) }.onFailure { disconnected() } } }
    fun request(method: String, args: JSONObject=JSONObject()): Any? = synchronized(lock) {
        check(Looper.myLooper()!=Looper.getMainLooper()) { "Binder requests must run off the main thread" }
        check(!closed); val api=remote ?: error("Unity Messages is disconnected")
        if(!listening) { api.registerListener(callback); listening=true }
        val id=UUID.randomUUID().toString()
        val response=JSONObject(api.request(JSONObject().put("version",1).put("id",id).put("method",method).put("args",args).toString()))
        check(response.getInt("version")==1 && response.getString("id")==id) { "Mismatched Messages response" }
        check(response.getBoolean("ok")) { response.getJSONObject("error").getString("message") }
        response.opt("result").takeUnless { it==JSONObject.NULL }
    }
    override fun close() { if(closed) return; closed=true; val previous=remote; remote=null; main.post { unbind() }; Thread({ synchronized(lock) { if(listening) runCatching { previous?.unregisterListener(callback) }; listening=false } },"Messages-unregister").start() }
}
