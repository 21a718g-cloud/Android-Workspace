package com.androidworkspace.service

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import java.io.File

class VoiceRecorder(private val context: Context) {

    companion object {
        private const val TAG = "VoiceRecorder"
    }

    private var recorder: MediaRecorder? = null
    @Volatile
    var outputFile: File? = null
        private set
    @Volatile
    var isRecording: Boolean = false
        private set

    @Volatile
    private var cancelRequested: Boolean = false

    init {
        cleanupOrphanedRecordings()
    }

    @Synchronized
    fun cleanupOrphanedRecordings() {
        if (isRecording || recorder != null) return
        try {
            val activePath = outputFile?.absolutePath
            context.cacheDir.listFiles { file ->
                file.isFile &&
                    file.name.startsWith("voice_record_") &&
                    file.name.endsWith(".m4a") &&
                    file.absolutePath != activePath
            }?.forEach { staleFile ->
                if (!staleFile.delete()) {
                    Log.w(TAG, "Failed to delete orphaned voice recording: ${staleFile.name}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error cleaning up orphaned voice recordings: ${e.message}")
        }
    }

    @Synchronized
    fun startRecording(): Result<File> {
        if (isRecording || recorder != null) {
            cancelInternal()
        }
        cancelRequested = false

        var rec: MediaRecorder? = null
        var targetFile: File? = null

        return runCatching {
            val file = File(context.cacheDir, "voice_record_${System.currentTimeMillis()}.m4a")
            targetFile = file
            outputFile = file

            val mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            rec = mediaRecorder

            mediaRecorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(128000)
                setOutputFile(file.absolutePath)
                prepare()
                if (cancelRequested) {
                    throw IllegalStateException("Voice recording cancelled during prepare")
                }
                start()
            }

            if (cancelRequested) {
                runCatching { mediaRecorder.stop() }
                throw IllegalStateException("Voice recording cancelled during start")
            }
            recorder = mediaRecorder
            isRecording = true
            Log.i(TAG, "Started voice recording to: ${file.absolutePath}")
            file
        }.onFailure { error ->
            Log.e(TAG, "Failed to start voice recording: ${error.message}", error)
            try {
                rec?.release()
            } catch (releaseError: Exception) {
                Log.w(TAG, "Error releasing MediaRecorder after start failure", releaseError)
            }
            try {
                (outputFile ?: targetFile)?.delete()
            } catch (deleteError: Exception) {
                Log.w(TAG, "Error deleting temp audio file after start failure", deleteError)
            }
            recorder = null
            outputFile = null
            isRecording = false
        }
    }

    @Synchronized
    fun stopRecording(): File? {
        if (!isRecording) return null
        return try {
            try {
                recorder?.stop()
                Log.i(TAG, "Stopped voice recording. Output: ${outputFile?.absolutePath} (${outputFile?.length()} bytes)")
                val savedFile = outputFile
                outputFile = null
                savedFile
            } catch (e: Exception) {
                Log.e(TAG, "Error stopping recorder", e)
                try {
                    outputFile?.delete()
                } catch (_: Exception) {}
                outputFile = null
                null
            }
        } finally {
            try {
                recorder?.release()
            } catch (e: Exception) {
                Log.w(TAG, "Error releasing recorder", e)
            }
            recorder = null
            isRecording = false
        }
    }

    fun cancelRecording() {
        cancelRequested = true
        cancelInternal()
    }

    @Synchronized
    private fun cancelInternal() {
        try {
            recorder?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Exception stopping recorder during cancel: ${e.message}")
        } finally {
            try {
                recorder?.release()
            } catch (e: Exception) {
                Log.w(TAG, "Exception releasing recorder: ${e.message}")
            }
            recorder = null
            isRecording = false
            try {
                outputFile?.delete()
            } catch (e: Exception) {
                Log.w(TAG, "Exception deleting temp audio file: ${e.message}")
            }
            outputFile = null
            Log.i(TAG, "Cancelled voice recording")
        }
    }
}
