package org.unityconnect.companion

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SectionNavigationTest {
 private fun layout(activity: MainActivity) {
  val root = activity.findViewById<View>(R.id.unity_root)
  val metrics = activity.resources.displayMetrics
  val width = (393 * metrics.density).toInt()
  val height = (852 * metrics.density).toInt()
  root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
  root.layout(0, 0, width, height)
  shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
 }

 @Test fun commonGroupsOpenDirectlyFromTheFirstPage() {
  RuntimeEnvironment.setQualifiers("w393dp-h852dp-notnight-xhdpi")
  val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
  try {
   val activity = controller.get()
   val home = activity.findViewById<View>(R.id.page_sections)
   val groups = listOf(R.id.nav_devices to R.id.page_devices, R.id.nav_media to R.id.page_media,
    R.id.nav_screens to R.id.page_screens, R.id.nav_remote to R.id.page_remote,
    R.id.nav_notifications to R.id.page_notifications, R.id.nav_settings to R.id.page_settings,
    R.id.nav_sharing to R.id.page_sharing, R.id.nav_features to R.id.page_features, R.id.nav_overview to R.id.page_overview)
   for ((navigation, page) in groups) {
    assertNotNull(home.findViewById<View>(navigation))
    activity.findViewById<View>(navigation).performClick(); layout(activity)
    assertEquals(View.VISIBLE, activity.findViewById<View>(page).visibility)
    activity.onBackPressed(); layout(activity)
    assertEquals(View.VISIBLE, home.visibility)
   }
   assertNotNull(activity.findViewById<View>(R.id.page_media).findViewById<View>(R.id.feature_audio))
   assertNotNull(activity.findViewById<View>(R.id.page_screens).findViewById<View>(R.id.feature_screen))
   assertNotNull(activity.findViewById<View>(R.id.page_remote).findViewById<View>(R.id.remote_access_status))
  } finally { controller.pause().stop().destroy() }
 }
 @Test fun sectionListOpensPagesAndBackKeepsEditedSettings() {
  RuntimeEnvironment.setQualifiers("w393dp-h852dp-notnight-xhdpi")
  val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
  try {
   val activity = controller.get()
   layout(activity)
   val home = activity.findViewById<View>(R.id.page_sections)
   assertEquals(View.VISIBLE, home.visibility)
   activity.findViewById<View>(R.id.nav_settings).performClick()
   layout(activity)
   activity.findViewById<EditText>(R.id.computer_host).setText("192.168.1.50")
   activity.onBackPressed()
   layout(activity)
   assertEquals(View.VISIBLE, home.visibility)
   assertEquals(View.GONE, activity.findViewById<View>(R.id.page_settings).visibility)
   activity.findViewById<View>(R.id.nav_settings).performClick()
   layout(activity)
   assertEquals("192.168.1.50", activity.findViewById<EditText>(R.id.computer_host).text.toString())
  } finally { controller.pause().stop().destroy() }
 }

 @Test fun backDragTracksFingerAndCanCancelOrCommit() {
  RuntimeEnvironment.setQualifiers("w393dp-h852dp-notnight-xhdpi")
  val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
  try {
   val activity = controller.get()
   layout(activity)
   val home = activity.findViewById<View>(R.id.page_sections)
   val host = home.parent as SectionNavigator
   activity.findViewById<View>(R.id.nav_features).performClick()
   layout(activity)
   val page = activity.findViewById<View>(R.id.page_features)
   val start = SystemClock.uptimeMillis()
   fun event(action: Int, x: Float, time: Long) = MotionEvent.obtain(start, start + time, action, x, 100f, 0)
   event(MotionEvent.ACTION_DOWN, 2f, 0).also { host.onInterceptTouchEvent(it); it.recycle() }
   event(MotionEvent.ACTION_MOVE, 102f, 100).also { assertTrue(host.onInterceptTouchEvent(it)); host.onTouchEvent(it); it.recycle() }
   assertEquals(100f, page.translationX, 1f)
   assertEquals(View.VISIBLE, home.visibility)
   event(MotionEvent.ACTION_CANCEL, 102f, 200).also { host.onTouchEvent(it); it.recycle() }
   layout(activity)
   assertEquals(0f, page.translationX, 0f)
   assertEquals(View.GONE, home.visibility)
   event(MotionEvent.ACTION_DOWN, 2f, 400).also { host.onInterceptTouchEvent(it); it.recycle() }
   val distance = host.width * .6f
   event(MotionEvent.ACTION_MOVE, distance, 500).also { host.onInterceptTouchEvent(it); host.onTouchEvent(it); it.recycle() }
   event(MotionEvent.ACTION_UP, distance, 700).also { host.onTouchEvent(it); it.recycle() }
   layout(activity)
   assertEquals(View.VISIBLE, home.visibility)
   assertEquals(View.GONE, page.visibility)
  } finally { controller.pause().stop().destroy() }
 }
}
