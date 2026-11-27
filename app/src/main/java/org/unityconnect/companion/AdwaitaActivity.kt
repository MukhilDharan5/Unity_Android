package org.unityconnect.companion

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/** Shared appearance, header, content clamp and safe areas for companion-owned screens. */
abstract class AdwaitaActivity : Activity() {
 override fun onWindowFocusChanged(hasFocus: Boolean) {
  super.onWindowFocusChanged(hasFocus)
  if (hasFocus) CompanionService.instance?.features?.clipboard?.publish()
 }
 override fun attachBaseContext(base: Context) {
  val config = Configuration(base.resources.configuration)
  when (base.getSharedPreferences("settings", MODE_PRIVATE).getString("appearance", "system")) {
   "light" -> config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_NO
   "dark" -> config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
  }
  super.attachBaseContext(base.createConfigurationContext(config))
 }
 protected fun contentPage(title: String): LinearLayout {
  val ui = AdwaitaUi(this)
  val root = ui.column().apply { setBackgroundColor(ui.window) }
  val header = LinearLayout(this).apply {
   gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(ui.window)
   setPadding(ui.dp(12), ui.dp(8), ui.dp(16), ui.dp(8))
  }
  header.addView(ui.iconButton(R.drawable.ic_back, "Back") { finish() }.apply {
   background = ui.ripple(android.graphics.Color.TRANSPARENT)
   imageTintList = android.content.res.ColorStateList.valueOf(ui.accentText)
  }, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
  header.addView(ui.label(title, 17f, true).apply { gravity = Gravity.CENTER; isAccessibilityHeading = true }, LinearLayout.LayoutParams(0, -2, 1f))
  header.addView(View(this), LinearLayout.LayoutParams(ui.dp(48), 1))
  root.addView(header)
  val page = ClampedColumn(this).apply { setPadding(ui.dp(16), ui.dp(20), ui.dp(16), ui.dp(8)) }
  val clamp = FrameLayout(this).apply { addView(page, FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)) }
  root.addView(ScrollView(this).apply { isFillViewport = true; addView(clamp) }, LinearLayout.LayoutParams(-1, 0, 1f))
  setContentView(root); applyInsets(root)
  return page
 }
 @Suppress("DEPRECATION")
 protected fun applyInsets(root: View) {
  val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
  if (Build.VERSION.SDK_INT >= 30) {
   window.setDecorFitsSystemWindows(false)
   val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
   window.insetsController?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
  } else {
   val bars = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
   window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or bars
  }
  root.setOnApplyWindowInsetsListener { view, insets ->
   if (Build.VERSION.SDK_INT >= 30) {
    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
    val ime = insets.getInsets(WindowInsets.Type.ime())
    view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
   } else view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
   insets
  }
  root.requestApplyInsets()
 }
}
