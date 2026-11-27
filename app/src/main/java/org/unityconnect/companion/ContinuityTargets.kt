package org.unityconnect.companion

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.Locale

internal object ContinuityTargets {
 data class App(val name: String, val intent: Intent)
 private data class Counterpart(val packages: List<String>, val aliases: List<String>, val web: String?)

 private fun app(packages: String, aliases: String, web: String? = null) =
  Counterpart(packages.split('|'), aliases.lowercase(Locale.ROOT).split('|'), web)

 private val counterparts = listOf(
  app("com.whatsapp", "WhatsApp|WhatsApp Web|ZapZap|io.github.mimbrero.WhatsAppDesktop|io.github.eneshecan.WhatsAppForLinux|com.rtosta.zapzap", "https://web.whatsapp.com/"),
  app("com.whatsapp.w4b", "WhatsApp Business", "https://web.whatsapp.com/"),
  app("com.google.android.apps.youtube.music", "YouTube Music|YTMDesktop|app.ytmdesktop.ytmdesktop|com.github.th_ch.youtube-music|Pear Desktop", "https://music.youtube.com/"),
  app("com.google.android.youtube", "YouTube", "https://www.youtube.com/"),
  app("org.telegram.messenger|org.telegram.messenger.web", "Telegram|Telegram Desktop|org.telegram.desktop|telegramdesktop", "https://web.telegram.org/"),
  app("org.thoughtcrime.securesms", "Signal|Signal Desktop|org.signal.Signal"),
  app("com.discord", "Discord|com.discordapp.Discord", "https://discord.com/app"),
  app("com.spotify.music", "Spotify|com.spotify.Client", "https://open.spotify.com/"),
  app("com.Slack", "Slack|com.slack.Slack", "https://app.slack.com/"),
  app("com.microsoft.teams", "Microsoft Teams|Teams|Teams for Linux|com.microsoft.Teams", "https://teams.microsoft.com/"),
  app("com.android.chrome", "Google Chrome|Chrome|com.google.Chrome|google-chrome|google-chrome-stable"),
  app("org.mozilla.firefox", "Firefox|org.mozilla.firefox"),
  app("com.brave.browser", "Brave|Brave Browser|com.brave.Browser"),
  app("com.microsoft.emmx", "Microsoft Edge|com.microsoft.Edge|microsoft-edge"),
  app("com.google.android.gm", "Gmail", "https://mail.google.com/"),
  app("com.google.android.apps.docs", "Google Drive", "https://drive.google.com/"),
  app("com.google.android.apps.docs.editors.docs", "Google Docs", "https://docs.google.com/document/"),
  app("com.google.android.apps.docs.editors.sheets", "Google Sheets", "https://docs.google.com/spreadsheets/"),
  app("com.google.android.calendar", "Google Calendar", "https://calendar.google.com/"),
  app("com.google.android.apps.photos", "Google Photos", "https://photos.google.com/"),
  app("com.google.android.apps.maps", "Google Maps", "https://www.google.com/maps"),
  app("com.google.android.apps.messaging", "Google Messages|Messages for web", "https://messages.google.com/web/"),
  app("com.microsoft.office.outlook", "Microsoft Outlook|Outlook", "https://outlook.live.com/"),
  app("com.microsoft.skydrive", "Microsoft OneDrive|OneDrive", "https://onedrive.live.com/"),
  app("com.dropbox.android", "Dropbox|com.dropbox.Client", "https://www.dropbox.com/"),
  app("notion.id", "Notion", "https://www.notion.so/"),
  app("com.todoist", "Todoist|com.todoist.Todoist", "https://app.todoist.com/"),
  app("com.trello", "Trello", "https://trello.com/"),
  app("com.figma.mirror", "Figma", "https://www.figma.com/"),
  app("us.zoom.videomeetings", "Zoom|Zoom Workplace|us.zoom.Zoom", "https://zoom.us/"),
  app("com.github.android", "GitHub|GitHub Mobile", "https://github.com/"),
  app("com.reddit.frontpage", "Reddit", "https://www.reddit.com/"),
  app("com.instagram.android", "Instagram", "https://www.instagram.com/"),
  app("com.facebook.katana", "Facebook", "https://www.facebook.com/"),
  app("com.facebook.orca", "Messenger|Facebook Messenger", "https://www.messenger.com/"),
  app("com.linkedin.android", "LinkedIn", "https://www.linkedin.com/"),
  app("com.pinterest", "Pinterest", "https://www.pinterest.com/"),
  app("com.twitter.android", "Twitter|X", "https://x.com/"),
  app("com.zhiliaoapp.musically", "TikTok", "https://www.tiktok.com/"),
  app("tv.twitch.android.app", "Twitch", "https://www.twitch.tv/"),
  app("com.netflix.mediaclient", "Netflix", "https://www.netflix.com/"),
  app("com.amazon.avod.thirdpartyclient", "Prime Video|Amazon Prime Video", "https://www.primevideo.com/"),
  app("com.soundcloud.android", "SoundCloud", "https://soundcloud.com/"),
  app("deezer.android.app", "Deezer", "https://www.deezer.com/")
 )

 fun foregroundApp(context: Context, packageName: String): String? {
  val pm = context.packageManager
  if (launchIntent(context, packageName) == null || pm.queryIntentActivities(Intent(Intent.ACTION_MAIN)
    .addCategory(Intent.CATEGORY_HOME).setPackage(packageName), 0).isNotEmpty()) return null
  return runCatching { pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString() }.getOrNull()
 }

 fun resolve(context: Context, desktopId: String, name: String): App? {
  val pm = context.packageManager
  val id = desktopId.removeSuffix(".desktop")
  val label = name.trim().lowercase(Locale.ROOT)
  val key = id.lowercase(Locale.ROOT)
  val counterpart = counterparts.firstOrNull { id in it.packages || key in it.aliases }
   ?: counterparts.singleOrNull { label in it.aliases }
  val matched = (listOf(id) + counterpart?.packages.orEmpty()).firstNotNullOfOrNull { launchIntent(context, it) }
  if (matched != null) return App(name, matched)
  val candidates = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
   .filter { it.loadLabel(pm).toString().trim().lowercase(Locale.ROOT) == label }
   .map { it.activityInfo.packageName }.distinct()
  candidates.singleOrNull()?.let { pkg ->
   launchIntent(context, pkg)?.let { return App(name, it) }
  }
  val web = counterpart?.web ?: return null
  return App(name, Intent(Intent.ACTION_VIEW, Uri.parse(web)).addCategory(Intent.CATEGORY_BROWSABLE))
 }

 private fun launchIntent(context: Context, pkg: String): Intent? =
  if (pkg == context.packageName || pkg.startsWith("org.unityconnect.") || pkg == "com.android.settings") null
  else context.packageManager.getLaunchIntentForPackage(pkg)
}
