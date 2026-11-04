package org.unityconnect.phone.ipc

import android.content.*
import android.content.pm.PackageManager
import android.os.*
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** Explicit, mutually authenticated local Binder client. request() must run off the UI thread. */
class UnityPhoneClient(private val context: Context, private val serverCertificate: String,
    private val connected: ()->Unit, private val disconnected: ()->Unit, private val event: (JSONObject)->Unit) : AutoCloseable {
    companion object {
        const val PACKAGE="org.unityconnect.phone"
        const val SERVICE="org.unityconnect.phone.integration.PhoneIpcService"
        const val PERMISSION="org.unityconnect.phone.permission.CONTROL_PHONE"
    }
    private val main=Handler(Looper.getMainLooper())
    @Volatile private var api: IUnityPhone?=null
    @Volatile private var closed=false
    @Volatile private var listening=false
    private var bound=false
    private val requestLock=Any()
    val isConnected get()=api!=null
    private val listener=object : IPhoneEvents.Stub() {
        override fun onEvent(eventJson: String) { if(!closed && eventJson.length<=65536) runCatching {
            val value=JSONObject(eventJson); if(value.optString("event")=="INTEGRATION_DISABLED") listening=false; event(value)
        } }
    }
    private fun verifyServer() {
        val info=context.packageManager.getPackageInfo(PACKAGE,PackageManager.GET_SIGNING_CERTIFICATES)
        val signatures=info.signingInfo?.apkContentsSigners.orEmpty()
        check(signatures.size==1) { "Unexpected Unity Phone signing configuration" }
        val actual=MessageDigest.getInstance("SHA-256").digest(signatures[0].toByteArray()).joinToString("") { "%02x".format(it) }
        check(actual.equals(serverCertificate,true)) { "Unity Phone signing certificate is not trusted" }
    }
    private val connection=object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            runCatching { verifyServer(); api=IUnityPhone.Stub.asInterface(binder); listening=false; connected() }.onFailure { api=null; disconnectBinding(); disconnected() }
        }
        override fun onServiceDisconnected(name: ComponentName) { api=null; listening=false; disconnected() }
        override fun onBindingDied(name: ComponentName) { api=null; listening=false; disconnectBinding(); disconnected(); main.postDelayed({ if(!closed) connect() },1000) }
        override fun onNullBinding(name: ComponentName) { api=null; disconnectBinding(); disconnected() }
    }
    fun connect() { main.post {
        if(closed || bound) return@post
        try { verifyServer(); bound=context.bindService(Intent().setComponent(ComponentName(PACKAGE,SERVICE)),connection,Context.BIND_AUTO_CREATE) }
        catch(e: Exception) { bound=false; disconnected() }
    } }
    fun request(method: String, args: JSONObject=JSONObject()): Any? = synchronized(requestLock) {
        check(Looper.myLooper()!=Looper.getMainLooper()) { "Do not block the UI thread with Binder IPC" }
        check(!closed) { "Unity Phone client is closed" }
        val remote=api ?: error("Unity Phone is disconnected")
        if(!listening) { remote.registerListener(listener); listening=true }
        val id=UUID.randomUUID().toString()
        val raw=JSONObject().put("version",1).put("id",id).put("method",method).put("args",args).toString()
        val response=JSONObject(remote.request(raw))
        check(response.getInt("version")==1) { "Unsupported Unity Phone protocol" }
        check(response.getString("id")==id) { "Mismatched Unity Phone response" }
        if(!response.getBoolean("ok")) error(response.getJSONObject("error").optString("message","Unity Phone request failed"))
        response.opt("result").takeUnless { it==JSONObject.NULL }
    }
    private fun disconnectBinding() { if(bound) runCatching { context.unbindService(connection) }; bound=false }
    @Synchronized override fun close() {
        if(closed) return
        closed=true
        val remote=api; api=null
        main.post { disconnectBinding() }
        // Unregister even when this process stays alive. Binder death alone is insufficient.
        // Serialize with an in-flight request, without waiting on the caller/UI thread.
        Thread({ synchronized(requestLock) {
            if(listening && remote!=null) runCatching { remote.unregisterListener(listener) }
            listening=false
        } },"UnityPhone-unregister").start()
    }
}
