package org.unityconnect.companion

import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

class Connection internal constructor(private val service: CompanionService,
 private val readSecret: (() -> String?)? = null,
 private val storeSecret: ((String) -> Unit)? = null,
 private val openControl: (TlsEndpoint, (Closeable) -> Unit) -> SecureChannel = { endpoint, opening -> endpoint.open(StreamKind.CONTROL, 100000, opening) }) {
 // Up to sixteen long-lived connectors plus one recovery/retry publisher.
 private val scheduler = ScheduledThreadPoolExecutor(17).apply { removeOnCancelPolicy = true }
 private val routes = ConnectionRoutes<Channel>()
 private data class Link(val computer: Computer, val kind: LinkKind) {
  override fun equals(other: Any?) = other is Link && computer.fingerprint == other.computer.fingerprint && kind == other.kind
  override fun hashCode() = 31 * computer.fingerprint.hashCode() + kind.hashCode()
 }
 private val networkPaths = ConcurrentHashMap<String, NetworkPaths>()
 private val connectionMetadata = ConcurrentHashMap<String, ConnectionMetadata>()
 private fun metadata(pin: String) = connectionMetadata.getOrPut(pin) { ConnectionMetadata(service, pin) }
 private val phoneUpdates = ConcurrentHashMap<String, JSONObject>()
 private val migratingLinks = ConcurrentHashMap<String, LinkKind>()
 private val openingLanEndpoints = ConcurrentHashMap<Link, TlsEndpoint>()
 private val routeRevisions = ConcurrentHashMap<Link, Long>()
 private fun activePin() = Computers(service).selected()
 private fun selected(feature: String) = routes.select(feature, activePin())
 val connectedComputers: Set<String> get() = routes.values().map { it.link.computer.fingerprint }.toSet()
 fun computerConnected(pin: String) = pin in connectedComputers
 val selectedReady get() = computerConnected(activePin())
 @Volatile var lanError = ""
  private set
 val lanEndpointLabel: String? get() = routes.values().firstOrNull { it.kind==LinkKind.LAN && it.link.computer.fingerprint==activePin() }?.endpoint?.let { "${it.host}:${it.port}" }
 internal val connectedBluetoothAddress: String? get() = routes.values().firstOrNull { it.kind == LinkKind.BLUETOOTH && it.link.computer.fingerprint==activePin() }?.endpoint?.bluetoothAddress
 private val lifecycle = Any()
 private val pairingLocks = ConcurrentHashMap<String, ReentrantLock>()
 private val opening = ConcurrentHashMap<Link, Closeable>()
 private val commands = ConcurrentHashMap<String, Channel>()
 private data class MediaCommand(val fingerprint: String,var response: JSONObject?=null)
 private val mediaCommands=linkedMapOf<String,MediaCommand>()
 private val streams = ConcurrentHashMap<String, Channel>()
 private val desktopMedia = ConcurrentHashMap<String, JSONObject>()
 private val desktopSound = ConcurrentHashMap<String, JSONObject>()
 fun selectionChanged() {
  service.features.desktopMedia.clear(); service.features.sound.clearDesktop()
  service.features.continuity.settingsChanged()
  desktopMedia[activePin()]?.let { service.features.desktopMedia.receive(it) }
  desktopSound[activePin()]?.let { service.features.sound.receive(it) }
  if (ready) connectedStatus()
 }
 private data class Pending(val channel: Channel, val callback: (Boolean, JSONObject?, String) -> Unit, val feature: String)
 private val replies = ConcurrentHashMap<String, Pending>()
 private val main = Handler(Looper.getMainLooper())
 @Volatile private var stopped = false
 private var started = false
 private val running = mutableSetOf<Link>()
 private val scheduled = mutableMapOf<Link, ScheduledFuture<*>>()
 private val revisions = mutableMapOf<Link, Long>()
 private val retryImmediately = mutableSetOf<Link>()
 @Volatile var ready = false
 private val configured = linkedSetOf<Link>()
 val transportLabel get() = when (routes.kinds(activePin())) {
  setOf(LinkKind.BLUETOOTH, LinkKind.LAN) -> "Bluetooth + Wi-Fi / LAN"
  setOf(LinkKind.BLUETOOTH) -> "Bluetooth"
  else -> "Wi-Fi / LAN"
 }

 private inner class Channel(val link: Link, val endpoint: TlsEndpoint, val tls: SecureChannel) {
  val kind get() = link.kind
  private val outgoing = ArrayBlockingQueue<JSONObject>(32)
  private val recovery = ArrayBlockingQueue<JSONObject>(4)
  private val outgoingReady = Semaphore(0)
  @Volatile var capabilities = JSONArray()
  @Volatile var open = true
  @Volatile var connectionInfo = false
  var writer: Thread? = null
  fun offers(feature: String): Boolean {
   return capability(feature)?.optString("status") == "available"
  }
  fun capability(feature: String): JSONObject? {
   val caps = capabilities
   return (0 until caps.length()).firstNotNullOfOrNull { caps.optJSONObject(it)?.takeIf { c -> c.optString("id") == feature } }
  }
  fun send(message: JSONObject, blocking: Boolean = false, priority: Boolean = false): Boolean {
   if (!open || stopped || !routes.contains(this)) return false
   val accepted = when {
    priority -> recovery.offer(message)
    blocking -> outgoing.offer(message, 10, TimeUnit.SECONDS)
    else -> outgoing.offer(message)
   }
   if (accepted) outgoingReady.release()
   return accepted && open && !stopped && routes.contains(this)
  }
  fun nextMessage(): JSONObject {
   // Keep each idle transport alive even when traffic normally prefers the other.
   if (!outgoingReady.tryAcquire(20, TimeUnit.SECONDS)) return JSONObject().put("type", "ping")
   return recovery.poll() ?: outgoing.take()
  }
  fun close() { open = false; runCatching { tls.close() }; writer?.interrupt(); outgoing.clear(); recovery.clear() }
 }

 internal fun streamEndpoint(requestId: String, feature: String): TlsEndpoint {
  require(feature in listOf("audio", "screen", "scrcpy", "camera", "microphone"))
  val channel = commands[requestId] ?: error("The connection for this stream disconnected")
  streams[feature] = channel
  if (!channel.open || !routes.contains(channel)) {
   streams.remove(feature, channel); error("The connection for this stream disconnected")
  }
  return channel.endpoint.copy(context = PinnedTls.context(metadata(channel.link.computer.fingerprint).fingerprints()))
 }
 /** Hold this exact channel until end/abort. A reconnect must never continue a partial file. */
 internal fun fileSender(requestId: String? = null): (JSONObject) -> Unit {
  val channel = if (requestId == null) selected("files") ?: error("Connect first")
   else commands[requestId] ?: error("The original gallery connection disconnected")
  return { data -> check(channel.send(JSONObject().put("type", "event").put("feature", "files").put("data", data), true)) {
   "File connection lost or send queue full; retry the transfer"
  } }
 }
 fun desktopAvailable(feature: String): Boolean {
  val pin = activePin()
  return routes.values().any { it.link.computer.fingerprint == pin && it.offers(feature) }
 }
 internal fun continuityComputer(): String? = activePin().takeIf { desktopAvailable(Continuity.ID) }
 internal fun sendContinuity(pin: String, data: JSONObject): Boolean {
  if (pin != activePin()) return false
  val channel = routes.values().filter { it.link.computer.fingerprint == pin && it.offers(Continuity.ID) }
   .minByOrNull { it.kind != LinkKind.BLUETOOTH } ?: return false
  return channel.send(JSONObject().put("type", "event").put("feature", Continuity.ID).put("data", data))
 }
 internal fun desktopOffersPeripherals() = routes.values().any { it.offers("peripherals") }
 internal fun commandComputerPin(id: String): String? = commands[id]?.takeIf { it.open && routes.contains(it) }?.link?.computer?.fingerprint
 internal fun commandLive(id: String) = commands[id]?.let { it.open && routes.contains(it) } == true
 internal fun sendPeripherals(legacy: JSONObject, current: JSONObject): Boolean {
  val channels = routes.values().filter { it.offers("peripherals") }.distinctBy { it.link.computer.fingerprint }
  return channels.isNotEmpty() && channels.map { channel ->
   val data = if ((channel.capability("peripherals")?.optInt("revision") ?: 0) >= 2) current else legacy
   channel.send(JSONObject().put("type", "event").put("feature", "peripherals").put("data", data))
  }.all { it }
 }
 internal fun artworkRoute(): Any? = selected("files")
 fun request(feature: String, action: String, data: JSONObject = JSONObject(), reply: (Boolean, String) -> Unit) {
  requestResult(feature, action, data) { ok, _, error -> reply(ok, error) }
 }
 internal fun requestResult(feature: String, action: String, data: JSONObject = JSONObject(), reply: (Boolean, JSONObject?, String) -> Unit) {
  check(ready) { "Connect first" }
  check(desktopAvailable(feature)) { "Enable this feature on your computer and update both apps" }
  require(feature in listOf("lock", "screen", "scrcpy", "desktop_media", "sound", "audio", "peripherals"))
  val channel = (if (feature == "peripherals") {
   val pin = activePin()
   routes.values().filter { it.link.computer.fingerprint == pin && it.offers(feature) }.minByOrNull { it.kind != LinkKind.LAN }
  } else selected(feature)) ?: error("Connect first")
  val id = UUID.randomUUID().toString().replace("-", "")
  synchronized(replies) { check(replies.size < 8) { "Too many pending requests" }; replies[id] = Pending(channel, reply, feature) }
  if (!channel.send(JSONObject().put("type", "request").put("id", id).put("feature", feature).put("action", action).put("data", data))) {
   replies.remove(id); error("Connection unavailable or send queue full")
  }
  val timeout = if (feature == "peripherals" && action != "refresh") 55_000L else 10_000L
  main.postDelayed({ replies.remove(id)?.callback?.invoke(false, null, "Computer request timed out") }, timeout)
 }
 private fun failReplies(channel: Channel? = null) {
  replies.entries.toList().forEach { (id, pending) ->
   if ((channel == null || pending.channel === channel) && replies.remove(id, pending)) {
    main.post { pending.callback(false, null, "The connection for this request disconnected") }
   }
  }
 }
 fun start() = refreshLinks()

 private fun refreshLinks(updatedPin: String? = null) {
  synchronized(lifecycle) {
  if (stopped) return
  if (!started) scheduler.scheduleWithFixedDelay({ runCatching { sendPhoneUpdates() } }, 5, 5, TimeUnit.SECONDS)
  started = true
  val wanted = linkedSetOf<Link>()
  Computers(service).all().forEach { computer ->
   val mode = computer.transport
   val bluetooth = metadata(computer.fingerprint).bluetoothAddress(computer.bluetooth)
   if (mode != "bluetooth") {
    val paths = networkPaths.getOrPut(computer.fingerprint) { NetworkPaths(service, computer.fingerprint) }
    if (paths.candidates(computer.host, computer.port).isNotEmpty() || mode == "both" && bluetooth.isNotBlank()) {
     wanted.add(Link(computer, LinkKind.LAN))
    }
   }
   if (mode != "lan" && bluetooth.isNotBlank()) wanted.add(Link(computer, LinkKind.BLUETOOTH))
  }
  (configured - wanted).forEach { link ->
   configured.remove(link); scheduled.remove(link)?.cancel(false); revisions.remove(link)
   routeRevisions.merge(link, 1L, Long::plus)
   runCatching { opening.remove(link)?.close() }
   routes.values().filter { it.link==link }.forEach { routes.remove(it.kind,it); it.close() }
  }
  val added = wanted - configured; configured.addAll(wanted)
  migratingLinks.entries.removeIf { (pin, kind) -> wanted.none { it.computer.fingerprint == pin && it.kind == kind } }
  ready = routes.values().isNotEmpty()
  if (configured.isEmpty()) { service.status("Add your computer in Settings", ConnectionPhase.RECONNECTING); return }
  added.forEach { link -> schedule(link, 0, 0) }
  (configured - added).forEach { link ->
   if (updatedPin == null) retryLink(link)
   // Restart pending attempts with newly authenticated addresses or pins.
   else if (link.computer.fingerprint == updatedPin && link.kind !in routes.kinds(updatedPin)) retryLink(link, invalidate = true)
  }
  if (ready) connectedStatus()
  }
 }
 private fun schedule(link: Link, attempt: Int, delay: Long) {
  // Called under lifecycle; at most one scheduled/running connector per radio.
  if (stopped || scheduler.isShutdown || link !in configured) return
  scheduled.remove(link)?.cancel(false)
  val revision = (revisions[link] ?: 0L) + 1
  revisions[link] = revision
  scheduled[link] = scheduler.schedule({
   val shouldConnect = synchronized(lifecycle) {
    if (revisions[link] != revision) false else {
     scheduled.remove(link)
     !stopped && running.add(link)
    }
   }
   if (shouldConnect) connect(link, attempt)
  }, delay, TimeUnit.MILLISECONDS)
 }
 internal fun retry(kind: LinkKind, invalidate: Boolean = false) {
  synchronized(lifecycle) { configured.filter { it.kind==kind }.forEach { retryLink(it, invalidate) } }
 }
 private fun retryLink(link: Link, invalidate: Boolean = false) {
  synchronized(lifecycle) {
   if (stopped || link !in configured) return
   if (!invalidate && routes.values().any { it.link==link }) return
   if (invalidate) routeRevisions.merge(link, 1L, Long::plus)
   if (link in running) {
    retryImmediately.add(link)
    if (invalidate) { routes.values().firstOrNull { it.link==link }?.close(); runCatching { opening[link]?.close() } }
   } else schedule(link,0,0)
  }
 }
 internal fun networkChanged(network: android.net.Network? = null, lost: Boolean = false, defaultOnly: Boolean = false) {
  synchronized(lifecycle) { configured.filter { it.kind==LinkKind.LAN } }.forEach { link ->
   val channel = routes.values().firstOrNull { it.link == link }
   if (channel != null) {
    val live = channel.endpoint
    val vpn = LanNetwork.activeVpn(service)
    val boundNetworkLost = lost && network == live.network && (!defaultOnly || !LanNetwork.isPresent(service, network))
    val sourceLost = live.localAddress?.let { !LanNetwork.hasLocalAddress(it) } == true
    // The default can change to cellular while an explicitly bound Wi-Fi socket still works.
    if (boundNetworkLost || sourceLost || (vpn != null && vpn != live.network)) {
     synchronized(lifecycle) { if (routes.contains(channel)) retryLink(link, invalidate = true) }
    }
   } else {
    val endpoint = openingLanEndpoints[link]
    val route = endpoint?.let { LanNetwork.route(service, it.host) }
    val changed = endpoint != null && (route?.network != endpoint.network || route?.localAddress != endpoint.localAddress)
    synchronized(lifecycle) {
     if (routes.values().none { it.link == link } && openingLanEndpoints[link] === endpoint) {
      retryLink(link, changed || lost && endpoint?.network == network && !defaultOnly)
     }
    }
   }
  }
  queuePhoneUpdates()
 }
 private fun queuePhoneUpdates(pin: String? = null) {
  val peers = if (pin != null) setOf(pin) else synchronized(lifecycle) { configured.map { it.computer.fingerprint }.toSet() }
  if (peers.isEmpty() || stopped) return
  val update = ConnectionMetadata.phoneUpdate(service)
  peers.forEach { peer ->
   val latest = phoneUpdates.compute(peer) { _, pending ->
    if (pending?.optString("lan_addresses") == update.optString("lan_addresses")) pending else update
   }
   if (latest === update) sendPhoneUpdates(peer)
  }
 }
 private fun sendPhoneUpdates(onlyPin: String? = null) {
  phoneUpdates.forEach { (pin, data) ->
   if (onlyPin != null && pin != onlyPin) return@forEach
   val message = JSONObject().put("type", "event").put("feature", ConnectionMetadata.FEATURE).put("data", data)
   routes.values().filter { it.link.computer.fingerprint == pin && it.connectionInfo && it.open }
    .forEach { it.send(message, priority = true) }
  }
 }
 private fun migrateConnection(pin: String, paths: NetworkPaths, addressesChanged: Boolean = false) {
  if (metadata(pin).revision() == 0L || migratingLinks.containsKey(pin)) return
  val expected = metadata(pin).currentFingerprint()
  val links = routes.values().filter { it.link.computer.fingerprint == pin && it.open }
  val configuredBluetooth = Computers(service).all().firstOrNull { it.fingerprint == pin }?.bluetooth
  val stale = links.filter { channel ->
   channel.tls.peerFingerprint != null && channel.tls.peerFingerprint != expected ||
    addressesChanged && links.size > 1 && when (channel.kind) {
     LinkKind.LAN -> paths.candidates("", 17161).isNotEmpty() && !paths.advertises(channel.endpoint.host, channel.endpoint.port)
     LinkKind.BLUETOOTH -> !configuredBluetooth.isNullOrBlank() && channel.endpoint.bluetoothAddress != configuredBluetooth
    }
  }
  // Replace one radio at a time. The other authenticated session carries retries.
  val replacement = links.any { it.tls.peerFingerprint == expected }
  val victim = if (replacement) stale.firstOrNull() else stale.firstOrNull { it.kind == LinkKind.LAN } ?: stale.firstOrNull()
  victim?.let {
   synchronized(lifecycle) {
    val stalePin = it.tls.peerFingerprint?.let { peer -> peer != expected } == true
    if (routes.contains(it) && (stalePin || routes.kinds(pin).size > 1) && migratingLinks.putIfAbsent(pin, it.kind) == null) {
     retryLink(it.link, invalidate = true)
    }
   }
  }
 }
 private fun receiveConnectionSnapshot(live: Channel, data: JSONObject, paths: NetworkPaths) {
  check(live.open && routes.contains(live)) { "Stale connection update" }
  val pin = live.link.computer.fingerprint
  check(Computers(service).all().any { it.fingerprint == pin }) { "Computer was forgotten" }
  val metadata = metadata(pin)
  val wasSupported = live.connectionInfo
  val changed = synchronized(metadata) {
   val updated = metadata.receive(data)
   // Serialize caching with validation across the two reader threads.
   var addressesChanged = false
   if (data.getLong("revision") == metadata.revision()) {
    val lanChanged = paths.receive(data)
    val addresses = data.getJSONArray("bluetooth_addresses").let { a -> (0 until a.length()).map { a.getString(it) } }
    val bluetoothChanged = Computers(service).updateBluetooth(pin, addresses)
    addressesChanged = lanChanged || bluetoothChanged
   }
   live.connectionInfo = true
   updated || addressesChanged
  }
  live.send(JSONObject().put("type", "event").put("feature", ConnectionMetadata.FEATURE)
   .put("data", JSONObject().put("version", 1).put("kind", "ack").put("revision", data.getLong("revision"))), priority = true)
  val pending = phoneUpdates[pin]
  if (pending != null && pending.optString("update_id") == data.optString("phone_update")) phoneUpdates.remove(pin, pending)
  if (!wasSupported) {
   if (pending == null) queuePhoneUpdates(pin) else sendPhoneUpdates(pin)
  }
  if (changed) {
   refreshLinks(pin)
   migrateConnection(pin, paths, addressesChanged = true)
  }
 }
 fun stop() {
  synchronized(lifecycle) {
   stopped = true; ready = false
   scheduled.values.forEach { it.cancel(false) }; scheduled.clear(); retryImmediately.clear()
   opening.values.forEach { runCatching { it.close() } }; opening.clear()
   routes.values().forEach { routes.remove(it.kind, it); it.close() }
   failReplies(); commands.clear(); synchronized(mediaCommands) { mediaCommands.clear() }; streams.clear(); phoneUpdates.clear(); migratingLinks.clear(); service.features.disconnected()
  }
  scheduler.shutdownNow()
 }
 fun send(message: JSONObject, blocking: Boolean = false): Boolean {
  if (stopped) return false
  if (message.optString("type") == "capabilities") {
   val channels = routes.values()
   return channels.isNotEmpty() && channels.map { it.send(capabilitiesFor(it), blocking) }.all { it }
  }
  if (message.optString("type") == "result") {
   // Reply on the command's original link, even if the preferred link changed.
   val id = message.optString("id")
   synchronized(mediaCommands) { mediaCommands[id]?.response=JSONObject(message.toString()) }
   val channel = commands.remove(id) ?: return false
   return channel.send(message, blocking)
  }
  val feature=message.optString("feature")
  // Shared phone snapshots reach each computer once, over that computer's preferred link.
  if (message.optString("type")=="event" && feature !in listOf("urls","files") && message.optJSONObject("data")?.optString("kind")!="artwork") {
   val channels=connectedComputers.mapNotNull { routes.select(feature,it) }
   return channels.isNotEmpty() && channels.map { it.send(message,blocking) }.all { it }
  }
  return selected(if (message.optJSONObject("data")?.optString("kind")=="artwork") "files" else feature)?.send(message,blocking) ?: false
 }
 private fun capabilitiesFor(channel: Channel) = JSONObject().put("type", "capabilities").put("capabilities",
  service.features.capabilities(channel.link.computer.fingerprint, channel.capability(Continuity.ID) != null, channel.capability("camera") != null))
 internal fun streamFailureReporter(id: String): (String) -> Unit {
  // Keep the command's original link after its initial success reply retires
  // commands[id]. A later playback error still belongs to that same session.
  val channel = commands[id] ?: error("Stream command disconnected")
  return { error ->
   commands.remove(id, channel)
   channel.send(JSONObject().put("type", "result").put("id", id)
    .put("ok", false).put("data", JSONObject()).put("error", error.take(180)))
  }
 }
 private fun connectedStatus() {
  service.status("${connectedComputers.size} computer(s) connected. Selected: ${Computers(service).all().firstOrNull { it.fingerprint==activePin() }?.name.orEmpty()} · $transportLabel", ConnectionPhase.CONNECTED)
 }
 private fun connect(link: Link, attempt: Int) {
  if (stopped) return
  val kind=link.kind; val pin=link.computer.fingerprint
  val computer=Computers(service).all().firstOrNull { it.fingerprint==pin } ?: link.computer
  val networkPaths=this.networkPaths.getOrPut(pin) { NetworkPaths(service, pin) }
  val pairing=pairingLocks.getOrPut(pin) { ReentrantLock() }
  val routeRevision = routeRevisions[link] ?: 0L
  fun checkRoute() {
   check(!stopped && routeRevision == (routeRevisions[link] ?: 0L)) { "Connection route changed" }
  }
  fun secret() = if (readSecret!=null) readSecret.invoke() else service.credentials.readSecret(pin)
  var channel: Channel? = null
  var pairingHeld = false
  var nextAttempt = attempt + 1
  var failure = "Connection lost"
  var waitingForPair = false
  try {
   // Only one first-time pairing prompt/secret exchange, then authenticate both links.
   if (secret() == null) {
    pairingHeld = pairing.tryLock()
    if (!pairingHeld) { waitingForPair = true; nextAttempt = 0; return }
   }
   val fingerprint = pin
   require(fingerprint.length == 64 && Protocol.unhex(fingerprint).size == 32) { "Enter the verified computer fingerprint" }
   val context = PinnedTls.context(metadata(pin).fingerprints())
   val candidates = if (kind==LinkKind.BLUETOOTH) listOf(TlsEndpoint("",computer.port,context,
    metadata(pin).bluetoothAddress(computer.bluetooth),service))
   else LanNetwork.endpoints(service,networkPaths.candidates(computer.host,computer.port)).map { (address,route) ->
    TlsEndpoint(address.host,address.port,context,android=service,network=route.network,connectTimeoutMs=2500,localAddress=route.localAddress)
   }
   check(candidates.isNotEmpty()) { "Waiting for this computer’s encrypted Wi-Fi addresses over Bluetooth" }
   var selected: TlsEndpoint? = null
   var connection: SecureChannel? = null
   var lastFailure: Exception? = null
   for (candidate in candidates) {
    checkRoute()
    if (kind==LinkKind.LAN) openingLanEndpoints[link]=candidate
    try {
     connection = openControl(candidate) { socket -> opening[link] = socket; checkRoute() }
     checkRoute()
     selected=candidate; break
    } catch (error: Exception) { lastFailure=error; runCatching { opening.remove(link)?.close() } }
   }
   val destination=selected ?: throw (lastFailure ?: IllegalStateException("Computer connection unavailable"))
   val tls=checkNotNull(connection)
   opening[link] = tls
   checkRoute()
   val input = DataInputStream(tls.inputStream); val output = DataOutputStream(tls.outputStream)
   Protocol.write(output, JSONObject().put("type", "hello").put("version", 1).put("device_id", service.credentials.id)
    .put("network_info",true).put("connection_info",true).put("name", ((Build.MODEL ?: "Android") + service.getString(R.string.peer_name_suffix)).take(128)).put("capabilities", service.features.capabilities(pin)))
   var response = Protocol.read(input)
   if (response.getString("type") == "pair_pending") {
    service.status("Approve this phone in Unity on ${computer.name}.", ConnectionPhase.PAIRING)
    response = Protocol.read(input)
    require(response.getString("type") == "pair_result")
    if (storeSecret!=null) storeSecret.invoke(response.getString("secret")) else service.credentials.storeSecret(response.getString("secret"),pin)
    failure = "Paired. Establishing both trusted connections…"; nextAttempt = 0
    return
   }
   require(response.getString("type") == "challenge")
   val secret = secret() ?: error("Remove this phone on desktop and pair again")
   val nonce = response.getString("nonce"); require(nonce.length == 64)
   Protocol.write(output, JSONObject().put("type", "proof").put("mac", Protocol.proof(secret, service.credentials.id, nonce)))
   require(Protocol.read(input).getString("type") == "ready")
   if (pairingHeld) { pairing.unlock(); pairingHeld = false }
   val live = Channel(link, destination, tls); channel = live
   synchronized(lifecycle) {
    check(link in configured) { "Connection cancelled" }
    checkRoute()
    routes.put(kind, live, pin); ready = true; nextAttempt = 0
    if (kind==LinkKind.LAN) lanError=""
    live.writer = Thread({
     try { while (live.open && !stopped) Protocol.write(output, live.nextMessage()) }
     catch (_: Exception) { runCatching { tls.close() } }
    }, "unity-writer-${kind.name.lowercase()}").apply { start() }
    connectedStatus()
   }
   main.post {
    if (live.open && !stopped && routes.contains(live)) {
     runCatching { service.features.publish() }.onFailure { android.util.Log.w("Unity", "Feature refresh deferred; connection retained") }
    }
   }
   metadata(pin).confirm(tls.peerFingerprint)
   migratingLinks.remove(pin, kind)
   migrateConnection(pin, networkPaths)
   while (!stopped) {
    val message = Protocol.read(input)
    when (message.getString("type")) {
     "auth_request" -> {
      val authId=message.getString("id")
      service.features.authentication.receive(authId, if (message.isNull("challenge")) null else message.getJSONObject("challenge"), live, pin) { signed ->
       live.send(JSONObject().put("type","auth_response").put("id",authId).put("signature",signed))
      }
     }
     "ping" -> live.send(JSONObject().put("type", "pong"), priority = true)
     "pong" -> Unit
     "command" -> {
      val id = message.getString("id"); require(Protocol.validId(id))
      if (message.optString("feature") in listOf("media","sound","samsung_routines","call_control")) {
       val fingerprint=pin+":"+message.getString("feature")+":"+message.getString("action")+":"+message.getJSONObject("data").toString()
       val duplicate=synchronized(mediaCommands) {
        val old=mediaCommands[id]
        if (old!=null) {
         require(old.fingerprint==fingerprint) { "Command replay changed contents" }
         if (message.optString("feature")=="call_control" && service.features.callControl.capability().optString("status")!="available") {
          live.send(JSONObject().put("type","result").put("id",id).put("ok",false).put("data",JSONObject()).put("error","Unity Phone sharing is unavailable or disabled"))
         } else old.response?.let { live.send(it) }
         true
        } else {
         while (mediaCommands.size>=256) { val completed=mediaCommands.entries.firstOrNull { it.value.response!=null } ?: error("Command history full"); mediaCommands.remove(completed.key) }
         mediaCommands[id]=MediaCommand(fingerprint); false
        }
       }
       if (duplicate) continue
      }
      check(commands.size < 256 || commands.containsKey(id)) { "Too many pending commands" }
      val previous = commands.putIfAbsent(id, live)
      require(previous == null || previous === live) { "Command changed transport" }
      val feature = message.optString("feature")
      val owner=streams[feature]
      if (feature in listOf("screen","audio","scrcpy","camera","microphone") && message.optString("action")!="start" && owner!=null) {
       if (owner.link.computer.fingerprint!=pin) { service.result(id,false,error="This stream belongs to another computer"); continue }
      }
      service.dispatch(message)
      if (feature == "files" && message.optString("action") == "abort") commands.remove(id, live)
     }
     "capabilities" -> {
      val caps = message.getJSONArray("capabilities"); require(caps.length() <= 32)
      val knewContinuity = live.capability(Continuity.ID) != null
      val knewInputs = live.capability("camera") != null
      live.capabilities = caps
      // Older peers retain their original capability limit and never receive the new ID.
      if ((!knewContinuity && live.capability(Continuity.ID) != null) || (!knewInputs && live.capability("camera") != null)) live.send(capabilitiesFor(live))
      service.features.continuity.settingsChanged()
      service.features.media.remoteCapabilitiesChanged()
      if (!desktopAvailable("desktop_media")) service.features.desktopMedia.clear()
      if (!desktopAvailable("sound")) service.features.sound.clearDesktop()
      if (live.offers("peripherals")) service.features.peripherals.peerReady()
      service.uiChanged()
     }
     "event" -> {
      if (message.optString("feature") == ConnectionMetadata.FEATURE) {
       runCatching { receiveConnectionSnapshot(live, message.getJSONObject("data"), networkPaths) }
        .onFailure { android.util.Log.w("Unity", "Connection update deferred or rejected on $kind; connection retained") }
       continue
      }
      if (message.optString("feature") == Continuity.ID && live.open && routes.contains(live) && live.offers(Continuity.ID)) {
       message.optJSONObject("data")?.let { service.features.continuity.receive(pin, it) }
      }
      if (message.optString("feature")=="connectivity" && live.open && routes.contains(live) &&
       routes.values().none { it.link.computer.fingerprint == pin && it.connectionInfo }) {
       // Only the authenticated, certificate-pinned computer can supply addresses.
       if (service.getSharedPreferences("settings",0).getBoolean("enable.connectivity",true) &&
        networkPaths.receive(message.getJSONObject("data"))) {
        val lan=routes.values().firstOrNull { it.link==Link(computer,LinkKind.LAN) }
        if (lan == null || routes.kinds(pin).size > 1 && !networkPaths.advertises(lan.endpoint.host, lan.endpoint.port)) {
         retryLink(Link(computer, LinkKind.LAN), invalidate = true)
        }
       }
      }
      // Only laptop-native metadata is accepted. Receiving it is never an action.
      if (message.optString("feature")=="desktop_media") {
       val data=message.getJSONObject("data")
       if (data.optString("kind")!="artwork") desktopMedia[pin]=data
       if (pin==activePin()) service.features.desktopMedia.receive(data)
      }
      if (message.optString("feature")=="sound") {
       desktopSound[pin]=message.getJSONObject("data")
       if (pin==activePin()) service.features.sound.receive(message.getJSONObject("data"))
      }
     }
     "result" -> {
      val id = message.getString("id"); require(Protocol.validId(id))
      val pending = replies[id]
      if (pending != null && pending.channel === live && replies.remove(id, pending)) {
       if (pending.feature=="sound" && message.optBoolean("ok")) message.optJSONObject("data")?.optJSONObject("sound")?.let {
        desktopSound[pin]=it; if (pin==activePin()) service.features.sound.receive(it)
       }
       main.post { pending.callback(message.getBoolean("ok"), message.optJSONObject("data"), message.optString("error").take(512)) }
      }
     }
     else -> error("Unexpected protocol message")
    }
   }
  } catch (e: Exception) {
   failure = (e.message ?: "Connection lost").take(180)
   if (channel?.open == true && !stopped) android.util.Log.i("Unity", "$kind connection ended: $failure")
   if (kind==LinkKind.LAN && !stopped && pin==activePin()) lanError = if (e is java.net.ConnectException || e is java.net.SocketTimeoutException)
    "Cannot reach the computer. Check Wi-Fi sign-in, its current address and firewall. Bluetooth can stay connected."
    else failure
  }
  finally {
   if (kind==LinkKind.LAN) openingLanEndpoints.remove(link)
   if (pairingHeld) pairing.unlock()
   synchronized(lifecycle) {
    channel?.let { lost ->
     service.features.authentication.disconnected(lost)
     routes.remove(kind, lost); lost.close(); failReplies(lost)
     commands.entries.toList().forEach { (id, origin) -> if (origin === lost && commands.remove(id, origin)) {
      synchronized(mediaCommands) { mediaCommands[id]?.let { if (it.response==null) it.response=JSONObject().put("type","result").put("id",id).put("ok",false).put("data",JSONObject()).put("error","Original command connection lost; action may have occurred") } }
      service.features.files.abort(id)
     } }
     streams.entries.toList().forEach { (feature, origin) -> if (origin === lost && streams.remove(feature, origin)) {
      when (feature) { "camera" -> service.features.camera.stop(); "microphone" -> service.features.microphone.stop(); "audio" -> service.features.audio.stop(); "scrcpy" -> service.features.scrcpy.stop(); else -> service.features.screen.stop() }
     } }
    }
    runCatching { opening.remove(link)?.close() }
    ready = routes.values().isNotEmpty()
    if (routes.values().none { it.link.computer.fingerprint==pin }) {
     desktopMedia.remove(pin); desktopSound.remove(pin)
     if (pin==activePin()) { service.features.desktopMedia.clear(); service.features.sound.clearDesktop() }
     service.features.continuity.settingsChanged()
    }
    if (!stopped && !waitingForPair) {
     if (ready) connectedStatus() else {
      if (channel != null) service.features.disconnected()
      service.status(failure, ConnectionPhase.RECONNECTING)
     }
     service.uiChanged()
    }
   }
   synchronized(lifecycle) {
    running.remove(link)
    val immediate = retryImmediately.remove(link)
    val delay = if (immediate) 0L else (1L shl nextAttempt.coerceAtMost(6)) * 1000 + (0..500).random()
    schedule(link, if (immediate) 0 else nextAttempt, delay)
   }
  }
 }
}
