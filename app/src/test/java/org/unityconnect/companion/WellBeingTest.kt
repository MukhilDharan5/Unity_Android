package org.unityconnect.companion

import android.app.usage.UsageEvents.Event.*
import org.junit.Assert.*
import org.junit.Test

class WellBeingTest {
 private fun event(at: Long, type: Int, app: String = "app", activity: String = "Main") = UsagePoint(at, type, app, activity)
 @Test fun switchesAndScreenOffCloseForegroundIntervals() {
  val result = UsageTimeline.intervals(listOf(event(10, ACTIVITY_RESUMED, "one"), event(20, ACTIVITY_RESUMED, "two"),
   event(30, ACTIVITY_PAUSED, "one"), event(40, SCREEN_NON_INTERACTIVE), event(50, SCREEN_INTERACTIVE)), 0, 60)
  assertEquals(listOf(UsageInterval("one", 10, 20), UsageInterval("two", 20, 40)), result)
 }
 @Test fun midnightWarmupAndActiveTailAreClipped() {
  assertEquals(listOf(UsageInterval("app", 20, 40)), UsageTimeline.intervals(listOf(event(10, ACTIVITY_RESUMED)), 20, 40))
 }
 @Test fun keyguardAndShutdownDoNotFillGaps() {
  val points = listOf(event(10, ACTIVITY_RESUMED), event(20, KEYGUARD_SHOWN), event(30, ACTIVITY_RESUMED),
   event(40, KEYGUARD_HIDDEN), event(50, ACTIVITY_RESUMED), event(60, DEVICE_SHUTDOWN))
  assertEquals(listOf(UsageInterval("app", 10, 20), UsageInterval("app", 50, 60)), UsageTimeline.intervals(points, 0, 100))
 }
 @Test fun oldActivityPauseDoesNotCloseNewActivityInSameApp() {
  val points = listOf(event(10, ACTIVITY_RESUMED), event(20, ACTIVITY_RESUMED, activity="Other"), event(30, ACTIVITY_PAUSED))
  assertEquals(listOf(UsageInterval("app", 10, 20), UsageInterval("app", 20, 40)), UsageTimeline.intervals(points, 0, 40))
 }
 @Test fun emptyHistoryAndSystemUiNeverBecomeAppTime() {
  assertTrue(UsageTimeline.intervals(emptyList(), 0, 100).isEmpty())
  assertTrue(UsageTimeline.intervals(listOf(event(10, ACTIVITY_RESUMED, "com.android.systemui")), 0, 100).isEmpty())
 }
}
