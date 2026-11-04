package org.unityconnect.companion

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/** Process-local state invalidation. No exported receiver or private payload. */
internal object CompanionEvents {
 private val observers = CopyOnWriteArraySet<() -> Unit>()
 private val main = Handler(Looper.getMainLooper())
 private val scheduled = AtomicBoolean(false)
 private val update=Runnable { scheduled.set(false); observers.forEach { it() } }
 fun observe(observer: () -> Unit) { if (observers.isEmpty()) scheduled.set(false); observers.add(observer) }
 fun remove(observer: () -> Unit) {
  observers.remove(observer)
  if (observers.isEmpty()) { main.removeCallbacks(update); scheduled.set(false) }
 }
 fun changed() {
  if (observers.isNotEmpty() && scheduled.compareAndSet(false, true)) main.post(update)
 }
}
