package com.example.relaynet.util

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.*
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Senior-Grade Half-Duplex Push-to-Talk Real-Time Audio Engine.
 *
 * Implements:
 * 1. Hardware Acoustic Echo Cancellation (AEC) & Noise Suppression (NS) attached to audioSessionId.
 * 2. VoIP hardware path routing via AudioManager.MODE_IN_COMMUNICATION and USAGE_VOICE_COMMUNICATION.
 * 3. Bounded Jitter Buffer & Dedicated Playback Thread to eliminate thread blocking and latency drift.
 * 4. Packet sequence tracking, session gating, and duplicate suppression.
 * 5. Strict half-duplex mutual exclusion (no concurrent mic + speaker loops).
 */
object LiveAudioStreamer {

    private const val TAG = "LiveAudioStreamer"

    const val SAMPLE_RATE = 8000
    private const val CHANNEL_IN = AudioFormat.CHANNEL_IN_MONO
    private const val CHANNEL_OUT = AudioFormat.CHANNEL_OUT_MONO
    private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT

    // 100ms audio chunk = 800 samples = 1,600 bytes
    const val SAMPLES_PER_CHUNK = 800
    const val BYTES_PER_CHUNK = SAMPLES_PER_CHUNK * 2 // 1,600 bytes

    // Bounded jitter queue capacity (max 6 frames = 600ms latency ceiling)
    private const val JITTER_QUEUE_CAPACITY = 6
    private const val MAX_PACKET_AGE_MS = 650L

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null

    // Native DSP Audio Effects
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    private var audioManager: AudioManager? = null
    private var originalAudioMode: Int = AudioManager.MODE_NORMAL

    private var recordingJob: Job? = null
    private val isTransmittingActive = AtomicBoolean(false)
    private val isReceivingActive = AtomicBoolean(false)

    // Dedicated Playback Thread & Bounded Jitter Queue
    private val jitterQueue = ArrayBlockingQueue<AudioFrame>(JITTER_QUEUE_CAPACITY)
    private var playbackThread: Thread? = null
    private val isPlaybackThreadRunning = AtomicBoolean(false)

    // Session and Sequence Tracking
    @Volatile private var currentTransmitSessionId: String = ""
    @Volatile private var currentReceiveSessionId: String = ""
    private val seenSequences = Collections.synchronizedSet(HashSet<Int>())
    private val lastPlayedSequence = AtomicInteger(-1)

    // Telemetry stats
    val droppedPacketsCount = AtomicInteger(0)
    val duplicatePacketsCount = AtomicInteger(0)
    val bufferOverrunsCount = AtomicInteger(0)

    // Callback invoked whenever an audio packet is ready to send over the network
    var onOutgoingAudioPacket: ((packetString: String) -> Unit)? = null

    val isTransmitting: Boolean
        get() = isTransmittingActive.get()

    val isReceiving: Boolean
        get() = isReceivingActive.get()

    data class AudioFrame(
        val sessionId: String,
        val seq: Int,
        val timestamp: Long,
        val pcmData: ByteArray
    )

    fun initialize(context: Context) {
        if (audioManager == null) {
            audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }
    }

    // =========================================================================
    // TRANSMIT PIPELINE (RECORDING & HARDWARE AEC / NS)
    // =========================================================================

    /**
     * Start recording and streaming audio chunks.
     * Enforces half-duplex: Stops playback and mutes loudspeaker before mic opens.
     */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun startTransmitting(
        context: Context,
        myDeviceId: String,
        myName: String,
        targetPeerId: String,
        sessionId: String,
        scope: CoroutineScope
    ): Boolean {
        if (isTransmittingActive.get()) {
            Log.w(TAG, "startTransmitting called while already transmitting")
            return true
        }

        initialize(context)

        // 1. HALF-DUPLEX RULE: Stop and flush playback completely
        stopReceivingPlayback()

        // 2. Set VoIP Communication Mode for Hardware Acoustic Echo Reference
        configureVoipAudioMode(true)

        try {
            val minBufSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_IN, AUDIO_FORMAT)
            val bufferSize = maxOf(minBufSize, BYTES_PER_CHUNK * 4)

            // VOICE_COMMUNICATION engages hardware AEC & AGC routing in the Android HAL
            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                CHANNEL_IN,
                AUDIO_FORMAT,
                bufferSize
            )

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord state != STATE_INITIALIZED. Aborting.")
                record.release()
                configureVoipAudioMode(false)
                return false
            }

            val audioSessionId = record.audioSessionId
            Log.i(TAG, "AudioRecord initialized with audioSessionId: $audioSessionId")

            // 3. Attach Hardware Acoustic Echo Canceler (AEC)
            if (AcousticEchoCanceler.isAvailable()) {
                try {
                    echoCanceler = AcousticEchoCanceler.create(audioSessionId)?.apply {
                        enabled = true
                        Log.i(TAG, "AcousticEchoCanceler attached and enabled: $enabled")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to instantiate AcousticEchoCanceler: ${e.message}")
                }
            } else {
                Log.w(TAG, "Hardware AcousticEchoCanceler is NOT supported on this device.")
            }

            // 4. Attach Hardware Noise Suppressor (NS)
            if (NoiseSuppressor.isAvailable()) {
                try {
                    noiseSuppressor = NoiseSuppressor.create(audioSessionId)?.apply {
                        enabled = true
                        Log.i(TAG, "NoiseSuppressor attached and enabled: $enabled")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to instantiate NoiseSuppressor: ${e.message}")
                }
            } else {
                Log.w(TAG, "Hardware NoiseSuppressor is NOT supported on this device.")
            }

            record.startRecording()
            audioRecord = record
            currentTransmitSessionId = sessionId
            isTransmittingActive.set(true)

            // 5. Background Recording Coroutine
            recordingJob = scope.launch(Dispatchers.IO) {
                val pcmBuffer = ByteArray(BYTES_PER_CHUNK)
                var chunkSeq = 0

                Log.d(TAG, "Recording loop started. Session: $sessionId, Chunk size: ${BYTES_PER_CHUNK}B")

                try {
                    while (isTransmittingActive.get() && isActive) {
                        var totalRead = 0
                        while (totalRead < BYTES_PER_CHUNK && isTransmittingActive.get() && isActive) {
                            val read = record.read(pcmBuffer, totalRead, BYTES_PER_CHUNK - totalRead)
                            if (read > 0) {
                                totalRead += read
                            } else if (read < 0) {
                                Log.e(TAG, "AudioRecord read error: $read")
                                break
                            }
                        }

                        if (totalRead == BYTES_PER_CHUNK) {
                            val base64Data = Base64.encodeToString(pcmBuffer, Base64.NO_WRAP)
                            val now = System.currentTimeMillis()

                            // Packet framing:
                            // 🎤 PTT_STREAM:<sessionId>:<senderId>:<senderName>:<targetId>:<seq>:<timestamp>:<base64>
                            val packet = "🎤 PTT_STREAM:$sessionId:$myDeviceId:$myName:$targetPeerId:$chunkSeq:$now:$base64Data"
                            onOutgoingAudioPacket?.invoke(packet)
                            chunkSeq++
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Recording loop encountered exception: ${e.message}", e)
                } finally {
                    Log.d(TAG, "Recording loop exited. Broadcasted $chunkSeq chunks.")
                    val endPacket = "🎤 PTT_STREAM_END:$sessionId:$myDeviceId:$myName:$targetPeerId"
                    onOutgoingAudioPacket?.invoke(endPacket)
                }
            }
            return true
        } catch (e: Exception) {
            Log.e(TAG, "startTransmitting failed: ${e.message}", e)
            stopTransmitting()
            return false
        }
    }

    /**
     * Stop transmitting immediately, release microphone, and release AEC/NS effects.
     */
    @Synchronized
    fun stopTransmitting() {
        if (!isTransmittingActive.getAndSet(false)) {
            return
        }

        Log.d(TAG, "Stopping transmission session: $currentTransmitSessionId")

        recordingJob?.cancel()
        recordingJob = null

        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing AudioRecord: ${e.message}")
        }
        audioRecord = null

        // Release hardware audio effects
        try {
            echoCanceler?.enabled = false
            echoCanceler?.release()
        } catch (_: Exception) {}
        echoCanceler = null

        try {
            noiseSuppressor?.enabled = false
            noiseSuppressor?.release()
        } catch (_: Exception) {}
        noiseSuppressor = null

        currentTransmitSessionId = ""
        configureVoipAudioMode(false)
    }

    // =========================================================================
    // RECEIVE PIPELINE (JITTER BUFFER & PLAYBACK THREAD)
    // =========================================================================

    /**
     * Ingest incoming PTT audio packet.
     * Enforces half-duplex: Drops packet if local mic is transmitting.
     * Discards duplicates, expired sessions, and excessively late packets.
     */
    fun enqueueIncomingChunk(packetPayload: String) {
        // HALF-DUPLEX RULE: If we are actively transmitting, DROP incoming audio!
        if (isTransmittingActive.get()) {
            droppedPacketsCount.incrementAndGet()
            Log.v(TAG, "Dropped incoming packet: Local node holds transmission floor.")
            return
        }

        val parts = packetPayload.split(":")
        if (parts.size < 8) return

        val sessionId = parts[1]
        val senderId = parts[2]
        val senderName = parts[3]
        val targetId = parts[4]
        val seq = parts[5].toIntOrNull() ?: return
        val timestamp = parts[6].toLongOrNull() ?: return
        val base64Data = parts[7]

        val now = System.currentTimeMillis()
        val age = now - timestamp

        // 1. Session change handling: Reset jitter buffer on new session
        if (sessionId != currentReceiveSessionId) {
            Log.i(TAG, "New receiving session detected: $sessionId (previous: $currentReceiveSessionId)")
            resetReceiveSession(sessionId)
        }

        // 2. Latency check: Drop packets older than MAX_PACKET_AGE_MS
        if (age > MAX_PACKET_AGE_MS) {
            droppedPacketsCount.incrementAndGet()
            Log.w(TAG, "Dropped stale packet seq $seq: age ${age}ms > ${MAX_PACKET_AGE_MS}ms")
            return
        }

        // 3. Duplicate check
        if (!seenSequences.add(seq)) {
            duplicatePacketsCount.incrementAndGet()
            Log.w(TAG, "Dropped duplicate packet seq $seq in session $sessionId")
            return
        }

        val pcmBytes = try {
            Base64.decode(base64Data, Base64.NO_WRAP)
        } catch (e: Exception) {
            return
        }

        if (pcmBytes.isEmpty()) return

        val frame = AudioFrame(sessionId, seq, timestamp, pcmBytes)

        // 4. Bounded Jitter Buffer Ingestion
        synchronized(jitterQueue) {
            if (jitterQueue.remainingCapacity() == 0) {
                // Buffer overrun: discard oldest frame to keep latency locked < 500ms
                val dropped = jitterQueue.poll()
                bufferOverrunsCount.incrementAndGet()
                Log.w(TAG, "Jitter buffer overrun! Discarded oldest frame seq ${dropped?.seq}")
            }
            jitterQueue.offer(frame)
        }

        isReceivingActive.set(true)
        ensurePlaybackThreadRunning()
    }

    /**
     * Reset receive session and clear jitter buffers.
     */
    private fun resetReceiveSession(newSessionId: String) {
        currentReceiveSessionId = newSessionId
        seenSequences.clear()
        lastPlayedSequence.set(-1)
        synchronized(jitterQueue) {
            jitterQueue.clear()
        }
        audioTrack?.flush()
    }

    /**
     * Start dedicated daemon playback thread if not already active.
     */
    @Synchronized
    private fun ensurePlaybackThreadRunning() {
        if (isPlaybackThreadRunning.get()) return

        configureVoipAudioMode(true)

        // Initialize AudioTrack with USAGE_VOICE_COMMUNICATION
        if (audioTrack == null || audioTrack?.state != AudioTrack.STATE_INITIALIZED) {
            try {
                val minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_OUT, AUDIO_FORMAT)
                val bufferSize = maxOf(minBuf, BYTES_PER_CHUNK * 4)

                val attributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION) // CRITICAL: Routes to AEC echo reference
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()

                val format = AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(CHANNEL_OUT)
                    .setEncoding(AUDIO_FORMAT)
                    .build()

                val track = AudioTrack(
                    attributes,
                    format,
                    bufferSize,
                    AudioTrack.MODE_STREAM,
                    AudioManager.AUDIO_SESSION_ID_GENERATE
                )

                track.play()
                audioTrack = track
                Log.i(TAG, "AudioTrack initialized successfully with USAGE_VOICE_COMMUNICATION.")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize AudioTrack: ${e.message}", e)
                return
            }
        }

        isPlaybackThreadRunning.set(true)
        playbackThread = Thread({
            Log.d(TAG, "Dedicated playback thread started.")
            val track = audioTrack

            while (isPlaybackThreadRunning.get()) {
                try {
                    val frame = jitterQueue.poll(200, TimeUnit.MILLISECONDS)
                    if (frame != null && isPlaybackThreadRunning.get()) {
                        // Play PCM samples synchronously on this dedicated thread
                        val written = track?.write(frame.pcmData, 0, frame.pcmData.size) ?: 0
                        if (written < 0) {
                            Log.e(TAG, "AudioTrack.write error code: $written")
                        } else {
                            lastPlayedSequence.set(frame.seq)
                        }
                    } else if (jitterQueue.isEmpty() && !isReceivingActive.get()) {
                        // Sleep if queue drained and session ended
                        break
                    }
                } catch (e: InterruptedException) {
                    break
                } catch (e: Exception) {
                    Log.e(TAG, "Playback thread exception: ${e.message}", e)
                }
            }

            Log.d(TAG, "Dedicated playback thread exiting.")
            isPlaybackThreadRunning.set(false)
        }, "RelayNet-AudioPlayback").apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
            start()
        }
    }

    /**
     * Remote peer released PTT button.
     */
    fun handleStreamEnd(sessionId: String) {
        if (sessionId.isEmpty() || sessionId == currentReceiveSessionId) {
            Log.d(TAG, "Incoming stream ended for session: $sessionId")
            isReceivingActive.set(false)
            // Allow thread to drain remaining buffered frames, then stop
            CoroutineScope(Dispatchers.IO).launch {
                delay(300)
                if (!isReceivingActive.get()) {
                    stopReceivingPlayback()
                }
            }
        }
    }

    /**
     * Stop audio playback, flush buffer, and release AudioTrack.
     */
    @Synchronized
    fun stopReceivingPlayback() {
        isReceivingActive.set(false)
        isPlaybackThreadRunning.set(false)

        playbackThread?.interrupt()
        playbackThread = null

        synchronized(jitterQueue) {
            jitterQueue.clear()
        }

        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.stop()
            audioTrack?.release()
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping AudioTrack: ${e.message}")
        }
        audioTrack = null

        currentReceiveSessionId = ""
        seenSequences.clear()

        if (!isTransmittingActive.get()) {
            configureVoipAudioMode(false)
        }
    }

    // =========================================================================
    // AUDIO MANAGER ROUTING & LIFECYCLE MANAGEMENT
    // =========================================================================

    private fun configureVoipAudioMode(enableVoip: Boolean) {
        val am = audioManager ?: return
        try {
            if (enableVoip) {
                if (am.mode != AudioManager.MODE_IN_COMMUNICATION) {
                    originalAudioMode = am.mode
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                    am.isSpeakerphoneOn = true
                    Log.i(TAG, "AudioManager set to MODE_IN_COMMUNICATION (Speakerphone ON)")
                }
            } else {
                if (am.mode == AudioManager.MODE_IN_COMMUNICATION) {
                    am.mode = originalAudioMode
                    am.isSpeakerphoneOn = false
                    Log.i(TAG, "AudioManager restored to mode: $originalAudioMode")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not configure AudioManager mode: ${e.message}")
        }
    }

    /**
     * Full teardown on activity destroy or disconnect.
     */
    fun releaseAll() {
        stopTransmitting()
        stopReceivingPlayback()
    }
}
