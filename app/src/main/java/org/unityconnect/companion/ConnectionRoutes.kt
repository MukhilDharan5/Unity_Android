package org.unityconnect.companion

internal enum class LinkKind { BLUETOOTH, LAN }

/** Live authenticated channels only. Removing a link never removes its sibling. */
internal class ConnectionRoutes<T : Any> {
 private val links = mutableMapOf<Pair<String, LinkKind>, T>()
 @Synchronized fun put(kind: LinkKind, value: T, peer: String = "") { links[peer to kind] = value }
 @Synchronized fun remove(kind: LinkKind, value: T) { links.entries.removeAll { it.key.second == kind && it.value === value } }
 @Synchronized fun contains(value: T) = links.values.any { it === value }
 @Synchronized fun values() = links.values.toList()
 @Synchronized fun kinds(peer: String? = null) = links.keys.filter { peer == null || it.first == peer }.map { it.second }.toSet()
 @Synchronized fun select(feature: String, peer: String = ""): T? {
  val bulk = feature in setOf("files", "photos", "browsing", "audio", "screen", "scrcpy", "camera", "microphone")
  return if (bulk) links[peer to LinkKind.LAN] ?: links[peer to LinkKind.BLUETOOTH] else links[peer to LinkKind.BLUETOOTH] ?: links[peer to LinkKind.LAN]
 }
}
