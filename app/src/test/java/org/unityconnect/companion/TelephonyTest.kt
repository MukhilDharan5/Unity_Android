package org.unityconnect.companion

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.telecom.Call
import android.telecom.TelecomManager
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TelephonyTest {
 @Test fun onlySafeSmsRecipientsAreAccepted() {
  assertEquals("+15551234567", smsAddress("+1 (555) 123-4567"))
  for (number in listOf("+", "++12", "12+3", "*123#", "tel:123", "１２３", "")) assertThrows(IllegalArgumentException::class.java) { smsAddress(number) }
 }
 @Test fun multipartReportsHandleDuplicatesOutOfOrderDeliveryAndFailures() {
  val report = SmsProgress(2)
  assertEquals("submitted_to_modem", report.update(0,false,true,null))
  assertEquals("submitted_to_modem", report.update(0,false,true,null))
  assertEquals("sent", report.update(1,false,true,null))
  assertEquals("sent", report.update(0,true,true,32))
  assertEquals("sent", report.update(0,true,true,0))
  assertEquals("delivered", report.update(1,true,true,0))
  assertEquals("delivered", report.update(0,false,true,null))
  assertEquals("delivery_failed", SmsProgress(1).update(0,true,true,64))
  assertEquals("failed", SmsProgress(1).update(0,false,false,null))
  assertThrows(IllegalArgumentException::class.java) { report.update(2,false,true,null) }
 }
}
