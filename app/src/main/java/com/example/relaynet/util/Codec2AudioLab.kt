package com.example.relaynet.util

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class Codec2TestMetrics(
    val durationSeconds: Float = 0f,
    val originalSizeBytes: Int = 0,
    val compressedSizeBytes: Int = 0,
    val compressionRatio: String = "0x",
    val percentSavings: String = "0%",
    val encodeTimeMs: Long = 0L,
    val decodeTimeMs: Long = 0L,
    val effectiveBitrateBps: Int = 1200,
    val isNativeAccelerated: Boolean = false,
    val statusMessage: String = "Ready for test"
)

/**
 * Stage 2 & 3: Offline Audio Compression & Quality Testing Engine.
 *
 * Implements:
 * 1. 8kHz 16-bit PCM voice recording.
 * 2. Compression to .c2 format with Codec2 (1200 bps).
 * 3. Decompression back to PCM.
 * 4. Side-by-side playback of original vs reconstructed speech.
 * 5. Intelligibility and benchmark telemetry analysis.
 */
object Codec2AudioLab {

    private const val SAMPLE_RATE = 8000
    private const val CHANNEL_IN = AudioFormat.CHANNEL_IN_MONO
    private const val CHANNEL_OUT = AudioFormat.CHANNEL_OUT_MONO
    private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT

    private var audioRecord: AudioRecord? = null
    private var isRecording = false
    private var recordingJob: Job? = null

    private var activeAudioTrack: AudioTrack? = null

    private val _testMetrics = MutableStateFlow(Codec2TestMetrics())
    val testMetrics: StateFlow<Codec2TestMetrics> = _testMetrics.asStateFlow()

    private val _isLabRecording = MutableStateFlow(false)
    val isLabRecording: StateFlow<Boolean> = _isLabRecording.asStateFlow()

    private val _isLabPlaying = MutableStateFlow(false)
    val isLabPlaying: StateFlow<Boolean> = _isLabPlaying.asStateFlow()

    private var originalPcmFile: File? = null
    private var compressedC2File: File? = null
    private var reconstructedPcmFile: File? = null

    /**
     * Start recording raw 8kHz 16-bit PCM for offline Codec 2 test.
     */
    @SuppressLint("MissingPermission")
    fun startTestRecording(context: Context, scope: CoroutineScope): Boolean {
        if (isRecording) return false

        try {
            val audioDir = File(context.filesDir, "codec2_lab").apply { mkdirs() }
            originalPcmFile = File(audioDir, "test_original.pcm")

            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_IN, AUDIO_FORMAT)
            val bufferSize = maxOf(minBuf, 3200)

            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                CHANNEL_IN,
                AUDIO_FORMAT,
                bufferSize
            )

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                return false
            }

            record.startRecording()
            audioRecord = record
            isRecording = true
            _isLabRecording.value = true
            _testMetrics.value = _testMetrics.value.copy(statusMessage = "Recording mic at 8kHz PCM...")

            recordingJob = scope.launch(Dispatchers.IO) {
                val fos = FileOutputStream(originalPcmFile)
                val buffer = ByteArray(640) // 40ms buffer
                try {
                    while (isRecording && isActive) {
                        val read = record.read(buffer, 0, buffer.size)
                        if (read > 0) {
                            fos.write(buffer, 0, read)
                        }
                    }
                } finally {
                    fos.flush()
                    fos.close()
                }
            }
            return true
        } catch (e: Exception) {
            e.printStackTrace()
            stopTestRecording(context, scope)
            return false
        }
    }

    /**
     * Stop recording and immediately run offline Stage 2 encode & decode pipeline.
     */
    fun stopTestRecording(context: Context, scope: CoroutineScope) {
        if (!isRecording) return
        isRecording = false
        _isLabRecording.value = false

        recordingJob?.cancel()
        recordingJob = null

        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {}
        audioRecord = null

        scope.launch(Dispatchers.IO) {
            runOfflineCompressionPipeline(context)
        }
    }

    private fun runOfflineCompressionPipeline(context: Context) {
        val origFile = originalPcmFile ?: return
        if (!origFile.exists() || origFile.length() < 640) {
            _testMetrics.value = _testMetrics.value.copy(statusMessage = "Recording too short (speak for 2-3 sec)")
            return
        }

        _testMetrics.value = _testMetrics.value.copy(statusMessage = "Encoding PCM with Codec 2 @ 1200 bps...")

        val audioDir = File(context.filesDir, "codec2_lab").apply { mkdirs() }
        compressedC2File = File(audioDir, "test_compressed.c2")
        reconstructedPcmFile = File(audioDir, "test_reconstructed.pcm")

        val pcmBytes = origFile.readBytes()
        val numSamples = pcmBytes.size / 2
        val pcmSamples = ShortArray(numSamples)
        ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcmSamples)

        val durationSec = numSamples / 8000.0f

        // --- Stage 2.1: Codec 2 ENCODE ---
        val encodeStart = System.currentTimeMillis()
        val c2Bytes = Codec2Engine.encode(pcmSamples, Codec2Engine.MODE_1200)
        val encodeDuration = System.currentTimeMillis() - encodeStart

        compressedC2File?.writeBytes(c2Bytes)

        _testMetrics.value = _testMetrics.value.copy(statusMessage = "Decoding Codec 2 frames back to PCM...")

        // --- Stage 2.2: Codec 2 DECODE ---
        val decodeStart = System.currentTimeMillis()
        val reconSamples = Codec2Engine.decode(c2Bytes, Codec2Engine.MODE_1200)
        val decodeDuration = System.currentTimeMillis() - decodeStart

        val reconBytes = ByteArray(reconSamples.size * 2)
        ByteBuffer.wrap(reconBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(reconSamples)
        reconstructedPcmFile?.writeBytes(reconBytes)

        // --- Stage 3: Quality & Benchmark Calculation ---
        val origSize = pcmBytes.size
        val compSize = c2Bytes.size
        val ratio = if (compSize > 0) origSize.toFloat() / compSize.toFloat() else 0f
        val savings = if (origSize > 0) ((origSize - compSize).toFloat() / origSize.toFloat()) * 100f else 0f

        _testMetrics.value = Codec2TestMetrics(
            durationSeconds = durationSec,
            originalSizeBytes = origSize,
            compressedSizeBytes = compSize,
            compressionRatio = String.format("%.1fx", ratio),
            percentSavings = String.format("%.2f%%", savings),
            encodeTimeMs = encodeDuration,
            decodeTimeMs = decodeDuration,
            effectiveBitrateBps = 1200,
            isNativeAccelerated = Codec2Engine.isNativeDriverActive(),
            statusMessage = "Test Complete! Speech reconstructed."
        )
    }

    /**
     * Playback original uncompressed PCM (128 kbps)
     */
    fun playOriginal(scope: CoroutineScope) {
        val file = originalPcmFile ?: return
        if (!file.exists()) return
        playPcmFile(file, scope)
    }

    /**
     * Playback reconstructed Codec 2 voice (1.2 kbps) for speech intelligibility verification
     */
    fun playReconstructed(scope: CoroutineScope) {
        val file = reconstructedPcmFile ?: return
        if (!file.exists()) return
        playPcmFile(file, scope)
    }

    fun stopPlayback() {
        try {
            activeAudioTrack?.stop()
            activeAudioTrack?.release()
        } catch (_: Exception) {}
        activeAudioTrack = null
        _isLabPlaying.value = false
    }

    private fun playPcmFile(file: File, scope: CoroutineScope) {
        stopPlayback()
        _isLabPlaying.value = true

        scope.launch(Dispatchers.IO) {
            try {
                val minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_OUT, AUDIO_FORMAT)
                @Suppress("DEPRECATION")
                val track = AudioTrack(
                    AudioManager.STREAM_MUSIC,
                    SAMPLE_RATE,
                    CHANNEL_OUT,
                    AUDIO_FORMAT,
                    maxOf(minBuf, 6400),
                    AudioTrack.MODE_STREAM
                )
                activeAudioTrack = track
                track.play()

                val fis = FileInputStream(file)
                val buffer = ByteArray(1600)
                var read: Int
                while (fis.read(buffer).also { read = it } != -1 && _isLabPlaying.value) {
                    track.write(buffer, 0, read)
                }
                fis.close()
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                stopPlayback()
            }
        }
    }
}
