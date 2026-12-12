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
    private var mode = 0 // 0 = wake word, 1 = muted (speaking), 2 = listening command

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

    /**
     * Jab Max khud bol raha ho tab mic mute rakho taaki apni awaaz na sune
     */
    fun muteWhileSpeaking() {
        mode = 1
    }

    /**
     * Wapas "Hey Siri" sunne ke mode mein aao
     */
    fun resumeWakeWord() {
        commandDeferred?.complete("")
        commandDeferred = null
        ignoreUntilMs = System.currentTimeMillis() + 600L
        mode = 0
    }

    /**
     * Isi chalte hue mic se user ki command sune (bina mic restart kiye, bina beep ke)
     */
    suspend fun listenCommand(timeoutMs: Long = 7500L): String {
        val def = CompletableDeferred<String>()
        commandDeferred = def
        ignoreUntilMs = System.currentTimeMillis() + 150L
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

        val wakeGrammar = "[\"hey siri\", \"[unk]\"]"
        val wakeRec = try {
            Recognizer(voskModel, sampleRate.toFloat(), wakeGrammar)
        } catch (_: Exception) {
            return
        }

        val cmdRec = try {
            Recognizer(voskModel, sampleRate.toFloat())
        } catch (_: Exception) {
            wakeRec.close()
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
            wakeRec.close()
            cmdRec.close()
            recorder.release()
            return
        }

        val buf = ShortArray(minBuf / 2)
        var lastTriggerMs = 0L
        var lastMode = 0
        var latestPartial = ""
        var speechStartedMs = 0L
        var lastPartialChangeMs = 0L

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
                    wakeRec.reset()
                    cmdRec.reset()
                    latestPartial = ""
                    speechStartedMs = 0L
                    lastPartialChangeMs = 0L
                    lastMode = curMode
                }

                val now = System.currentTimeMillis()
                if (curMode == 1 || now < ignoreUntilMs) {
                    continue
                }

                if (curMode == 0) {
                    // MODE 0: Sirf "hey siri" wake-word suno
                    val isFinal = wakeRec.acceptWaveForm(buf, read)
                    val jsonStr = if (isFinal) wakeRec.result else wakeRec.partialResult
                    val text = extractText(jsonStr, isFinal).lowercase().trim()

                    if (text.contains("hey siri") && (now - lastTriggerMs > 3000L)) {
                        lastTriggerMs = now
                        mode = 1
                        wakeRec.reset()
                        onWakeWordDetected()
                    }
                } else if (curMode == 2) {
                    // MODE 2: User ki poori command suno
                    val isFinal = cmdRec.acceptWaveForm(buf, read)
                    if (isFinal) {
                        val finalText = extractText(cmdRec.result, true).trim()
                        val chosen = finalText.ifBlank { latestPartial }
                        if (chosen.isNotBlank()) {
                            mode = 1
                            commandDeferred?.complete(chosen)
                        }
                    } else {
                        val p = extractText(cmdRec.partialResult, false).trim()
                        if (p.isNotEmpty() && p != latestPartial) {
                            latestPartial = p
                            if (speechStartedMs == 0L) speechStartedMs = now
                            lastPartialChangeMs = now
                        }
                        // Agar user ne bolna shuru kiya aur 1.3s se chup hai toh turant bhej do
                        if (latestPartial.isNotEmpty() && (now - lastPartialChangeMs > 1300L)) {
                            val chosen = latestPartial
                            mode = 1
                            commandDeferred?.complete(chosen)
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
            wakeRec.close()
            cmdRec.close()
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
