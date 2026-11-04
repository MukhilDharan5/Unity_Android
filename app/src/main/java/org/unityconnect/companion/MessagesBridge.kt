package org.unityconnect.companion

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import org.unityconnect.messages.ipc.UnityMessagesClient
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Transport adapter only: SMS permission, providers, SIMs and modem operations belong to Messages. */
class SmsFeature(service: CompanionService) : Module(service,"sms") {
    companion object { private const val CERTIFICATE="f53f3eb0f8e9f8c671a252211d3f8b2bc94c2467439a18c636162f89d66ae1d3" }
    private val main=Handler(Looper.getMainLooper())
    private val lifecycle=Any()
    private val worker=ThreadPoolExecutor(1,1,0L,TimeUnit.SECONDS,ArrayBlockingQueue(64))
    private val dirty=AtomicBoolean()
    private val revision=java.util.concurrent.atomic.AtomicLong()
    @Volatile private var generation=0L
    @Volatile private var client: UnityMessagesClient?=null
    @Volatile private var state=JSONObject()
    @Volatile private var problem="Enable companion access in Unity Messages and reconnect Unity"
    private var sequence=0L
    private var epoch=""
    override fun capability() = when {
        !enabled() -> status()
        Build.VERSION.SDK_INT<31 -> cap(id,"unsupported","Unity Messages requires Android 12 or newer")
        runCatching { service.packageManager.getPackageInfo(UnityMessagesClient.PACKAGE,0) }.isFailure -> cap(id,"user_action_required","Install Unity Messages and choose it as the default SMS app")
        !state.optBoolean("available") || !state.optBoolean("companionEnabled") -> cap(id,"user_action_required",problem)
        else -> status()
    }
    fun watch() { main.post {
        if(!enabled() || !service.connection.ready || Build.VERSION.SDK_INT<31) { stop(); return@post }
        if(client==null) {
            val token=synchronized(lifecycle) { ++generation }
            val peer=UnityMessagesClient(service,CERTIFICATE,
                connected={ enqueue(token) { refresh(token) } },
                disconnected={ enqueue(token) { unavailable(token,"Unity Messages disconnected") } },
                event={ value -> enqueue(token) {
                    if(value.optString("event")=="INTEGRATION_DISABLED") unavailable(token,"Companion access was disabled in Unity Messages")
                    else {
                        val next=value.optLong("sequence"); val nextEpoch=value.optString("epoch")
                        val gap=nextEpoch!=epoch || next!=sequence+1; sequence=next; epoch=nextEpoch
                        refresh(token,value,gap)
                    }
                } })
            val accepted=synchronized(lifecycle) { if(token==generation && client==null) { client=peer; true } else false }
            if(accepted) peer.connect() else peer.close()
        } else enqueue(generation) { refresh(generation) }
    } }
    private fun enqueue(token: Long, work: ()->Unit) {
        if(worker.isShutdown || token!=generation) return
        try { worker.execute {
            if(token==generation) {
                runCatching(work).onFailure { unavailable(token,it.message?:"Unity Messages is unavailable") }
                if(dirty.getAndSet(false) && token==generation) runCatching { refresh(token,null,true) }
            }
        } } catch(_: java.util.concurrent.RejectedExecutionException) { dirty.set(true) }
    }
    private fun refresh(token: Long, event: JSONObject?=null, resync: Boolean=false) {
        val result=client?.request("getState") as? JSONObject ?: error("Unity Messages is disconnected")
        synchronized(lifecycle) {
            if(token!=generation) return
            state=result; problem=if(result.optBoolean("available")) "Enable companion access in Unity Messages" else "Choose Unity Messages as the default SMS app and grant SMS permissions"
        }
        publish(token,event,resync)
    }
    private fun publish(token: Long, event: JSONObject?=null, resync: Boolean=false) {
        val snapshot=synchronized(lifecycle) { if(token!=generation) return; JSONObject(state.toString()) }
        val available=snapshot.optBoolean("available") && snapshot.optBoolean("companionEnabled")
        val value=JSONObject().put("revision",revision.incrementAndGet()).put("source","unity_messages").put("integration_state",if(available) "connected" else "unavailable")
            .put("messages_state",snapshot).put("error",if(available) "" else problem).put("resync",resync)
        if(available && event!=null) {
            value.put("messages_event",event)
            if(event.optString("event")=="MESSAGE_RECEIVED") {
                val incoming=event.getJSONObject("data")
                value.put("incoming",JSONObject().put("id",incoming.getString("id")).put("address",Protocol.text(incoming.getString("address"),256)).put("body",Protocol.text(incoming.getString("body"),4096)).put("timestamp",incoming.getLong("timestamp")))
            }
        }
        main.post { if(token==generation && enabled() && service.connection.ready) {
            runCatching { service.connection.send(JSONObject().put("type","capabilities").put("capabilities",service.features.capabilities())) }
            runCatching { service.event(id,value,event?.optString("event")=="MESSAGE_RECEIVED") }
            service.uiChanged()
        } }
    }
    private fun unavailable(token: Long, message: String) {
        synchronized(lifecycle) { if(token!=generation) return; state=JSONObject(); problem=message.take(250) }
        publish(token)
    }
    fun stop() {
        val old=synchronized(lifecycle) { generation++; val previous=client; client=null; state=JSONObject(); sequence=0; epoch=""; previous }
        old?.close(); worker.queue.clear()
    }
    fun close() { stop(); worker.shutdownNow() }
    fun notificationMessageId(app: String, timestamp: Long, body: String): String? = null
    override fun command(action: String, data: JSONObject): JSONObject {
        check(enabled() && state.optBoolean("available") && state.optBoolean("companionEnabled")) { problem }
        val method: String
        val args: JSONObject
        when(action) {
            "messages" -> { method=data.getString("method"); args=data.optJSONObject("args")?:JSONObject() }
            "send" -> { method="sendSms"; args=JSONObject(data.toString()).put("nonce",data.optString("nonce").ifBlank { UUID.randomUUID().toString().replace("-","") }) }
            "list" -> { method="listConversations"; args=JSONObject().put("limit",data.optInt("limit",40)) }
            else -> error("Unsupported Messages command")
        }
        val token=generation
        val result=worker.submit<Any?> { check(token==generation); client?.request(method,args) ?: error("Unity Messages disconnected") }.get(8,TimeUnit.SECONDS)
        check(token==generation) { "Messages session changed" }
        return JSONObject().put("method",method).put("result",result?:JSONObject.NULL)
    }
}
