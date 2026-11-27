package org.unityconnect.companion

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.os.Build
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import kotlin.math.abs
import kotlin.math.roundToInt

/** Native views remain at their original scale while pages track the back gesture. */
internal class SectionNavigator(private val activity: Activity) : FrameLayout(activity) {
 private val history = mutableListOf<View>()
 val screens: List<View> get() = history.toList()
 var onScreenChanged: ((View) -> Unit)? = null
 private var transition: ValueAnimator? = null
 private var leaving: View? = null
 private var revealed: View? = null
 private var direction = 1f
 private var progress = 0f
 private var unregisterBack: (() -> Unit)? = null
 private val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop
 private var startX = 0f
 private var startY = 0f
 private var edge = false
 private var dragging = false
 private var velocity: VelocityTracker? = null

 fun restore(screens: List<View>) {
  finishAnimation()
  history.clear()
  history.addAll(screens.distinct())
  showCurrent()
  changed()
 }

 fun push(screen: View) {
  if (history.lastOrNull() === screen) return
  finishAnimation()
  val previous = history.lastOrNull()
  val existing = history.indexOf(screen)
  if (existing >= 0) {
   while (history.lastIndex > existing) history.removeAt(history.lastIndex)
  } else history.add(screen)
  changed()
  if (previous == null || width == 0 || !isAttachedToWindow) { showCurrent(); return }
  previous.visibility = VISIBLE
  screen.visibility = VISIBLE
  screen.bringToFront()
  if (existing >= 0) {
   leaving = previous
   revealed = screen
   previous.bringToFront()
   direction = 1f
   animateBack(0f, 1f)
  } else {
   animate(0f, 1f) { fraction ->
    screen.translationX = (width * (1f - fraction)).roundToInt().toFloat()
    previous.translationX = (-width * .2f * fraction).roundToInt().toFloat()
   }
  }
 }

 fun goBack(): Boolean {
  finishAnimation()
  if (!beginBack()) return false
  settleBack(true)
  return true
 }

 private fun changed() {
  history.lastOrNull()?.let { onScreenChanged?.invoke(it) }
  updateBackRegistration()
 }

 private fun showCurrent() {
  for (index in 0 until childCount) getChildAt(index).apply {
   visibility = if (this === history.lastOrNull()) VISIBLE else GONE
   translationX = 0f
  }
  history.lastOrNull()?.bringToFront()
  leaving = null
  revealed = null
  progress = 0f
 }

 private fun finishAnimation() {
  transition?.removeAllListeners()
  transition?.cancel()
  transition = null
  showCurrent()
 }

 private fun animate(from: Float, to: Float, render: (Float) -> Unit) {
  transition = ValueAnimator.ofFloat(from, to).apply {
   duration = (220 * abs(to - from)).toLong().coerceAtLeast(90)
   interpolator = DecelerateInterpolator(1.5f)
   addUpdateListener { render(it.animatedValue as Float) }
   addListener(object : AnimatorListenerAdapter() {
    override fun onAnimationEnd(animator: Animator) {
     transition = null
     showCurrent()
    }
   })
   render(from)
   start()
  }
 }

 private fun beginBack(swipeDirection: Float = 1f): Boolean {
  finishAnimation()
  if (history.size < 2) return false
  leaving = history.last()
  revealed = history[history.lastIndex - 1]
  direction = swipeDirection
  revealed!!.visibility = VISIBLE
  leaving!!.bringToFront()
  renderBack(0f)
  return true
 }

 private fun renderBack(fraction: Float) {
  progress = fraction.coerceIn(0f, 1f)
  leaving?.translationX = (direction * width * progress).roundToInt().toFloat()
  revealed?.translationX = (-direction * width * .2f * (1f - progress)).roundToInt().toFloat()
 }

 private fun animateBack(from: Float, to: Float) = animate(from, to, ::renderBack)

 private fun settleBack(commit: Boolean) {
  if (leaving == null) return
  if (commit) {
   history.removeAt(history.lastIndex)
   changed()
  }
  animateBack(progress, if (commit) 1f else 0f)
 }

 private fun updateBackRegistration() {
  if (Build.VERSION.SDK_INT < 33) return
  if (!isAttachedToWindow || history.size < 2) {
   unregisterBack?.invoke()
   unregisterBack = null
   return
  }
  if (unregisterBack != null) return
  val callback = if (Build.VERSION.SDK_INT >= 34) predictiveBack() else OnBackInvokedCallback { goBack() }
  activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
  unregisterBack = { activity.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
 }

 @android.annotation.TargetApi(34)
 private fun predictiveBack(): OnBackAnimationCallback = object : OnBackAnimationCallback {
  private var origin = 0f
  override fun onBackStarted(event: BackEvent) {
   origin = event.touchX
   beginBack(if (event.swipeEdge == BackEvent.EDGE_RIGHT) -1f else 1f)
  }
  override fun onBackProgressed(event: BackEvent) {
   if (leaving != null && width > 0) {
    val distance = abs(event.touchX - origin)
    renderBack(if (distance.isFinite()) distance / width else event.progress)
   }
  }
  override fun onBackCancelled() { settleBack(false) }
  override fun onBackInvoked() {
   if (leaving == null) goBack() else settleBack(true)
  }
 }

 override fun onAttachedToWindow() {
  super.onAttachedToWindow()
  updateBackRegistration()
 }

 override fun onDetachedFromWindow() {
  unregisterBack?.invoke()
  unregisterBack = null
  velocity?.recycle()
  velocity = null
  finishAnimation()
  super.onDetachedFromWindow()
 }

 override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
  when (event.actionMasked) {
   MotionEvent.ACTION_DOWN -> {
    startX = event.x
    startY = event.y
    edge = history.size > 1 && startX <= 24 * resources.displayMetrics.density
    dragging = false
    velocity?.recycle()
    velocity = if (edge) VelocityTracker.obtain().also { it.addMovement(event) } else null
   }
   MotionEvent.ACTION_MOVE -> {
    val distance = event.x - startX
    if (edge && distance > touchSlop && distance > abs(event.y - startY) * 1.3f && beginBack()) {
     dragging = true
     parent?.requestDisallowInterceptTouchEvent(true)
     return true
    }
   }
   MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
    edge = false
    velocity?.recycle()
    velocity = null
   }
  }
  return false
 }

 override fun onTouchEvent(event: MotionEvent): Boolean {
  if (!dragging) return super.onTouchEvent(event)
  velocity?.addMovement(event)
  when (event.actionMasked) {
   MotionEvent.ACTION_MOVE -> if (width > 0) renderBack((event.x - startX) / width)
   MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
    velocity?.computeCurrentVelocity(1000)
    val fast = (velocity?.xVelocity ?: 0f) > 600 * resources.displayMetrics.density
    settleBack(event.actionMasked == MotionEvent.ACTION_UP && (progress > .33f || fast))
    dragging = false
    edge = false
    velocity?.recycle()
    velocity = null
    parent?.requestDisallowInterceptTouchEvent(false)
   }
  }
  return true
 }
}
