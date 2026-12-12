package com.vishal.max

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
    private var mode = 0 // 0 = wake word, 1 = muted, 2 = listening command

    @Volatile
    private var ignoreUntilMs = 0L

    @Volatile
    private var commandDeferred: CompletableDeferred<String>? = null

    fun start() {
        if (listenJob?.isActive == true) return
        listenJob = scope.launch {
            val loadedModel = ensureModelLoaded() ?: return@launch
            runLoop(loadedModel)
        }
    }

    fun muteWhileSpeaking() {
        mode = 1
    }

    fun resumeWakeWord() {
        commandDeferred?.complete("")
        commandDeferred = null
        ignoreUntilMs = System.currentTimeMillis() + 500L
        mode = 0
    }

    suspend fun listenCommand(timeoutMs: Long = 6500L): String {
        val def = CompletableDeferred<String>()
        commandDeferred = def
        ignoreUntilMs = System.currentTimeMillis() + 100L
        mode = 2
        val result = withTimeoutOrNull(timeoutMs) {
            def.await()
        }.orEmpty().trim()
        commandDeferred = null
        mode = 1
        return result
    }

    fun stop() {
        mode = 1
        commandDeferred?.complete("")
        listenJob?.cancel()
        listenJob = null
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

        // Single lightweight grammar recognizer (low RAM, fast, accurate)
        val grammar = """
            [
              "hey siri",
              "open youtube",
              "open whatsapp",
              "open instagram",
              "open camera",
              "open settings",
              "open chrome",
              "open google",
              "flashlight on",
              "flashlight off",
              "torch on",
              "torch off",
              "what can you do",
              "who are you",
              "what is the weather",
              "what time is it",
              "play songs on youtube",
              "[unk]"
            ]
        """.trimIndent()

        val recognizer = try {
            Recognizer(voskModel, sampleRate.toFloat(), grammar)
        } catch (_: Exception) {
            return
        }

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2
        )

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recognizer.close()
            recorder.release()
            return
        }

        val buf = ShortArray(minBuf / 2)
        var lastTriggerMs = 0L
        var lastMode = 0
        var latestPartial = ""
        var lastChangeMs = 0L

        try {
            recorder.startRecording()
            while (scope.isActive) {
                val read = recorder.read(buf, 0, buf.size)
                if (read <= 0) {
                    delay(20L)
                    continue
                }

                val curMode = mode
                if (curMode != lastMode) {
                    recognizer.reset()
                    latestPartial = ""
                    lastChangeMs = 0L
                    lastMode = curMode
                }

                val now = System.currentTimeMillis()
                if (curMode == 1 || now < ignoreUntilMs) {
                    continue
                }

                val isFinal = recognizer.acceptWaveForm(buf, read)
                val jsonStr = if (isFinal) recognizer.result else recognizer.partialResult
                val rawText = extractText(jsonStr, isFinal).lowercase().trim()
                val text = rawText.replace("[unk]", "").trim()

                if (curMode == 0) {
                    if (text.contains("hey siri") && (now - lastTriggerMs > 3000L)) {
                        lastTriggerMs = now
                        mode = 1
                        recognizer.reset()
                        onWakeWordDetected()
                    }
                } else if (curMode == 2) {
                    if (isFinal && text.isNotEmpty() && !text.contains("hey siri")) {
                        mode = 1
                        commandDeferred?.complete(text)
                    } else if (text.isNotEmpty() && !text.contains("hey siri")) {
                        if (text != latestPartial) {
                            latestPartial = text
                            lastChangeMs = now
                        }
                        if (now - lastChangeMs > 1000L) {
                            mode = 1
                            commandDeferred?.complete(latestPartial)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                recorder.stop()
            } catch (_: Exception) {
            }
            recorder.release()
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
}
