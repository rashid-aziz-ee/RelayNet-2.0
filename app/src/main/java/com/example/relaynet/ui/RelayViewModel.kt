package com.example.relaynet.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.relaynet.MessageEnvelope
import com.example.relaynet.data.Message
import com.example.relaynet.data.MessageDao
import com.example.relaynet.data.CryptoEngine
import com.example.relaynet.mesh.MeshBridge
import com.example.relaynet.mesh.TopologyStats
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class PrivateMessageNotice(
    val senderId: String,
    val senderName: String,
    val previewText: String,
    val timestamp: Long = System.currentTimeMillis()
)

class RelayViewModel(
    private val messageDao: MessageDao,
    val myDeviceId: String,
    val myName: String,
    private val cryptoEngine: CryptoEngine? = null,
    private val appContext: android.content.Context? = null,
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO
) : ViewModel(), MeshBridge {

    val messages: StateFlow<List<Message>> = messageDao.getAllMessages()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    private val _connectedPeers = MutableStateFlow<Map<String, String>>(emptyMap())
    val connectedPeers: StateFlow<Map<String, String>> = _connectedPeers.asStateFlow()

    private val _topologyStats = MutableStateFlow(TopologyStats())
    val topologyStats: StateFlow<TopologyStats> = _topologyStats.asStateFlow()

    fun onTopologyStatsChanged(stats: TopologyStats) {
        _topologyStats.value = stats
    }

    // Targeted / Private directed recipient states (for Chat)
    private val _selectedRecipientId = MutableStateFlow("")
    val selectedRecipientId = _selectedRecipientId.asStateFlow()

    private val _selectedRecipientName = MutableStateFlow("")
    val selectedRecipientName = _selectedRecipientName.asStateFlow()

    // NEW: Unread private E2EE senders indicator state (shows glowing green badge on Peer chips)
    private val _unreadPrivateSenders = MutableStateFlow<Set<String>>(emptySet())
    val unreadPrivateSenders: StateFlow<Set<String>> = _unreadPrivateSenders.asStateFlow()

    private val _latestPrivateNotice = MutableStateFlow<PrivateMessageNotice?>(null)
    val latestPrivateNotice: StateFlow<PrivateMessageNotice?> = _latestPrivateNotice.asStateFlow()

    // --- Walkie-Talkie / PTT Intercom Call States ---
    private val _pttTargetId = MutableStateFlow("") // "" = ALL UNITS BROADCAST, or peerId
    val pttTargetId: StateFlow<String> = _pttTargetId.asStateFlow()

    private val _pttTargetName = MutableStateFlow("ALL UNITS (BROADCAST)")
    val pttTargetName: StateFlow<String> = _pttTargetName.asStateFlow()

    private val _isPttCallActive = MutableStateFlow(false)
    val isPttCallActive: StateFlow<Boolean> = _isPttCallActive.asStateFlow()

    private val _incomingPttCallFrom = MutableStateFlow<Pair<String, String>?>(null) // (callerId, callerName)
    val incomingPttCallFrom: StateFlow<Pair<String, String>?> = _incomingPttCallFrom.asStateFlow()

    fun selectPttTarget(peerId: String, peerName: String) {
        _pttTargetId.value = peerId
        _pttTargetName.value = peerName
        // If selecting All Units, call is automatically considered ready
        if (peerId.isEmpty()) {
            _isPttCallActive.value = false
        }
    }

    fun startPttCall(peerId: String, peerName: String) {
        _pttTargetId.value = peerId
        _pttTargetName.value = peerName
        _isPttCallActive.value = true
        onSendMessage("📞 PTT_CALL_REQUEST:$myDeviceId:$myName:$peerId:$peerName")
    }

    fun acceptPttCall(callerId: String, callerName: String) {
        _pttTargetId.value = callerId
        _pttTargetName.value = callerName
        _isPttCallActive.value = true
        _incomingPttCallFrom.value = null
        onSendMessage("📞 PTT_CALL_ACCEPT:$myDeviceId:$myName:$callerId")
    }

    fun declinePttCall() {
        val caller = _incomingPttCallFrom.value
        _incomingPttCallFrom.value = null
        if (caller != null) {
            onSendMessage("📞 PTT_CALL_END:$myDeviceId:${caller.first}")
        }
    }

    fun endPttCall() {
        val targetId = _pttTargetId.value
        _isPttCallActive.value = false
        if (targetId.isNotEmpty()) {
            onSendMessage("📞 PTT_CALL_END:$myDeviceId:$targetId")
        }
    }

    fun sendPttLiveVoice(durationSec: Int, base64Audio: String) {
        val targetId = _pttTargetId.value
        val payload = "🎤 PTT_DIRECT_VOICE:$myDeviceId:$myName:$targetId:$durationSec:$base64Audio"
        onSendMessage(payload)
    }

    // --- Real-Time Instant Walkie-Talkie Audio Streaming & Floor Control ---
    private val _isLiveTransmitting = MutableStateFlow(false)
    val isLiveTransmitting: StateFlow<Boolean> = _isLiveTransmitting.asStateFlow()

    // Half-Duplex Floor Control States
    val pttFloorState = com.example.relaynet.util.PttFloorController.floorState
    val currentFloorHolder = com.example.relaynet.util.PttFloorController.currentFloorHolder

    init {
        com.example.relaynet.util.PttFloorController.onFloorGranted = { sessionId ->
            _isLiveTransmitting.value = true
            appContext?.let { ctx ->
                com.example.relaynet.util.LiveAudioStreamer.onOutgoingAudioPacket = { packet ->
                    if (sendLambdaWithId != null) {
                        sendLambdaWithId?.invoke(packet, UUID.randomUUID().toString())
                    } else {
                        sendLambda?.invoke(packet)
                    }
                }
                com.example.relaynet.util.LiveAudioStreamer.startTransmitting(
                    context = ctx,
                    myDeviceId = myDeviceId,
                    myName = myName,
                    targetPeerId = _pttTargetId.value,
                    sessionId = sessionId,
                    scope = viewModelScope
                )
            }
        }

        com.example.relaynet.util.PttFloorController.onFloorRevoked = {
            _isLiveTransmitting.value = false
            com.example.relaynet.util.LiveAudioStreamer.stopTransmitting()
        }
    }

    fun startLivePttStream() {
        val targetId = _pttTargetId.value
        com.example.relaynet.util.PttFloorController.requestFloor(
            myDeviceId = myDeviceId,
            myName = myName,
            targetPeerId = targetId,
            scope = viewModelScope
        ) { signal ->
            if (sendLambdaWithId != null) {
                sendLambdaWithId?.invoke(signal, UUID.randomUUID().toString())
            } else {
                sendLambda?.invoke(signal)
            }
        }
    }

    fun stopLivePttStream() {
        val targetId = _pttTargetId.value
        com.example.relaynet.util.PttFloorController.releaseFloor(
            myDeviceId = myDeviceId,
            myName = myName,
            targetPeerId = targetId
        ) { signal ->
            if (sendLambdaWithId != null) {
                sendLambdaWithId?.invoke(signal, UUID.randomUUID().toString())
            } else {
                sendLambda?.invoke(signal)
            }
        }
    }

    fun clearPrivateNotice() {
        _latestPrivateNotice.value = null
    }

    fun selectRecipient(peerId: String, peerName: String) {
        _selectedRecipientId.value = peerId
        _selectedRecipientName.value = peerName
        // Auto-clear unread badge on tap
        _unreadPrivateSenders.update { it - peerId }
    }

    fun clearRecipient() {
        _selectedRecipientId.value = ""
        _selectedRecipientName.value = ""
    }

    fun markPeerAsRead(peerId: String) {
        _unreadPrivateSenders.update { it - peerId }
    }

    // --- Tactical Stealth & GPS Control ---
    // false = STEALTH MODE (Military/Privacy default: GPS hardware disabled, zero coordinates broadcast)
    // true = RESCUE MODE (Disaster response: GPS enabled, coordinates attached to SOS)
    private val _isGpsEnabled = MutableStateFlow(false)
    val isGpsEnabled: StateFlow<Boolean> = _isGpsEnabled.asStateFlow()

    fun toggleGps() {
        _isGpsEnabled.update { !it }
    }

    fun setGpsEnabled(enabled: Boolean) {
        _isGpsEnabled.value = enabled
    }

    fun getBestCoordinates(context: android.content.Context): String? {
        if (!_isGpsEnabled.value) return null
        try {
            val locationManager = context.getSystemService(android.content.Context.LOCATION_SERVICE) as? android.location.LocationManager ?: return null
            if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
                androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_COARSE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return null
            }
            val gpsLoc = locationManager.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
            val netLoc = locationManager.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
            val passLoc = locationManager.getLastKnownLocation(android.location.LocationManager.PASSIVE_PROVIDER)

            val best = listOfNotNull(gpsLoc, netLoc, passLoc).maxByOrNull { it.time }
            if (best != null) {
                return String.format(java.util.Locale.US, "%.5f, %.5f", best.latitude, best.longitude)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return null
    }

    // Triggered when user presses SOS button (with cognitive priority support)
    fun sendEmergencySos(currentCoordinates: String? = null, priority: String = "P0") {
        val pTag = when (priority) {
            "P1" -> "⚠️ [P1-HIGH]"
            "P2" -> "📢 [P2-NORMAL]"
            else -> "🆘 [P0-CRITICAL]"
        }
        val locPart = if (_isGpsEnabled.value && !currentCoordinates.isNullOrBlank()) {
            "LOC: $currentCoordinates"
        } else if (_isGpsEnabled.value) {
            "GPS: ACQUIRING FIX"
        } else {
            "STEALTH: NO COORDS"
        }
        val payload = "$pTag SOS ($locPart) — EMERGENCY BROADCAST FROM $myName!"
        sendChatMessage(payload, forceBroadcast = true)
    }

    // NEW: Benchmark Telemetry Manager hook
    var benchmarkManager: com.example.relaynet.util.BenchmarkManager? = null

    fun startBenchmark(totalPackets: Int = 30, intervalMs: Long = 500L, targetPeerId: String = "") {
        benchmarkManager?.startBenchmark(
            com.example.relaynet.util.BenchmarkConfig(
                totalPackets = totalPackets,
                intervalMs = intervalMs,
                targetPeerId = targetPeerId
            )
        )
    }

    fun cancelBenchmark() {
        benchmarkManager?.cancelBenchmark()
    }

    // Networking person will hook into this lambda in MainActivity
    var sendLambda: ((String) -> Unit)? = null
    var sendLambdaWithId: ((text: String, messageId: String) -> Unit)? = null
    // Chat and voice-note routing is captured before the coroutine starts.
    var sendChatRequest: ((String, String, String, String) -> Unit)? = null
    var refreshLambda: (() -> Unit)? = null

    fun refreshMesh() {
        refreshLambda?.invoke()
    }

    // NEW: Walkie-Talkie Push-to-Talk voice note transmission (colon delimiter)
    // Filesystem-backed storage: Never stores massive Base64 strings in SQLite Room DB to prevent CursorWindow crashes!
    fun sendVoiceNote(durationSeconds: Int, base64Audio: String, localFilePath: String = "") {
        val messageId = UUID.randomUUID().toString()
        val networkPayload = "🎤 VOICE:$durationSeconds:$base64Audio"
        val localDbPayload = if (localFilePath.isNotEmpty()) {
            "🎤 VOICE:$durationSeconds:$localFilePath"
        } else {
            networkPayload
        }
        val isBroadcast = _selectedRecipientId.value.isBlank()
        val recipientId = if (isBroadcast) "" else _selectedRecipientId.value
        val recipientName = if (isBroadcast) "" else _selectedRecipientName.value

        val message = Message(
            messageId = messageId,
            senderId = myDeviceId,
            senderName = myName,
            originTimestamp = System.currentTimeMillis(),
            payload = localDbPayload,
            hopCount = 0,
            ttl = 3,
            isMine = true,
            isBroadcast = isBroadcast,
            deliveryStatus = "SENDING",
            recipientId = recipientId,
            recipientName = recipientName
        )

        viewModelScope.launch(ioDispatcher) {
            messageDao.insert(message)
            submitStoredMessage(networkPayload, messageId, recipientId, recipientName)
        }
    }

    // --- Stage 2 & 3: Codec 2 Audio Lab & Quality Testing Controls ---
    val codec2TestMetrics = com.example.relaynet.util.Codec2AudioLab.testMetrics
    val isCodec2Recording = com.example.relaynet.util.Codec2AudioLab.isLabRecording
    val isCodec2Playing = com.example.relaynet.util.Codec2AudioLab.isLabPlaying

    fun startCodec2Recording(context: Context) {
        com.example.relaynet.util.Codec2AudioLab.startTestRecording(context, viewModelScope)
    }

    fun stopCodec2Recording(context: Context) {
        com.example.relaynet.util.Codec2AudioLab.stopTestRecording(context, viewModelScope)
    }

    fun playCodec2Original() {
        com.example.relaynet.util.Codec2AudioLab.playOriginal(viewModelScope)
    }

    fun playCodec2Reconstructed() {
        com.example.relaynet.util.Codec2AudioLab.playReconstructed(viewModelScope)
    }

    fun stopCodec2Playback() {
        com.example.relaynet.util.Codec2AudioLab.stopPlayback()
    }

    override fun onMessageReceived(envelope: MessageEnvelope) {
        viewModelScope.launch(ioDispatcher) {
            val isMine = envelope.senderId == myDeviceId

            // 0. Intercept Half-Duplex Floor Control Handshake Packets
            if (envelope.payload.startsWith("📞 FLOOR_")) {
                com.example.relaynet.util.PttFloorController.handleFloorSignal(
                    signal = envelope.payload,
                    fromDeviceId = envelope.senderId,
                    myDeviceId = myDeviceId,
                    myName = myName,
                    scope = viewModelScope
                ) { replySignal ->
                    if (sendLambdaWithId != null) {
                        sendLambdaWithId?.invoke(replySignal, UUID.randomUUID().toString())
                    } else {
                        sendLambda?.invoke(replySignal)
                    }
                }
                return@launch
            }

            // 1. Intercept PTT Walkie-Talkie Handshake Packets (Don't save as chat messages)
            if (envelope.payload.startsWith("📞 PTT_CALL_REQUEST:")) {
                val parts = envelope.payload.split(":")
                if (parts.size >= 4) {
                    val callerId = parts[1]
                    val callerName = parts[2]
                    val targetId = parts[3]
                    if ((targetId == myDeviceId || targetId.isEmpty()) && callerId != myDeviceId) {
                        _incomingPttCallFrom.value = Pair(callerId, callerName)
                    }
                }
                return@launch
            }

            if (envelope.payload.startsWith("📞 PTT_CALL_ACCEPT:")) {
                val parts = envelope.payload.split(":")
                if (parts.size >= 4) {
                    val accepterId = parts[1]
                    val accepterName = parts[2]
                    val callerId = parts[3]
                    if (callerId == myDeviceId) {
                        _isPttCallActive.value = true
                        _pttTargetId.value = accepterId
                        _pttTargetName.value = accepterName
                    }
                }
                return@launch
            }

            if (envelope.payload.startsWith("📞 PTT_CALL_END:")) {
                val parts = envelope.payload.split(":")
                if (parts.size >= 3) {
                    val senderId = parts[1]
                    val targetId = parts[2]
                    if (targetId == myDeviceId || senderId == _pttTargetId.value) {
                        _isPttCallActive.value = false
                        _incomingPttCallFrom.value = null
                    }
                }
                return@launch
            }

            // 2. Intercept Live 1-on-1 Walkie-Talkie Audio (Auto-play immediately on speaker!)
            if (envelope.payload.startsWith("🎤 PTT_DIRECT_VOICE:")) {
                val parts = envelope.payload.split(":")
                if (parts.size >= 6) {
                    val senderId = parts[1]
                    val targetId = parts[3]
                    val base64Data = parts[5]

                    if ((targetId == myDeviceId || targetId.isEmpty()) && senderId != myDeviceId) {
                        appContext?.let { ctx ->
                            com.example.relaynet.util.AudioHelper.playAudio(
                                context = ctx,
                                audioPayloadOrPath = base64Data,
                                messageId = envelope.messageId
                            )
                        }
                    }
                }
                return@launch
            }

            // 3. Intercept Real-Time Continuous Walkie-Talkie Stream Packets (Sub-100ms playback with AEC & Jitter Buffer)
            if (envelope.payload.startsWith("🎤 PTT_STREAM:")) {
                val parts = envelope.payload.split(":")
                if (parts.size >= 8) {
                    val senderId = parts[2]
                    val targetId = parts[4]
                    if ((targetId == myDeviceId || targetId.isEmpty()) && senderId != myDeviceId) {
                        com.example.relaynet.util.LiveAudioStreamer.enqueueIncomingChunk(envelope.payload)
                    }
                }
                return@launch
            }

            if (envelope.payload.startsWith("🎤 PTT_STREAM_END:")) {
                val parts = envelope.payload.split(":")
                val sessionId = if (parts.size >= 2) parts[1] else ""
                com.example.relaynet.util.LiveAudioStreamer.handleStreamEnd(sessionId)
                return@launch
            }

            // Legacy backward-compatibility for stream packets
            if (envelope.payload.startsWith("🎤 STREAM_AUDIO:")) {
                val parts = envelope.payload.split(":")
                if (parts.size >= 6) {
                    val senderId = parts[1]
                    val targetId = parts[3]
                    val base64Data = parts[5]
                    if ((targetId == myDeviceId || targetId.isEmpty()) && senderId != myDeviceId) {
                        val syntheticPacket = "🎤 PTT_STREAM:legacy:$senderId:${envelope.senderName}:$targetId:0:${System.currentTimeMillis()}:$base64Data"
                        com.example.relaynet.util.LiveAudioStreamer.enqueueIncomingChunk(syntheticPacket)
                    }
                }
                return@launch
            }

            if (envelope.payload.startsWith("🎤 STREAM_END:")) {
                com.example.relaynet.util.LiveAudioStreamer.handleStreamEnd("")
                return@launch
            }

            // A message is a broadcast/group message ONLY if recipientId is empty/blank/null
            val isDirected = envelope.recipientId.isNotBlank() && envelope.recipientId != "null"
            val isBroadcast = !isDirected
            if (isDirected && envelope.recipientId != myDeviceId && !isMine) return@launch

            // A message is private directed to me if recipient matches myDeviceId or myName
            val isPrivateDirectedToMe = !isMine && isDirected && (envelope.recipientId == myDeviceId || envelope.recipientId == myName)

            // Trigger unread notification badge on Peer chip ONLY when a targeted private 1-on-1 message arrives
            // and the user is NOT actively viewing the 1-on-1 chat with that sender
            if (isPrivateDirectedToMe && envelope.senderId.isNotBlank() && _selectedRecipientId.value != envelope.senderId) {
                _unreadPrivateSenders.update { it + envelope.senderId }
            }

            // Update peer display name if known
            if (envelope.senderId.isNotEmpty() && envelope.senderName.isNotEmpty()) {
                _connectedPeers.update { currentMap ->
                    if (currentMap.containsKey(envelope.senderId) && currentMap[envelope.senderId] != envelope.senderName) {
                        currentMap.toMutableMap().apply {
                            put(envelope.senderId, envelope.senderName)
                        }
                    } else {
                        currentMap
                    }
                }
            }

            // 4. Safe voice note storage: Decode to local file on disk immediately.
            // Never store massive base64 in SQLite to prevent CursorWindow crashes!
            var payloadToStore = envelope.payload
            if (envelope.payload.startsWith("🎤 VOICE:")) {
                val parts = envelope.payload.split(":", limit = 3)
                if (parts.size >= 3) {
                    val durationSec = parts[1]
                    val audioData = parts[2]
                    try {
                        val ctx = appContext
                        if (ctx != null && !audioData.startsWith("/")) {
                            val audioDir = java.io.File(ctx.filesDir, "audio_notes").apply { mkdirs() }
                            val targetFile = java.io.File(audioDir, "rx_${envelope.messageId.take(8)}.amr")
                            if (!targetFile.exists() || targetFile.length() == 0L) {
                                val bytes = android.util.Base64.decode(audioData, android.util.Base64.NO_WRAP)
                                java.io.FileOutputStream(targetFile).use { it.write(bytes) }
                            }
                            payloadToStore = "🎤 VOICE:$durationSec:${targetFile.absolutePath}"
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }

            val existing = messageDao.getMessageById(envelope.messageId)
            if (existing != null) {
                // If existing message was stored as ciphertext, update it with decrypted plaintext!
                if (existing.deliveryStatus == "RELAYED" && envelope.isE2EE && isPrivateDirectedToMe) {
                    messageDao.insert(
                        existing.copy(
                            payload = payloadToStore,
                            recipientId = if (isBroadcast) "" else envelope.recipientId,
                            deliveryStatus = "DELIVERED"
                        )
                    )
                }
                return@launch
            }

            if (messageDao.existsById(envelope.messageId)) return@launch
            val hopCount = if (isMine) 0 else maxOf(1, envelope.initialTtl - envelope.ttl + 1)

            val message = Message(
                messageId = envelope.messageId,
                senderId = envelope.senderId,
                senderName = envelope.senderName,
                originTimestamp = envelope.timestamp,
                payload = payloadToStore,
                hopCount = hopCount,
                ttl = envelope.ttl,
                isMine = isMine,
                isBroadcast = isBroadcast,
                deliveryStatus = if (isMine) "SENT" else "DELIVERED",
                recipientId = if (isBroadcast) "" else envelope.recipientId,
                recipientName = if (isBroadcast) "" else myName
            )
            messageDao.insert(message)
        }
    }

    override fun onSendMessage(text: String) = sendChatMessage(text)

    private fun sendChatMessage(text: String, forceBroadcast: Boolean = false) {
        if (text.isBlank()) return
        val messageId = UUID.randomUUID().toString()
        val transient = text.startsWith("📞") || text.startsWith("🎤 PTT_DIRECT_VOICE:") ||
            text.startsWith("🎤 STREAM_") || text.startsWith("🎤 PTT_STREAM")
        if (transient) {
            sendLambdaWithId?.invoke(text, messageId) ?: sendLambda?.invoke(text)
            return
        }
        val recipientId = if (forceBroadcast) "" else _selectedRecipientId.value.trim()
        val recipientName = if (recipientId.isEmpty()) "" else _selectedRecipientName.value.trim()
        val message = Message(
            messageId = messageId, senderId = myDeviceId, senderName = myName,
            originTimestamp = System.currentTimeMillis(), payload = text, hopCount = 0, ttl = 3,
            isMine = true, isBroadcast = recipientId.isEmpty(), deliveryStatus = "SENDING",
            recipientId = recipientId, recipientName = recipientName
        )
        viewModelScope.launch(ioDispatcher) {
            messageDao.insert(message)
            submitStoredMessage(text, messageId, recipientId, recipientName)
        }
    }

    private fun submitStoredMessage(text: String, id: String, recipient: String, name: String) {
        try {
            val submit = sendChatRequest
            if (submit != null) {
                submit(text, id, recipient, name)
                // The mesh manager updates the persisted status after a real Nearby submission.
            } else {
                val legacy = sendLambdaWithId
                // Legacy/test hooks do not expose transport results. Never fall back for private content.
                if (recipient.isEmpty()) {
                    if (legacy != null) legacy(text, id) else sendLambda?.invoke(text)
                }
                messageDao.updateOutgoingStatus(id, "NOT_SENT", 3)
            }
        } catch (_: Exception) {
            messageDao.updateOutgoingStatus(id, "NOT_SENT", 3)
        }
    }

    fun onPeersMapChanged(peersMap: Map<String, String>) {
        _connectedPeers.value = peersMap
    }

    override fun onPeersChanged(peers: Set<String>) {
        _connectedPeers.update { currentMap ->
            val newMap = mutableMapOf<String, String>()
            for (peer in peers) {
                // Keep existing display name if we already resolved it, otherwise default to short ID
                newMap[peer] = currentMap[peer] ?: peer.take(6)
            }
            newMap
        }
    }

    // NEW: delete a single message (e.g. long-press a bubble in ChatScreen)
    fun deleteMessage(messageId: String) {
        viewModelScope.launch(ioDispatcher) {
            messageDao.deleteById(messageId)
        }
    }

    // Clear messages for the currently open thread (Group or Private peer)
    fun clearCurrentChat() {
        val recipient = _selectedRecipientId.value
        viewModelScope.launch(ioDispatcher) {
            if (recipient.isEmpty()) {
                messageDao.deleteGroupMessages()
            } else {
                messageDao.deleteConversationWithPeer(recipient)
            }
        }
    }

    // Clear public group chat messages
    fun clearGroupChat() {
        viewModelScope.launch(ioDispatcher) {
            messageDao.deleteGroupMessages()
        }
    }

    // Clear private 1-on-1 messages with a specific peer
    fun clearPeerChat(peerId: String) {
        viewModelScope.launch(ioDispatcher) {
            messageDao.deleteConversationWithPeer(peerId)
        }
    }

    // Clear the entire local chat database
    fun clearAllMessages() {
        viewModelScope.launch(ioDispatcher) {
            messageDao.deleteAll()
        }
    }

    override fun onCleared() {
        super.onCleared()
        com.example.relaynet.util.PttFloorController.reset()
        com.example.relaynet.util.LiveAudioStreamer.releaseAll()
    }
}

class RelayViewModelFactory(
    private val messageDao: MessageDao,
    private val myDeviceId: String,
    private val myName: String,
    private val context: android.content.Context
) : androidx.lifecycle.ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(RelayViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return RelayViewModel(messageDao, myDeviceId, myName, CryptoEngine(context), context.applicationContext) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
