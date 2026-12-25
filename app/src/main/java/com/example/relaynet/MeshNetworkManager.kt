package com.example.relaynet

import android.content.Context
import android.util.Base64
import com.example.relaynet.data.CryptoEngine
import com.example.relaynet.data.AuthenticatedPayload
import com.example.relaynet.data.Message
import com.example.relaynet.data.RelayNetDatabase
import com.example.relaynet.mesh.TopologyController
import com.example.relaynet.mesh.TopologyStats
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class MeshNetworkManager(
    private val context: Context,
    private val myDeviceId: String,
    @Volatile private var onMessageReceivedCallback: (MessageEnvelope) -> Unit
) {

    fun updateMessageReceivedCallback(callback: (MessageEnvelope) -> Unit) {
        onMessageReceivedCallback = callback
    }

    private val connectionsClient = Nearby.getConnectionsClient(context)
    private val SERVICE_ID = "com.example.relaynet.MESH_SERVICE"
    private val STRATEGY = Strategy.P2P_CLUSTER

    val connectedPeers: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val peerDisplayNames = ConcurrentHashMap<String, String>()
    val endpointToDeviceId = ConcurrentHashMap<String, String>()
    val deviceIdToEndpoint = ConcurrentHashMap<String, String>()
    // Bounded atomic duplicate suppression; Room provides durable message deduplication.
    private val seenMessageIds = object : LinkedHashMap<String, Unit>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean = size > 20_000
    }
    private fun markSeen(id: String): Boolean = synchronized(seenMessageIds) {
        seenMessageIds.put(id, Unit) == null
    }
    private val pendingConnectingEndpoints = ConcurrentHashMap<String, Long>()
    private val lastSeenFromEndpoint = ConcurrentHashMap<String, Long>()

    // Multi-Hop Remote Peers (Discovered via Gossip Announcement through Intermediate Relays)
    val remotePeerNames = ConcurrentHashMap<String, String>()
    val remotePeerNextHopEndpoint = ConcurrentHashMap<String, String>()

    // Standby pool for Topology Control: discovered nearby endpoints parked when active K=4 cap is full
    private val standbyCandidates = ConcurrentHashMap<String, String>()

    var onPeersMapChangedCallback: ((Map<String, String>) -> Unit)? = null
    var onRawPacketReceivedCallback: ((rawData: String, fromEndpoint: String) -> Boolean)? = null
    var onTopologyStatsChangedCallback: ((TopologyStats) -> Unit)? = null

    fun getTopologyStats(): TopologyStats {
        val directCount = connectedPeers.size
        val activeMap = getActivePeersMap()
        val relayedCount = maxOf(0, activeMap.size - directCount)
        val densityMode = TopologyController.classifyDensity(directCount, activeMap.size)
        val baseTtl = TopologyController.computeAdaptiveTtl(
            payload = "",
            isDirected = false,
            directPeers = directCount,
            totalKnownPeers = activeMap.size
        )
        return TopologyStats(
            directNeighborCount = directCount,
            maxNeighborCap = TopologyController.MAX_DIRECT_NEIGHBORS,
            relayedNeighborCount = relayedCount,
            standbyCandidatesCount = standbyCandidates.size,
            activeBaseTtl = baseTtl,
            mode = densityMode
        )
    }

    fun sendRawPacket(dataStr: String) {
        sendToAllPeers(dataStr, null)
    }

    fun getActivePeersMap(): Map<String, String> {
        val result = mutableMapOf<String, String>()
        // 1. Direct 1-hop physical neighbors
        for (endpoint in connectedPeers) {
            val devId = endpointToDeviceId[endpoint] ?: endpoint
            val name = peerDisplayNames[devId] ?: peerDisplayNames[endpoint] ?: devId
            result[devId] = name
        }
        // 2. Multi-hop remote peers reachable through relays (only if not already a direct peer)
        for ((remoteDevId, remoteName) in remotePeerNames) {
            if (!result.containsKey(remoteDevId) && remoteDevId != myDeviceId) {
                result[remoteDevId] = remoteName
            }
        }
        return result
    }

    fun getMyPhoneOrId(): String {
        val prefs = context.getSharedPreferences("relaynet_user_prefs", Context.MODE_PRIVATE)
        val savedPhone = prefs.getString("user_phone", "") ?: ""
        return if (savedPhone.isNotEmpty()) savedPhone.replace("|", " ").take(64) else "Device_$myDeviceId"
    }

    private fun notifyPeersChanged() {
        val map = getActivePeersMap()
        onPeersMapChangedCallback?.invoke(map)
        onPeersChangedCallback?.invoke(map.keys.toSet())
        onTopologyStatsChangedCallback?.invoke(getTopologyStats())
    }

    private val cryptoEngine = CryptoEngine(context)
    private val messageDao = RelayNetDatabase.getDatabase(context).messageDao()

    // Dedicated background scope for all DB + relay operations
    private val meshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var isMeshStarted = false
    @Volatile private var isCyclingRadio = false
    @Volatile private var lastRadioCycleAt = 0L
    private var watchdogJob: kotlinx.coroutines.Job? = null

    private fun startWatchdogJob() {
        if (watchdogJob?.isActive == true) return
        watchdogJob = meshScope.launch {
            while (isMeshStarted) {
                kotlinx.coroutines.delay(8_000L)
                if (!isMeshStarted) break
                try {
                    val now = System.currentTimeMillis()

                    // 1. Expire hung outbound/inbound connection attempts (>10s) so rediscovery isn't blocked
                    val expiredPending = pendingConnectingEndpoints.entries
                        .filter { now - it.value > 10_000L }
                        .map { it.key }
                    for (ep in expiredPending) {
                        pendingConnectingEndpoints.remove(ep)
                        try {
                            connectionsClient.disconnectFromEndpoint(ep)
                        } catch (_: Exception) {}
                        android.util.Log.w("RelayNet", "Watchdog: Expired hung pending handshake for $ep")
                    }

                    // 2. Heartbeat PING & stale ghost-peer eviction (>24s without PONG/traffic)
                    val myPubKey = cryptoEngine.getMyPublicKeyBase64()
                    val pingPayload = Payload.fromBytes("PING|$myDeviceId".toByteArray())
                    var evictedAny = false
                    for (ep in connectedPeers.toList()) {
                        val lastSeen = lastSeenFromEndpoint[ep] ?: now
                        if (now - lastSeen > 24_000L) {
                            android.util.Log.w("RelayNet", "Watchdog: Evicting silent ghost peer $ep")
                            cleanupDeadEndpoint(ep, disconnectFromNearby = true)
                            evictedAny = true
                            continue
                        }
                        try {
                            connectionsClient.sendPayload(ep, pingPayload)
                                .addOnFailureListener { e ->
                                    android.util.Log.w("RelayNet", "Watchdog async ping failed for $ep: ${e.message}")
                                    cleanupDeadEndpoint(ep, disconnectFromNearby = true)
                                    promoteStandbyCandidateIfNeeded()
                                    cycleDiscoveryAndAdvertising()
                                }
                            // If socket is open but peer's deviceId/name wasn't learned yet, re-send KEY_EXCHANGE
                            if (endpointToDeviceId[ep]?.let { cryptoEngine.getPeerPublicKey(it).isEmpty() } != false) {
                                sendToPeer("KEY_EXCHANGE|$myDeviceId|${getMyPhoneOrId()}|$myPubKey", ep)
                            }
                        } catch (e: Exception) {
                            android.util.Log.w("RelayNet", "Watchdog: Ping failed for $ep: ${e.message}")
                            cleanupDeadEndpoint(ep, disconnectFromNearby = true)
                            evictedAny = true
                        }
                    }

                    if (evictedAny) {
                        promoteStandbyCandidateIfNeeded()
                        cycleDiscoveryAndAdvertising()
                    } else if (connectedPeers.isEmpty() && pendingConnectingEndpoints.isEmpty() && now - lastRadioCycleAt > 16_000L) {
                        // 3. Auto-heal BLE/Wi-Fi Direct radios when stuck at 0 peers
                        android.util.Log.d("RelayNet", "Watchdog: 0 peers idle, soft-cycling discovery & advertising")
                        cycleDiscoveryAndAdvertising()
                    }
                } catch (e: Exception) {
                    android.util.Log.e("RelayNet", "Watchdog loop error: ${e.message}")
                }
            }
        }
    }

    private fun cycleDiscoveryAndAdvertising() {
        if (!isMeshStarted || isCyclingRadio) return
        meshScope.launch {
            if (isCyclingRadio) return@launch
            isCyclingRadio = true
            try {
                lastRadioCycleAt = System.currentTimeMillis()
                connectionsClient.stopDiscovery()
                connectionsClient.stopAdvertising()
                kotlinx.coroutines.delay(500)
                if (isMeshStarted) {
                    startAdvertising()
                    startDiscovery()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                isCyclingRadio = false
            }
        }
    }

    private fun cleanupDeadEndpoint(endpointId: String, disconnectFromNearby: Boolean = false) {
        pendingConnectingEndpoints.remove(endpointId)
        lastSeenFromEndpoint.remove(endpointId)
        standbyCandidates.remove(endpointId)
        val wasConnected = connectedPeers.remove(endpointId)
        val devId = endpointToDeviceId.remove(endpointId)
        if (devId != null) {
            deviceIdToEndpoint.remove(devId, endpointId)
            if (deviceIdToEndpoint[devId] == null) {
                peerDisplayNames.remove(devId)
            }
            if (wasConnected) {
                sendToAllPeers("PEER_LOST|$devId", endpointId)
            }
        }
        peerDisplayNames.remove(endpointId)

        val remoteToRemove = remotePeerNextHopEndpoint.filter { it.value == endpointId }.keys.toList()
        for (rId in remoteToRemove) {
            remotePeerNextHopEndpoint.remove(rId)
            remotePeerNames.remove(rId)
            sendToAllPeers("PEER_LOST|$rId", endpointId)
        }

        if (disconnectFromNearby) {
            try {
                connectionsClient.disconnectFromEndpoint(endpointId)
            } catch (_: Exception) {}
        }
        notifyPeersChanged()
    }

    // --- Core Network Operations ---
    fun startMesh() {
        if (isMeshStarted) return
        isMeshStarted = true
        lastRadioCycleAt = System.currentTimeMillis()
        startAdvertising()
        startDiscovery()
        startWatchdogJob()
    }

    fun stopMesh() {
        isMeshStarted = false
        watchdogJob?.cancel()
        watchdogJob = null
        connectionsClient.stopAdvertising()
        connectionsClient.stopDiscovery()
        connectionsClient.stopAllEndpoints()
        connectedPeers.clear()
        peerDisplayNames.clear()
        endpointToDeviceId.clear()
        deviceIdToEndpoint.clear()
        pendingConnectingEndpoints.clear()
        lastSeenFromEndpoint.clear()
        remotePeerNames.clear()
        remotePeerNextHopEndpoint.clear()
        standbyCandidates.clear()
        notifyPeersChanged()
    }

    // Call this from onResume() - cycles both discovery & advertising without dropping live connections
    fun restartMesh() {
        if (!isMeshStarted) {
            startMesh()
        } else {
            cycleDiscoveryAndAdvertising()
        }
    }

    // Manual Full Refresh - Cleans stale ghost peers, pings live connections, re-announces mesh topology
    fun fullMeshRefresh() {
        meshScope.launch {
            try {
                android.util.Log.d("RelayNet", "fullMeshRefresh triggered")
                // 1. Clear stale discovery/pending state while keeping live connections to probe
                remotePeerNames.clear()
                remotePeerNextHopEndpoint.clear()
                pendingConnectingEndpoints.clear()
                standbyCandidates.clear()

                // 2. Active ping probe to test which direct physical links are actually alive
                val deadEndpoints = mutableListOf<String>()
                val testPingPayload = Payload.fromBytes("PING|$myDeviceId".toByteArray())
                for (endpoint in connectedPeers.toList()) {
                    try {
                        connectionsClient.sendPayload(endpoint, testPingPayload)
                            .addOnFailureListener {
                                cleanupDeadEndpoint(endpoint, disconnectFromNearby = true)
                                promoteStandbyCandidateIfNeeded()
                            }
                    } catch (e: Exception) {
                        deadEndpoints.add(endpoint)
                    }
                }
                for (dead in deadEndpoints) {
                    cleanupDeadEndpoint(dead, disconnectFromNearby = true)
                }

                // 3. Cycle Google Nearby discovery & advertising cleanly with small delay
                isMeshStarted = true
                startWatchdogJob()
                lastRadioCycleAt = System.currentTimeMillis()
                connectionsClient.stopDiscovery()
                connectionsClient.stopAdvertising()
                kotlinx.coroutines.delay(500)
                startAdvertising()
                startDiscovery()

                // 4. Re-exchange keys with all surviving active direct peers
                val myPubKey = cryptoEngine.getMyPublicKeyBase64()
                val handshakeMsg = "KEY_EXCHANGE|$myDeviceId|${getMyPhoneOrId()}|$myPubKey"
                for (endpoint in connectedPeers.toList()) {
                    sendToPeer(handshakeMsg, endpoint)
                }

                notifyPeersChanged()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun startAdvertising() {
        val options = AdvertisingOptions.Builder().setStrategy(STRATEGY).build()
        val advertiseName = "${getMyPhoneOrId()}|$myDeviceId"
        connectionsClient.startAdvertising(advertiseName, SERVICE_ID, connectionLifecycleCallback, options)
            .addOnSuccessListener {
                android.util.Log.d("RelayNet", "Advertising started as $advertiseName")
            }
            .addOnFailureListener { e ->
                android.util.Log.e("RelayNet", "Advertising failed: ${e.message}")
                if (e.message?.contains("8001") != true) {
                    meshScope.launch {
                        kotlinx.coroutines.delay(1500)
                        if (isMeshStarted) startAdvertising()
                    }
                }
            }
    }

    private fun startDiscovery() {
        val options = DiscoveryOptions.Builder().setStrategy(STRATEGY).build()
        connectionsClient.startDiscovery(SERVICE_ID, endpointDiscoveryCallback, options)
            .addOnSuccessListener {
                android.util.Log.d("RelayNet", "Discovery started")
            }
            .addOnFailureListener { e ->
                android.util.Log.e("RelayNet", "Discovery failed: ${e.message}")
                if (e.message?.contains("8002") != true) {
                    meshScope.launch {
                        kotlinx.coroutines.delay(1500)
                        if (isMeshStarted) startDiscovery()
                    }
                }
            }
    }

    // A successful Nearby Task means link submission, never final recipient delivery.
    fun broadcastNewMessage(
        text: String,
        myName: String,
        recipientId: String = "",
        recipientName: String = "",
        explicitMessageId: String? = null
    ) {
        meshScope.launch {
            val messageId = explicitMessageId ?: UUID.randomUUID().toString()
            val transient = isTransient(text)
            var ttl = TopologyController.DEFAULT_TTL
            fun status(value: String) {
                if (!transient) messageDao.updateOutgoingStatus(messageId, value, ttl)
            }
            try {
                ttl = TopologyController.computeAdaptiveTtl(text, recipientId.isNotBlank(),
                    connectedPeers.size, getActivePeersMap().size)
                val frame = MeshWire(messageId, myDeviceId, myName, text,
                    System.currentTimeMillis(), ttl, recipientId, recipientName, ttl, transient)
                val payload = if (recipientId.isEmpty()) text else {
                    cryptoEngine.encryptForPeer(text, recipientId, frame.associatedData())
                        ?: run { status("KEY_REQUIRED"); return@launch }
                }
                val raw = frame.copy(payload = payload).encode()
                val bytes = raw.toByteArray(Charsets.UTF_8)
                if (bytes.size > MeshWire.MAX_WIRE_BYTES) {
                    status("TOO_LARGE")
                    return@launch
                }
                val endpoints = connectedPeers.toList()
                if (!isMeshStarted || endpoints.isEmpty()) {
                    status("NOT_SENT")
                    return@launch
                }
                markSeen(messageId)
                val remaining = java.util.concurrent.atomic.AtomicInteger(endpoints.size)
                val submitted = java.util.concurrent.atomic.AtomicBoolean(false)
                fun failed() {
                    if (remaining.decrementAndGet() == 0 && !submitted.get()) {
                        meshScope.launch { status("NOT_SENT") }
                    }
                }
                for (endpoint in endpoints) {
                    try {
                        connectionsClient.sendPayload(endpoint, Payload.fromBytes(bytes))
                            .addOnSuccessListener {
                                if (submitted.compareAndSet(false, true)) {
                                    meshScope.launch { status("SUBMITTED") }
                                }
                                remaining.decrementAndGet()
                            }
                            .addOnFailureListener { failed() }
                    } catch (_: Exception) {
                        failed()
                    }
                }
            } catch (e: Exception) {
                status("NOT_SENT")
                android.util.Log.e("RelayNet", "Message submission failed", e)
            }
        }
    }

    private fun isTransient(payload: String): Boolean =
        payload.startsWith("📞") || payload.startsWith("🎤 PTT_DIRECT_VOICE:") ||
            payload.startsWith("🎤 STREAM_") || payload.startsWith("🎤 PTT_STREAM")

    private fun handleIncomingRawData(rawData: String, cameFromEndpoint: String) {
        meshScope.launch {
            try {
                if (!isMeshStarted || !connectedPeers.contains(cameFromEndpoint)) return@launch
                if (rawData.toByteArray(Charsets.UTF_8).size > MeshWire.MAX_WIRE_BYTES) return@launch
                val parts = rawData.split("|")
                if (parts.isEmpty()) return@launch

                val type = parts[0]

                // NEW: Intercept automated benchmark telemetry packets (TEST_PING / TEST_ECHO)
                if (type == "TEST_PING" || type == "TEST_ECHO") {
                    onRawPacketReceivedCallback?.invoke(rawData, cameFromEndpoint)
                    return@launch
                }

                // 1. Peer Key Exchange Handshake
                if (type == "KEY_EXCHANGE") {
                    if (parts.size < 4) return@launch
                    val peerId = parts[1]
                    val peerName = parts[2]
                    val peerPublicKey = parts[3]

                    val expectedId = endpointToDeviceId[cameFromEndpoint]
                    if ((expectedId != null && expectedId != peerId) ||
                        !cryptoEngine.savePeerPublicKey(peerId, peerPublicKey)) {
                        cleanupDeadEndpoint(cameFromEndpoint, disconnectFromNearby = true)
                        return@launch
                    }
                    endpointToDeviceId[cameFromEndpoint] = peerId
                    deviceIdToEndpoint[peerId] = cameFromEndpoint

                    if (peerName.isNotEmpty()) {
                        peerDisplayNames[cameFromEndpoint] = peerName
                        peerDisplayNames[peerId] = peerName
                    }
                    remotePeerNames.remove(peerId)
                    remotePeerNextHopEndpoint.remove(peerId)
                    notifyPeersChanged()

                    // Symmetrical response: Ensure the sender also has my public key & registration!
                    val myPubKey = cryptoEngine.getMyPublicKeyBase64()
                    sendToPeer("KEY_EXCHANGE_ACK|$myDeviceId|${getMyPhoneOrId()}|$myPubKey", cameFromEndpoint)

                    // Multi-hop Gossip Announcement with Adaptive Control-Plane TTL:
                    val announceTtl = TopologyController.computeAnnounceTtl(
                        directPeers = connectedPeers.size,
                        totalKnownPeers = getActivePeersMap().size
                    )

                    // A. Announce this newly joined direct peer to all other connected peers
                    val announceMsg = "PEER_ANNOUNCE|$peerId|$peerName|$peerPublicKey|1|$announceTtl"
                    sendToAllPeers(announceMsg, cameFromEndpoint)

                    // B. Announce all other already connected direct peers to this newly joined peer
                    for (endpoint in connectedPeers) {
                        if (endpoint != cameFromEndpoint) {
                            val otherDevId = endpointToDeviceId[endpoint] ?: endpoint
                            val otherName = peerDisplayNames[otherDevId] ?: peerDisplayNames[endpoint] ?: otherDevId
                            val otherPubKey = cryptoEngine.getPeerPublicKey(otherDevId).ifEmpty { cryptoEngine.getPeerPublicKey(endpoint) }
                            if (otherPubKey.isNotEmpty()) {
                                val existingAnnounceMsg = "PEER_ANNOUNCE|$otherDevId|$otherName|$otherPubKey|1|$announceTtl"
                                sendToPeer(existingAnnounceMsg, cameFromEndpoint)
                            }
                        }
                    }

                    // C. Announce any multi-hop remote peers I already know to this newly joined peer
                    for ((rId, rName) in remotePeerNames) {
                        val rPubKey = cryptoEngine.getPeerPublicKey(rId)
                        if (rPubKey.isNotEmpty() && rId != peerId) {
                            val cleanName = rName.substringBefore(" (via")
                            val rAnnounceMsg = "PEER_ANNOUNCE|$rId|$cleanName|$rPubKey|2|1"
                            sendToPeer(rAnnounceMsg, cameFromEndpoint)
                        }
                    }

                    // Newly joined peer connects cleanly (no past chat flooding)
                    return@launch
                }

                // 1a. Symmetrical Key Exchange ACK Received
                if (type == "KEY_EXCHANGE_ACK") {
                    if (parts.size < 4) return@launch
                    val peerId = parts[1]
                    val peerName = parts[2]
                    val peerPublicKey = parts[3]

                    val expectedId = endpointToDeviceId[cameFromEndpoint]
                    if ((expectedId != null && expectedId != peerId) ||
                        !cryptoEngine.savePeerPublicKey(peerId, peerPublicKey)) {
                        cleanupDeadEndpoint(cameFromEndpoint, disconnectFromNearby = true)
                        return@launch
                    }
                    endpointToDeviceId[cameFromEndpoint] = peerId
                    deviceIdToEndpoint[peerId] = cameFromEndpoint

                    if (peerName.isNotEmpty()) {
                        peerDisplayNames[cameFromEndpoint] = peerName
                        peerDisplayNames[peerId] = peerName
                    }
                    remotePeerNames.remove(peerId)
                    remotePeerNextHopEndpoint.remove(peerId)
                    notifyPeersChanged()
                    return@launch
                }

                // Heartbeat Ping/Pong
                if (type == "PING") {
                    connectedPeers.add(cameFromEndpoint)
                    sendToPeer("PONG|$myDeviceId", cameFromEndpoint)
                    return@launch
                }

                if (type == "PONG") {
                    connectedPeers.add(cameFromEndpoint)
                    return@launch
                }

                // Disconnect propagation: Remove ghost peers dynamically across hops
                if (type == "PEER_LOST") {
                    if (parts.size < 2) return@launch
                    val lostDevId = parts[1]
                    val removed = (remotePeerNames.remove(lostDevId) != null)
                    remotePeerNextHopEndpoint.remove(lostDevId)
                    if (removed) {
                        notifyPeersChanged()
                        sendToAllPeers("PEER_LOST|$lostDevId", cameFromEndpoint)
                    }
                    return@launch
                }

                // 1b. Multi-Hop Peer Gossip Announcement
                if (type == "PEER_ANNOUNCE") {
                    if (parts.size < 6) return@launch
                    val remoteDevId = parts[1]
                    val remoteName = parts[2]
                    val remotePubKey = parts[3]
                    val hopDistance = parts[4].toIntOrNull() ?: 1
                    val ttl = parts[5].toIntOrNull() ?: 1

                    // Ignore if announcing self, or if already a direct physical peer
                    if (remoteDevId == myDeviceId || endpointToDeviceId.values.contains(remoteDevId)) {
                        return@launch
                    }

                    // Save public key for E2EE encryption
                    if (ttl !in 1..3 || hopDistance !in 1..5 ||
                        !cryptoEngine.savePeerPublicKey(remoteDevId, remotePubKey)) return@launch

                    // Track remote peer name and next-hop endpoint
                    val label = if (remoteName.contains("via Relay")) remoteName else "$remoteName (via Relay)"
                    remotePeerNames[remoteDevId] = label
                    remotePeerNextHopEndpoint[remoteDevId] = cameFromEndpoint
                    notifyPeersChanged()

                    // Forward announcement to other peers if TTL allows
                    if (ttl > 1) {
                        val nextTtl = ttl - 1
                        val nextHop = hopDistance + 1
                        val forwardedAnnounce = "PEER_ANNOUNCE|$remoteDevId|$remoteName|$remotePubKey|$nextHop|$nextTtl"
                        sendToAllPeers(forwardedAnnounce, cameFromEndpoint)
                    }
                    return@launch
                }

                // Unsafe legacy sync exported plaintext private messages and local audio paths.
                // Do not accept those frames; a separate ciphertext-only DTN spool is planned.
                if (type.startsWith("SYNC_")) return@launch

                val frame = MeshWire.decode(rawData) ?: return@launch
                if (frame.senderId == myDeviceId) return@launch
                val directed = frame.recipientId.isNotEmpty()
                val forMe = !directed || frame.recipientId == myDeviceId
                // Never accept unencrypted directed messages; never decrypt traffic for a different ID.
                if (directed && !frame.payload.startsWith(AuthenticatedPayload.PREFIX)) return@launch
                if (!directed && (frame.payload.startsWith(AuthenticatedPayload.PREFIX) ||
                        frame.payload.startsWith("ENC:CTR:"))) return@launch
                val plaintext = if (directed && forMe) {
                    cryptoEngine.decryptMessage(frame.payload, frame.associatedData()) ?: return@launch
                } else frame.payload
                if (directed && forMe && isTransient(plaintext) != frame.transient) return@launch
                if (!directed && isTransient(plaintext) != frame.transient) return@launch
                if (!markSeen(frame.messageId)) return@launch
                if (!frame.transient && messageDao.existsById(frame.messageId)) return@launch

                var storedPayload = plaintext
                if (forMe && plaintext.startsWith("🎤 VOICE:")) {
                    val voiceParts = plaintext.split(":", limit = 3)
                    if (voiceParts.size != 3) return@launch
                    // Only accept bytes from the wire, not a sender's arbitrary local filesystem path.
                    try {
                        val audioDir = java.io.File(context.filesDir, "audio_notes").apply { mkdirs() }
                        val file = java.io.File(audioDir, "rx_${frame.messageId}.amr")
                        file.writeBytes(Base64.decode(voiceParts[2], Base64.NO_WRAP))
                        storedPayload = "🎤 VOICE:${voiceParts[1]}:${file.absolutePath}"
                    } catch (_: Exception) {
                        return@launch
                    }
                }
                if (!frame.transient) {
                    messageDao.insert(Message(
                        messageId = frame.messageId, senderId = frame.senderId, senderName = frame.senderName,
                        originTimestamp = frame.timestamp, payload = storedPayload,
                        hopCount = frame.initialTtl - frame.ttl + 1, ttl = frame.ttl,
                        isMine = false, isBroadcast = !directed,
                        deliveryStatus = if (forMe) "DELIVERED" else "RELAYED",
                        recipientId = frame.recipientId, recipientName = frame.recipientName
                    ))
                }
                // Real-time audio remains single-hop; persistent frames can be forwarded across multiple links.
                if (!frame.transient && frame.ttl > 1 && !(directed && forMe)) {
                    sendToAllPeers(frame.copy(ttl = frame.ttl - 1).encode(), cameFromEndpoint)
                }
                if (forMe) {
                    onMessageReceivedCallback(MessageEnvelope(
                        messageId = frame.messageId, senderId = frame.senderId, senderName = frame.senderName,
                        payload = storedPayload, timestamp = frame.timestamp, ttl = frame.ttl,
                        recipientId = frame.recipientId, isE2EE = directed, initialTtl = frame.initialTtl
                    ))
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun sendPayloadSafe(endpoint: String, payload: Payload): Boolean {
        return try {
            connectionsClient.sendPayload(endpoint, payload)
                .addOnFailureListener { e ->
                    if (e !is IllegalArgumentException) {
                        android.util.Log.w("RelayNet", "Async sendPayload failed for $endpoint: ${e.message}")
                        cleanupDeadEndpoint(endpoint, disconnectFromNearby = true)
                        promoteStandbyCandidateIfNeeded()
                    }
                }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            if (e !is IllegalArgumentException) {
                cleanupDeadEndpoint(endpoint, disconnectFromNearby = true)
                promoteStandbyCandidateIfNeeded()
            }
            false
        }
    }

    private fun sendToAllPeers(dataStr: String, excludeEndpoint: String?) {
        val bytes = dataStr.toByteArray(Charsets.UTF_8)
        if (bytes.size > MeshWire.MAX_WIRE_BYTES) return
        val excludeDevId = excludeEndpoint?.let { endpointToDeviceId[it] }
        for (peerEndpoint in connectedPeers.toList()) {
            if (peerEndpoint != excludeEndpoint && (excludeDevId == null || endpointToDeviceId[peerEndpoint] != excludeDevId)) {
                sendPayloadSafe(peerEndpoint, Payload.fromBytes(bytes))
            }
        }
    }

    private fun sendToPeer(dataStr: String, peerIdOrEndpoint: String) {
        val endpoint = deviceIdToEndpoint[peerIdOrEndpoint] ?: peerIdOrEndpoint
        val payload = Payload.fromBytes(dataStr.toByteArray())
        sendPayloadSafe(endpoint, payload)
    }

    // --- Google Nearby Callbacks Boilerplate ---
    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            lastSeenFromEndpoint[endpointId] = System.currentTimeMillis()
            if (payload.type == Payload.Type.BYTES) {
                val rawData = String(payload.asBytes()!!)
                handleIncomingRawData(rawData, endpointId)
            }
        }
        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {}
    }

    var onPeersChangedCallback: ((Set<String>) -> Unit)? = null

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            if (!isMeshStarted) { connectionsClient.rejectConnection(endpointId); return }
            android.util.Log.d("RelayNet", "Connection initiated with $endpointId (${info.endpointName})")
            val peerParts = info.endpointName.split("|")
            val peerName = peerParts.getOrNull(0) ?: info.endpointName
            val peerDeviceId = if (peerParts.size > 1) peerParts[1] else ""

            // Evict stale ghost socket if the same device reappeared on a new Nearby endpointId
            val existingEp = if (peerDeviceId.isNotEmpty()) deviceIdToEndpoint[peerDeviceId] else null
            if (existingEp != null && existingEp != endpointId && connectedPeers.contains(existingEp)) {
                android.util.Log.w("RelayNet", "Inbound $peerDeviceId on new endpoint $endpointId; evicting stale $existingEp")
                cleanupDeadEndpoint(existingEp, disconnectFromNearby = true)
            }

            // Topology Control hard cap: Protect Wi-Fi Direct Group Owner from >5 sockets in dense crowds
            if (!TopologyController.canAcceptInboundConnection(
                    connectedPeers.size + pendingConnectingEndpoints.keys.count { it != endpointId })) {
                android.util.Log.w(
                    "RelayNet",
                    "Topology Control: Rejecting inbound $endpointId (active=${connectedPeers.size} >= hardCap=${TopologyController.MAX_HARD_NEIGHBORS})"
                )
                if (peerDeviceId.isNotEmpty() && !deviceIdToEndpoint.containsKey(peerDeviceId)) {
                    standbyCandidates[endpointId] = peerDeviceId
                    if (peerName.isNotEmpty()) peerDisplayNames[peerDeviceId] = peerName
                }
                connectionsClient.rejectConnection(endpointId)
                onTopologyStatsChangedCallback?.invoke(getTopologyStats())
                return
            }

            if (peerDeviceId.isNotEmpty()) {
                endpointToDeviceId[endpointId] = peerDeviceId
                deviceIdToEndpoint[peerDeviceId] = endpointId
            }
            if (peerName.isNotEmpty() && peerName != endpointId) {
                peerDisplayNames[endpointId] = peerName
                if (peerDeviceId.isNotEmpty()) {
                    peerDisplayNames[peerDeviceId] = peerName
                }
            }
            pendingConnectingEndpoints[endpointId] = System.currentTimeMillis()
            connectionsClient.acceptConnection(endpointId, payloadCallback)
                .addOnFailureListener { e ->
                    android.util.Log.e("RelayNet", "acceptConnection to $endpointId failed: ${e.message}")
                    pendingConnectingEndpoints.remove(endpointId)
                }
        }
        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            pendingConnectingEndpoints.remove(endpointId)
            if (!isMeshStarted) { connectionsClient.disconnectFromEndpoint(endpointId); return }
            val isSuccess = result.status.isSuccess || result.status.statusCode == ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT
            if (isSuccess) {
                android.util.Log.d("RelayNet", "Connection successful with $endpointId (code: ${result.status.statusCode})")
                standbyCandidates.remove(endpointId)
                connectedPeers.add(endpointId)
                lastSeenFromEndpoint[endpointId] = System.currentTimeMillis()
                notifyPeersChanged()

                // Send key exchange payload instantly with human name/phone
                val myPubKey = cryptoEngine.getMyPublicKeyBase64()
                val handshakeMsg = "KEY_EXCHANGE|$myDeviceId|${getMyPhoneOrId()}|$myPubKey"
                sendToPeer(handshakeMsg, endpointId)

                // Safety retry 1.5s later in case first payload raced with Nearby stream setup
                meshScope.launch {
                    kotlinx.coroutines.delay(1500)
                    if (connectedPeers.contains(endpointId) && endpointToDeviceId[endpointId]?.let { cryptoEngine.getPeerPublicKey(it).isEmpty() } != false) {
                        sendToPeer(handshakeMsg, endpointId)
                    }
                }
            } else {
                android.util.Log.w("RelayNet", "Connection result not success: ${result.status.statusCode} ${result.status.statusMessage}")
                cleanupDeadEndpoint(endpointId, disconnectFromNearby = true)
                // If a connection failed (collision or radio busy), recover by soft-cycling discovery & advertising after 1.5s
                meshScope.launch {
                    kotlinx.coroutines.delay(1500)
                    if (isMeshStarted) cycleDiscoveryAndAdvertising()
                }
            }
        }
        override fun onDisconnected(endpointId: String) {
            if (!isMeshStarted) return
            android.util.Log.d("RelayNet", "Peer disconnected: $endpointId")
            cleanupDeadEndpoint(endpointId, disconnectFromNearby = false)

            // Self-healing Topology Control: promote a standby candidate if degree dropped below K
            promoteStandbyCandidateIfNeeded()

            // Refresh discovery & advertising so that the peer (or new peers) reconnect quickly
            if (isMeshStarted) cycleDiscoveryAndAdvertising()
        }
    }

    /**
     * Self-healing backfill: When an active peer drops and degree < K, promote a parked standby candidate.
     */
    private fun promoteStandbyCandidateIfNeeded() {
        if (!isMeshStarted || !TopologyController.canInitiateOutboundConnection(connectedPeers.size, pendingConnectingEndpoints.size)) {
            return
        }
        val iterator = standbyCandidates.entries.iterator()
        while (iterator.hasNext()) {
            val (candEndpoint, candDevId) = iterator.next()
            iterator.remove()
            val alreadyConnectedToDev = candDevId.isNotEmpty() &&
                deviceIdToEndpoint[candDevId]?.let { connectedPeers.contains(it) } == true
            if (!connectedPeers.contains(candEndpoint) && !alreadyConnectedToDev) {
                android.util.Log.d("RelayNet", "Topology Control: Promoting standby candidate $candEndpoint ($candDevId)")
                if (candDevId.isNotEmpty()) {
                    endpointToDeviceId[candEndpoint] = candDevId
                    deviceIdToEndpoint[candDevId] = candEndpoint
                }
                requestConnectionSafe(candEndpoint)
                onTopologyStatsChangedCallback?.invoke(getTopologyStats())
                break
            }
        }
    }

    private fun requestConnectionSafe(endpointId: String) {
        if (!isMeshStarted || connectedPeers.contains(endpointId) || pendingConnectingEndpoints.containsKey(endpointId)) return
        if (!TopologyController.canInitiateOutboundConnection(connectedPeers.size, pendingConnectingEndpoints.size)) {
            return
        }
        pendingConnectingEndpoints[endpointId] = System.currentTimeMillis()
        val myEndpointName = "${getMyPhoneOrId()}|$myDeviceId"
        connectionsClient.requestConnection(myEndpointName, endpointId, connectionLifecycleCallback)
            .addOnFailureListener { e ->
                android.util.Log.e("RelayNet", "requestConnection to $endpointId failed: ${e.message}")
                pendingConnectingEndpoints.remove(endpointId)
            }
    }

    private val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (!isMeshStarted) return
            android.util.Log.d("RelayNet", "Endpoint discovered: $endpointId (${info.endpointName})")
            val peerParts = info.endpointName.split("|")
            val peerName = peerParts.getOrNull(0) ?: info.endpointName
            val peerDeviceId = if (peerParts.size > 1) peerParts[1] else ""

            // 0. If this same deviceId was connected on an OLD Nearby endpointId, the remote app restarted:
            // evict the stale ghost socket immediately so we can connect on the fresh endpointId!
            val existingEp = if (peerDeviceId.isNotEmpty()) deviceIdToEndpoint[peerDeviceId] else null
            if (existingEp != null && existingEp != endpointId) {
                if (connectedPeers.contains(existingEp)) {
                    android.util.Log.w("RelayNet", "Peer $peerDeviceId rediscovered on new endpoint $endpointId; evicting ghost $existingEp")
                    cleanupDeadEndpoint(existingEp, disconnectFromNearby = true)
                } else {
                    pendingConnectingEndpoints.remove(existingEp)
                }
            }

            // 1. If already connected to this exact endpoint, skip
            if (connectedPeers.contains(endpointId)) {
                return
            }

            // 2. If already in-flight connecting (unless expired >10s), skip
            val pendingStarted = pendingConnectingEndpoints[endpointId]
            if (pendingStarted != null) {
                if (System.currentTimeMillis() - pendingStarted < 10_000L) {
                    return
                }
                pendingConnectingEndpoints.remove(endpointId)
            }

            // 3. Topology Control (Max K=4 Active Neighbors): Park extra discovered nodes in standby pool
            if (!TopologyController.canInitiateOutboundConnection(connectedPeers.size, pendingConnectingEndpoints.size)) {
                standbyCandidates[endpointId] = peerDeviceId
                if (peerName.isNotEmpty() && peerDeviceId.isNotEmpty()) {
                    peerDisplayNames.putIfAbsent(peerDeviceId, peerName)
                }
                android.util.Log.d(
                    "RelayNet",
                    "Topology Control: K=${TopologyController.MAX_DIRECT_NEIGHBORS} cap active; parked $endpointId in standby (pool=${standbyCandidates.size})"
                )
                onTopologyStatsChangedCallback?.invoke(getTopologyStats())
                return
            }

            if (peerDeviceId.isNotEmpty()) {
                endpointToDeviceId[endpointId] = peerDeviceId
                deviceIdToEndpoint[peerDeviceId] = endpointId
            }
            if (peerName.isNotEmpty() && peerName != endpointId) {
                peerDisplayNames[endpointId] = peerName
                if (peerDeviceId.isNotEmpty()) {
                    peerDisplayNames[peerDeviceId] = peerName
                }
            }

            // 4. Collision-free deterministic tie-breaker:
            // Node with higher deviceId initiates immediately.
            // Node with lower deviceId waits 400ms to allow simultaneous requests to resolve smoothly.
            if (peerDeviceId.isNotEmpty() && myDeviceId < peerDeviceId) {
                meshScope.launch {
                    kotlinx.coroutines.delay(400)
                    if (!connectedPeers.contains(endpointId) && !pendingConnectingEndpoints.containsKey(endpointId)) {
                        requestConnectionSafe(endpointId)
                    }
                }
            } else {
                requestConnectionSafe(endpointId)
            }
        }

        override fun onEndpointLost(endpointId: String) {
            pendingConnectingEndpoints.remove(endpointId)
            if (standbyCandidates.remove(endpointId) != null) {
                onTopologyStatsChangedCallback?.invoke(getTopologyStats())
            }
        }
    }
}
