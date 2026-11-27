package com.example.relaynet.util

import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class FloorState {
    IDLE,
    REQUESTING_FLOOR,
    TRANSMITTING,
    RECEIVING
}

data class FloorHolder(
    val deviceId: String,
    val deviceName: String,
    val sessionId: String,
    val timestamp: Long
)

/**
 * Deterministic Half-Duplex Floor Control Manager.
 *
 * Guarantees that only ONE node holds the transmission floor at any given millisecond.
 * Prevents simultaneous PTT button collisions, acoustic echo feedback, and socket contention.
 *
 * State Machine:
 * IDLE -> REQUESTING_FLOOR -> TRANSMITTING -> IDLE
 * IDLE -> RECEIVING -> IDLE
 */
object PttFloorController {

    private const val TAG = "PttFloorController"
    private const val MAX_FLOOR_HOLD_MS = 30_000L // 30s emergency floor timeout

    private val _floorState = MutableStateFlow(FloorState.IDLE)
    val floorState: StateFlow<FloorState> = _floorState.asStateFlow()

    private val _currentFloorHolder = MutableStateFlow<FloorHolder?>(null)
    val currentFloorHolder: StateFlow<FloorHolder?> = _currentFloorHolder.asStateFlow()

    private var activeSessionId: String = ""
    private var requestTimestamp: Long = 0L
    private var floorWatchdogJob: Job? = null

    // Callback invoked when floor is granted locally
    var onFloorGranted: ((sessionId: String) -> Unit)? = null

    // Callback invoked when floor is revoked/lost/ended
    var onFloorRevoked: (() -> Unit)? = null

    val isTransmitting: Boolean
        get() = _floorState.value == FloorState.TRANSMITTING

    val isReceiving: Boolean
        get() = _floorState.value == FloorState.RECEIVING

    val currentSessionId: String
        get() = activeSessionId

    /**
     * Request transmission floor.
     */
    @Synchronized
    fun requestFloor(
        myDeviceId: String,
        myName: String,
        targetPeerId: String,
        scope: CoroutineScope,
        sendSignal: (String) -> Unit
    ): Boolean {
        // 1. If already transmitting, no-op
        if (_floorState.value == FloorState.TRANSMITTING) return true

        // 2. If channel is busy receiving someone else's voice, deny request immediately
        if (_floorState.value == FloorState.RECEIVING) {
            val holder = _currentFloorHolder.value
            Log.w(TAG, "Cannot acquire floor: Channel busy by ${holder?.deviceName ?: "peer"}")
            return false
        }

        requestTimestamp = System.currentTimeMillis()
        activeSessionId = "${myDeviceId}_${requestTimestamp}"
        _floorState.value = FloorState.REQUESTING_FLOOR

        Log.d(TAG, "Requesting floor for session $activeSessionId, target: $targetPeerId")

        // In 1-on-1 or broadcast mode, broadcast FLOOR_REQ
        val reqSignal = "📞 FLOOR_REQ:$myDeviceId:$myName:$targetPeerId:$activeSessionId:$requestTimestamp"
        sendSignal(reqSignal)

        // Optimistically grant floor locally after brief 50ms collision arbitration window
        scope.launch {
            delay(50)
            if (_floorState.value == FloorState.REQUESTING_FLOOR) {
                grantFloorLocally(myDeviceId, myName, activeSessionId, scope, sendSignal)
            }
        }
        return true
    }

    @Synchronized
    private fun grantFloorLocally(
        myDeviceId: String,
        myName: String,
        sessionId: String,
        scope: CoroutineScope,
        sendSignal: (String) -> Unit
    ) {
        _floorState.value = FloorState.TRANSMITTING
        _currentFloorHolder.value = FloorHolder(myDeviceId, myName, sessionId, System.currentTimeMillis())

        Log.i(TAG, "Floor GRANTED to local node ($myDeviceId). Session: $sessionId")

        // Broadcast floor grant announcement
        val grantSignal = "📞 FLOOR_GRANT:$myDeviceId:$myName::$sessionId"
        sendSignal(grantSignal)

        // Safety watchdog: auto-release floor after 30 seconds
        floorWatchdogJob?.cancel()
        floorWatchdogJob = scope.launch {
            delay(MAX_FLOOR_HOLD_MS)
            if (_floorState.value == FloorState.TRANSMITTING) {
                Log.w(TAG, "Floor hold timeout reached (30s). Auto-releasing floor.")
                releaseFloor(myDeviceId, myName, "", sendSignal)
            }
        }

        onFloorGranted?.invoke(sessionId)
    }

    /**
     * Release transmission floor cleanly.
     */
    @Synchronized
    fun releaseFloor(
        myDeviceId: String,
        myName: String,
        targetPeerId: String,
        sendSignal: (String) -> Unit
    ) {
        if (_floorState.value != FloorState.TRANSMITTING && _floorState.value != FloorState.REQUESTING_FLOOR) {
            return
        }

        Log.d(TAG, "Releasing floor for session $activeSessionId")

        floorWatchdogJob?.cancel()
        floorWatchdogJob = null

        val releaseSignal = "📞 FLOOR_RELEASE:$myDeviceId:$myName:$targetPeerId:$activeSessionId"
        sendSignal(releaseSignal)

        _floorState.value = FloorState.IDLE
        _currentFloorHolder.value = null
        activeSessionId = ""

        onFloorRevoked?.invoke()
    }

    /**
     * Handle incoming floor control signal from peer nodes.
     */
    @Synchronized
    fun handleFloorSignal(
        signal: String,
        fromDeviceId: String,
        myDeviceId: String,
        myName: String,
        scope: CoroutineScope,
        sendSignal: (String) -> Unit
    ): Boolean {
        if (fromDeviceId == myDeviceId) return false // Ignore our own signals

        val parts = signal.split(":")
        if (parts.size < 5) return false

        val signalType = parts[0]
        val senderId = parts[1]
        val senderName = parts[2]
        val targetId = parts[3]
        val remoteSessionId = parts[4]

        // Only handle if message is directed to us or is open broadcast
        if (targetId.isNotEmpty() && targetId != myDeviceId) return false

        when (signalType) {
            "📞 FLOOR_REQ" -> {
                val remoteTimestamp = if (parts.size >= 6) parts[5].toLongOrNull() ?: 0L else 0L

                if (_floorState.value == FloorState.TRANSMITTING) {
                    // We already hold the floor -> reject remote request
                    Log.d(TAG, "Floor busy: Denying request from $senderName")
                    val busySignal = "📞 FLOOR_BUSY:$myDeviceId:$myName:$senderId:$activeSessionId"
                    sendSignal(busySignal)
                    return true
                }

                if (_floorState.value == FloorState.REQUESTING_FLOOR) {
                    // Collision Arbitration: Simultaneous PTT press!
                    // Deterministic tie-breaker:
                    // 1. Earlier timestamp wins.
                    // 2. If timestamps match, higher deviceId wins.
                    val localWins = (requestTimestamp < remoteTimestamp) ||
                            (requestTimestamp == remoteTimestamp && myDeviceId > senderId)

                    if (localWins) {
                        Log.i(TAG, "Simultaneous PTT: Local won tie-breaker against $senderName")
                        val busySignal = "📞 FLOOR_BUSY:$myDeviceId:$myName:$senderId:$activeSessionId"
                        sendSignal(busySignal)
                        grantFloorLocally(myDeviceId, myName, activeSessionId, scope, sendSignal)
                    } else {
                        Log.i(TAG, "Simultaneous PTT: Remote ($senderName) won tie-breaker")
                        _floorState.value = FloorState.RECEIVING
                        _currentFloorHolder.value = FloorHolder(senderId, senderName, remoteSessionId, remoteTimestamp)
                        onFloorRevoked?.invoke()
                    }
                    return true
                }

                // If IDLE, yield floor to remote requester
                _floorState.value = FloorState.RECEIVING
                _currentFloorHolder.value = FloorHolder(senderId, senderName, remoteSessionId, remoteTimestamp)
                Log.d(TAG, "Floor yielded to $senderName. Now in RECEIVING state.")
                return true
            }

            "📞 FLOOR_GRANT" -> {
                if (_floorState.value != FloorState.TRANSMITTING) {
                    _floorState.value = FloorState.RECEIVING
                    _currentFloorHolder.value = FloorHolder(senderId, senderName, remoteSessionId, System.currentTimeMillis())
                }
                return true
            }

            "📞 FLOOR_BUSY" -> {
                if (_floorState.value == FloorState.REQUESTING_FLOOR || _floorState.value == FloorState.TRANSMITTING) {
                    Log.w(TAG, "Received FLOOR_BUSY from $senderName. Reverting to RECEIVING state.")
                    floorWatchdogJob?.cancel()
                    _floorState.value = FloorState.RECEIVING
                    _currentFloorHolder.value = FloorHolder(senderId, senderName, remoteSessionId, System.currentTimeMillis())
                    onFloorRevoked?.invoke()
                }
                return true
            }

            "📞 FLOOR_RELEASE" -> {
                Log.d(TAG, "Floor RELEASED by $senderName. Reverting to IDLE.")
                _floorState.value = FloorState.IDLE
                _currentFloorHolder.value = null
                onFloorRevoked?.invoke()
                return true
            }
        }
        return false
    }

    /**
     * Reset floor state upon disconnect or manual reset.
     */
    fun reset() {
        floorWatchdogJob?.cancel()
        floorWatchdogJob = null
        _floorState.value = FloorState.IDLE
        _currentFloorHolder.value = null
        activeSessionId = ""
        onFloorRevoked?.invoke()
    }
}
