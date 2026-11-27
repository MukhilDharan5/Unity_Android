package org.unityconnect.companion

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.content.pm.PackageManager
import android.net.TetheringManager
import android.os.Process
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/** Fixed Wi-Fi tethering actions in the owner-checked Shizuku service. */
@TargetApi(36)
@SuppressLint("MissingPermission")
internal class SystemHotspot(context: Context) {
    private val manager by lazy {
        val shell = systemApplicationContext(context.createPackageContext("com.android.shell", 0))
        if (Process.myUid() == 2000 && shell.checkSelfPermission("android.permission.TETHER_PRIVILEGED") ==
            PackageManager.PERMISSION_GRANTED) shell.getSystemService(TetheringManager::class.java) else null
    }
    private val request = TetheringManager.TetheringRequest.Builder(TetheringManager.TETHERING_WIFI).build()
    private val callbackExecutor = Executor { it.run() }

    /** False means it is safe to fall back to the Samsung routine. */
    @Synchronized fun setEnabled(enabled: Boolean): Boolean {
        val tethering = manager ?: return false
        val result = CompletableFuture<Int>()
        if (enabled) {
            tethering.startTethering(request, callbackExecutor, object : TetheringManager.StartTetheringCallback {
                override fun onTetheringStarted() { result.complete(TetheringManager.TETHER_ERROR_NO_ERROR) }
                override fun onTetheringFailed(error: Int) { result.complete(error) }
            })
        } else {
            tethering.stopTethering(request, callbackExecutor, object : TetheringManager.StopTetheringCallback {
                override fun onStopTetheringSucceeded() { result.complete(TetheringManager.TETHER_ERROR_NO_ERROR) }
                override fun onStopTetheringFailed(error: Int) { result.complete(error) }
            })
        }
        // A timed-out request may still run. Do not post a second action in that case.
        val status = try {
            result.get(5, TimeUnit.SECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            error("Android did not acknowledge the hotspot request yet")
        }
        return when (status) {
            TetheringManager.TETHER_ERROR_NO_ERROR, TetheringManager.TETHER_ERROR_DUPLICATE_REQUEST -> true
            TetheringManager.TETHER_ERROR_NO_CHANGE_TETHERING_PERMISSION,
            TetheringManager.TETHER_ERROR_SERVICE_UNAVAIL,
            TetheringManager.TETHER_ERROR_UNKNOWN_REQUEST -> false
            else -> error("Android rejected the hotspot request (code $status)")
        }
    }
}
