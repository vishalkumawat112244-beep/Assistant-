package com.vishal.max

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FileOutputStream

class WakeWordEngine(
    private val context: Context,
    private val onWakeWordDetected: () -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var model: Model? = null
    private var listenJob: Job? = null

    @Volatile
    private var paused = false

    @Volatile
    private var ignoreUntilMs = 0L

    @Volatile
    private var activeRecorder: AudioRecord? = null

    fun start() {
        if (listenJob?.isActive == true) return
        listenJob = scope.launch {
            val loadedModel = ensureModelLoaded() ?: return@launch
            runLoop(loadedModel)
        }
    }

    fun pause() {
        paused = true
        try {
            activeRecorder?.stop()
        } catch (_: Exception) {
        }
    }

    fun resume() {
        ignoreUntilMs = System.currentTimeMillis() + 700L
        paused = false
    }

    fun stop() {
        paused = true
        listenJob?.cancel()
        listenJob = null
        try {
            activeRecorder?.stop()
            activeRecorder?.release()
        } catch (_: Exception) {
        }
        activeRecorder = null
        try {
            model?.close()
        } catch (_: Exception) {
        }
        model = null
    }

    private fun ensureModelLoaded(): Model? {
        model?.let { return it }
        return try {
            val targetDir = File(context.filesDir, "vosk-model-en-us")
            if (!File(targetDir, "conf").exists()) {
                targetDir.deleteRecursively()
                copyAssetFolder("model-en-us", targetDir)
            }
            val m = Model(targetDir.absolutePath)
            model = m
            m
        } catch (_: Exception) {
            null
        }
    }

    private fun copyAssetFolder(assetPath: String, outDir: File) {
        val entries = context.assets.list(assetPath) ?: return
        if (entries.isEmpty()) {
            outDir.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                FileOutputStream(outDir).use { output ->
                    input.copyTo(output)
                }
            }
        } else {
            outDir.mkdirs()
            for (entry in entries) {
                copyAssetFolder("$assetPath/$entry", File(outDir, entry))
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runLoop(voskModel: Model) {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return

        val grammar = "[\"hey siri\", \"[unk]\"]"
        val recognizer = try {
            Recognizer(voskModel, sampleRate.toFloat(), grammar)
        } catch (_: Exception) {
            return
        }

        val buf = ShortArray(minBuf / 2)
        var lastTriggerMs = 0L

        try {
            while (scope.isActive) {
                if (paused) {
                    delay(120L)
                    continue
                }

                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    recorder.release()
                    delay(300L)
                    continue
                }

                activeRecorder = recorder
                recognizer.reset()

                try {
                    recorder.startRecording()
                    while (scope.isActive && !paused) {
                        val read = recorder.read(buf, 0, buf.size)
                        if (read > 0) {
                            val now = System.currentTimeMillis()
                            if (now < ignoreUntilMs) continue

                            val isFinal = recognizer.acceptWaveForm(buf, read)
                            val jsonStr = if (isFinal) recognizer.result else recognizer.partialResult
                            val text = extractText(jsonStr, isFinal)

                            if (matchesHeySiri(text) && (now - lastTriggerMs > 3000L)) {
                                lastTriggerMs = now
                                paused = true
                                onWakeWordDetected()
                                break
                            }
                        } else if (read < 0) {
                            break
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    try {
                        recorder.stop()
                    } catch (_: Exception) {
                    }
                    recorder.release()
                    activeRecorder = null
                }
            }
        } finally {
            recognizer.close()
        }
    }

    private fun extractText(jsonStr: String, isFinal: Boolean): String {
        return try {
            val obj = JSONObject(jsonStr)
            if (isFinal) obj.optString("text", "") else obj.optString("partial", "")
        } catch (_: Exception) {
            ""
        }
    }

    private fun matchesHeySiri(raw: String): Boolean {
        val clean = raw.lowercase().trim()
        if (clean.isEmpty() || clean == "[unk]") return false
        return clean.contains("hey siri")
    }
}
