package com.example.relaynet.util

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.util.Base64
import android.util.Log
import java.io.File
import java.io.FileOutputStream

data class AudioRecordingResult(
    val durationSeconds: Int,
    val base64Data: String,
    val localFile: File
)

object AudioHelper {

    private const val TAG = "AudioHelper"
    private var mediaRecorder: MediaRecorder? = null
    private var mediaPlayer: MediaPlayer? = null
    private var currentRecordingFile: File? = null
    private var recordingStartTime: Long = 0L

    var currentlyPlayingId: String? = null
        private set

    fun isRecording(): Boolean = mediaRecorder != null
    fun isPlaying(): Boolean = mediaPlayer?.isPlaying == true

    /**
     * Starts recording audio using AMR-NB (Adaptive Multi-Rate Narrowband).
     * Saves to persistent storage to prevent Room SQLite CursorWindow overflow.
     */
    fun startRecording(context: Context): Boolean {
        return try {
            stopRecording()
            stopPlayback()

            val audioDir = File(context.filesDir, "audio_notes").apply { mkdirs() }
            val outputFile = File(audioDir, "ptt_${System.currentTimeMillis()}.amr")
            currentRecordingFile = outputFile

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                setOutputFormat(MediaRecorder.OutputFormat.AMR_NB)
                setAudioEncoder(MediaRecorder.AudioEncoder.AMR_NB)
                setOutputFile(outputFile.absolutePath)
                prepare()
                start()
            }

            mediaRecorder = recorder
            recordingStartTime = System.currentTimeMillis()
            true
        } catch (e: Exception) {
            Log.e(TAG, "startRecording failed: ${e.message}", e)
            cleanupRecorder()
            false
        }
    }

    fun stopRecording(): AudioRecordingResult? {
        val recorder = mediaRecorder ?: return null
        val file = currentRecordingFile ?: return null

        return try {
            val durationMs = System.currentTimeMillis() - recordingStartTime
            val durationSec = maxOf(1, (durationMs / 1000).toInt())

            try {
                recorder.stop()
            } catch (_: Exception) {}
            recorder.release()
            mediaRecorder = null

            if (file.exists() && file.length() > 0) {
                val bytes = file.readBytes()
                val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                AudioRecordingResult(
                    durationSeconds = durationSec,
                    base64Data = base64,
                    localFile = file
                )
            } else {
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "stopRecording failed: ${e.message}", e)
            null
        } finally {
            cleanupRecorder()
        }
    }

    fun cancelRecording() {
        try {
            mediaRecorder?.stop()
        } catch (_: Exception) {}
        cleanupRecorder()
    }

    private fun cleanupRecorder() {
        try {
            mediaRecorder?.release()
        } catch (_: Exception) {}
        mediaRecorder = null
        currentRecordingFile = null
        recordingStartTime = 0L
    }

    /**
     * Universal audio player.
     * Supports:
     * 1. Direct local file paths (e.g., /data/user/0/.../voice_123.amr).
     * 2. Relative filenames in filesDir/audio_notes or cacheDir/audio_notes.
     * 3. Legacy Base64 audio strings (auto-caches to file before playback).
     */
    fun playAudio(
        context: Context,
        audioPayloadOrPath: String,
        messageId: String,
        onComplete: () -> Unit = {}
    ): Boolean {
        stopPlayback()

        return try {
            val cleanPath = audioPayloadOrPath.trim()
            val audioFile: File = if (cleanPath.startsWith("/") || cleanPath.startsWith("file://")) {
                File(cleanPath.removePrefix("file://"))
            } else if (cleanPath.endsWith(".amr") || cleanPath.endsWith(".c2") || cleanPath.endsWith(".pcm")) {
                val inFiles = File(File(context.filesDir, "audio_notes"), cleanPath)
                val inCache = File(File(context.cacheDir, "audio_notes"), cleanPath)
                if (inFiles.exists()) inFiles else inCache
            } else {
                // Legacy base64 string: Write to disk file to prevent RAM thrashing
                val audioDir = File(context.filesDir, "audio_notes").apply { mkdirs() }
                val targetFile = File(audioDir, "cached_${messageId.take(8)}.amr")
                if (!targetFile.exists() || targetFile.length() == 0L) {
                    val bytes = Base64.decode(cleanPath, Base64.NO_WRAP)
                    FileOutputStream(targetFile).use { it.write(bytes) }
                }
                targetFile
            }

            if (!audioFile.exists() || audioFile.length() == 0L) {
                Log.w(TAG, "Audio file not found: ${audioFile.absolutePath}")
                return false
            }

            val player = MediaPlayer().apply {
                setDataSource(audioFile.absolutePath)
                prepare()
                setOnCompletionListener {
                    currentlyPlayingId = null
                    onComplete()
                }
                start()
            }

            mediaPlayer = player
            currentlyPlayingId = messageId
            true
        } catch (e: Exception) {
            Log.e(TAG, "playAudio failed: ${e.message}", e)
            stopPlayback()
            false
        }
    }

    fun stopPlayback() {
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
        currentlyPlayingId = null
    }

    fun formatDuration(seconds: Int): String {
        val m = seconds / 60
        val s = seconds % 60
        return "%02d:%02d".format(m, s)
    }
}
