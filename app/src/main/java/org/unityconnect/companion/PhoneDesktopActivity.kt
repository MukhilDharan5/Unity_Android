package org.unityconnect.companion

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.*
import android.text.Editable
import android.text.TextWatcher
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.concurrent.Executors

/** A launcher confined to the current scrcpy virtual display. Never a phone HOME replacement. */
class PhoneDesktopActivity : AdwaitaActivity() {
 private data class App(val pkg: String, val name: String, val icon: Drawable)
 private var apps = emptyList<App>()
 private var filtered = emptyList<App>()
 private val recent = linkedMapOf<String, App>()
 private val worker = Executors.newSingleThreadExecutor()
 private val main = Handler(Looper.getMainLooper())
 private lateinit var ui: AdwaitaUi
 private lateinit var grid: GridView
 private lateinit var status: TextView
 private lateinit var dock: LinearLayout
 private lateinit var clock: TextClock
 private lateinit var search: EditText
 private var scid = ""
 private var pending = false
 @Suppress("DEPRECATION")
 private fun displayId() = if (Build.VERSION.SDK_INT >= 30) display?.displayId ?: 0 else windowManager.defaultDisplay.displayId
 private fun sessionActive() = CompanionService.instance?.features?.scrcpy?.desktopSession(scid, displayId()) == true
 private val guard = object : Runnable {
  override fun run() {
   if (!sessionActive()) { finish(); return }
   main.postDelayed(this, 1000)
  }
 }
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  scid = intent.getStringExtra("scid").orEmpty()
  if (!scid.matches(Regex("[0-7][0-9a-f]{7}")) || !sessionActive()) { finish(); return }
  ui = AdwaitaUi(this)
  val root = ui.column().apply { setBackgroundColor(ui.window) }
  val header = LinearLayout(this).apply {
   gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(24), ui.dp(14), ui.dp(24), ui.dp(14))
  }
  val heading = ui.column()
  heading.addView(ui.label("Unity Desktop", 22f, true))
  status = ui.label("Loading phone apps…", 12f, secondary = true)
  heading.addView(status)
  header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
  clock = TextClock(this).apply { textSize = 14f; setTextColor(ui.muted); format12Hour = "h:mm a"; format24Hour = "HH:mm" }
  header.addView(clock)
  root.addView(header)
  search = EditText(this).apply {
   hint = "Search phone apps"; setSingleLine(true); textSize = 14f; setTextColor(ui.text); setHintTextColor(ui.muted)
   background = ui.shape(ui.surface, 12); setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8))
  }
  root.addView(search, LinearLayout.LayoutParams(-1, ui.dp(44)).apply { setMargins(ui.dp(24), 0, ui.dp(24), ui.dp(16)) })
  grid = GridView(this).apply {
   numColumns = GridView.AUTO_FIT; columnWidth = ui.dp(112); stretchMode = GridView.STRETCH_COLUMN_WIDTH
   horizontalSpacing = ui.dp(12); verticalSpacing = ui.dp(12)
   setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(24)); clipToPadding = false
   adapter = appAdapter
   setOnItemClickListener { _, _, position, _ -> open(filtered[position]) }
  }
  root.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
  root.addView(ui.divider())
  val footer = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(ui.sidebar); setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8)) }
  footer.addView(ui.label("Apps", 13f, true).apply { setPadding(ui.dp(8), 0, ui.dp(16), 0) })
  dock = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
  footer.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(dock) }, LinearLayout.LayoutParams(0, ui.dp(48), 1f))
  footer.addView(ui.iconButton(android.R.drawable.ic_menu_close_clear_cancel, "Close phone desktop") { CompanionService.instance?.features?.scrcpy?.stop(); finish() })
  root.addView(footer)
  setContentView(root); applyInsets(root)
  search.addTextChangedListener(object : TextWatcher {
   override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
   override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { filter() }
   override fun afterTextChanged(s: Editable?) {}
  })
  worker.execute {
   val loaded = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
    .filter { it.activityInfo.enabled && it.activityInfo.applicationInfo.enabled && validAppPackage(it.activityInfo.packageName) }
    .distinctBy { it.activityInfo.packageName }
    .map { App(it.activityInfo.packageName, it.loadLabel(packageManager).toString(), it.loadIcon(packageManager)) }
    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
   main.post { if (!isDestroyed) { apps = loaded; filter(); updateStatus() } }
  }
 }
 private val appAdapter = object : BaseAdapter() {
  override fun getCount() = filtered.size
  override fun getItem(position: Int) = filtered[position]
  override fun getItemId(position: Int) = position.toLong()
  override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
   val app = filtered[position]
   return ui.column().apply {
    gravity = Gravity.CENTER; background = ui.ripple(android.graphics.Color.TRANSPARENT)
    setPadding(ui.dp(8), ui.dp(16), ui.dp(8), ui.dp(12)); contentDescription = app.name
    addView(ImageView(this@PhoneDesktopActivity).apply { setImageDrawable(app.icon); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
    addView(ui.label(app.name, 13f).apply { gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, ui.dp(10), 0, 0) }, LinearLayout.LayoutParams(-1, ui.dp(48)))
   }
  }
 }
 private fun filter() {
  val query = search.text.toString().trim()
  filtered = apps.filter { it.name.contains(query, true) || it.pkg.contains(query, true) }
  appAdapter.notifyDataSetChanged()
 }
 private fun updateStatus() {
  status.text = if (packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT))
   "${apps.size} phone apps · Drag window edges to resize · Dock reopens recent apps"
  else "${apps.size} phone apps · Resize the desktop to reflow · Back returns to Apps"
 }
 private fun open(app: App) {
  if (pending || !sessionActive()) return
  pending = true; status.text = "Opening ${app.name}…"
  worker.execute {
   val result = runCatching { checkNotNull(CompanionService.instance).features.scrcpy.launchDesktopApp(scid, displayId(), app.pkg) }
   main.post {
    if (isDestroyed) return@post
    pending = false; updateStatus()
    result.onSuccess {
     recent.remove(app.pkg); recent[app.pkg] = app
     while (recent.size > 10) recent.remove(recent.keys.first())
     dock.removeAllViews()
     for (entry in recent.values) dock.addView(ImageButton(this).apply {
      setImageDrawable(entry.icon); contentDescription = entry.name
      background = ui.ripple(android.graphics.Color.TRANSPARENT); setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))
      scaleType = ImageView.ScaleType.FIT_CENTER; setOnClickListener { open(entry) }
     }, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
    }.onFailure { Toast.makeText(this, it.message ?: "Could not open app", Toast.LENGTH_LONG).show() }
   }
  }
 }
 override fun onResume() { super.onResume(); if (sessionActive()) main.post(guard) else finish() }
 override fun onPause() { main.removeCallbacks(guard); super.onPause() }
 override fun onDestroy() { main.removeCallbacksAndMessages(null); worker.shutdownNow(); super.onDestroy() }
}
