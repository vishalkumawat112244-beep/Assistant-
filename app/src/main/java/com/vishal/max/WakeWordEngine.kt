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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

class WakeWordEngine(
    private val context: Context,
    private val onWakeWordDetected: () -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var model: Model? = null
    private var listenJob: Job? = null

    @Volatile
    private var mode = 0 // 0 = wake word ("hey siri"), 1 = muted (speaking), 2 = recording command WAV

    @Volatile
    private var ignoreUntilMs = 0L

    @Volatile
    private var audioDeferred: CompletableDeferred<ByteArray?>? = null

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
        audioDeferred?.complete(null)
        audioDeferred = null
        ignoreUntilMs = System.currentTimeMillis() + 500L
        mode = 0
    }

    /**
     * Usi chalte hue mic se Hindi + English command ki WAV audio record kare (bina kisi beep ke)
     */
    suspend fun recordCommandAudio(timeoutMs: Long = 8500L): ByteArray? {
        val def = CompletableDeferred<ByteArray?>()
        audioDeferred = def
        ignoreUntilMs = System.currentTimeMillis() + 100L
        mode = 2
        val result = withTimeoutOrNull(timeoutMs) {
            def.await()
        }
        audioDeferred = null
        mode = 1
        return result
    }

    fun stop() {
        mode = 1
        audioDeferred?.complete(null)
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

        // Vosk sirf wake-word "hey siri" ke liye chalega
        val wakeGrammar = "[\"hey siri\", \"[unk]\"]"
        val wakeRecognizer = try {
            Recognizer(voskModel, sampleRate.toFloat(), wakeGrammar)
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
            wakeRecognizer.close()
            recorder.release()
            return
        }

        val buf = ShortArray(minBuf / 2)
        var lastTriggerMs = 0L
        var lastMode = 0

        val pcmBuffer = ByteArrayOutputStream()
        var speechDetected = false
        var silenceMs = 0L
        var recordDurationMs = 0L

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
                    wakeRecognizer.reset()
                    pcmBuffer.reset()
                    speechDetected = false
                    silenceMs = 0L
                    recordDurationMs = 0L
                    lastMode = curMode
                }

                val now = System.currentTimeMillis()
                if (curMode == 1 || now < ignoreUntilMs) {
                    continue
                }

                if (curMode == 0) {
                    val isFinal = wakeRecognizer.acceptWaveForm(buf, read)
                    val jsonStr = if (isFinal) wakeRecognizer.result else wakeRecognizer.partialResult
                    val text = extractText(jsonStr, isFinal).lowercase().trim()

                    if (text.contains("hey siri") && (now - lastTriggerMs > 3000L)) {
                        lastTriggerMs = now
                        mode = 1
                        wakeRecognizer.reset()
                        onWakeWordDetected()
                    }
                } else if (curMode == 2) {
                    val chunkMs = (read * 1000L) / sampleRate
                    recordDurationMs += chunkMs

                    var sumSq = 0.0
                    val byteBuf = ByteBuffer.allocate(read * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until read) {
                        val s = buf[i]
                        sumSq += s.toDouble() * s.toDouble()
                        byteBuf.putShort(s)
                    }
                    pcmBuffer.write(byteBuf.array())

                    val rms = sqrt(sumSq / read)
                    if (rms > 200.0) {
                        speechDetected = true
                        silenceMs = 0L
                    } else {
                        silenceMs += chunkMs
                    }

                    // User ne bola aur ab 1.2s se chup hai -> WAV complete!
                    if (speechDetected && recordDurationMs >= 1600L && silenceMs >= 1200L) {
                        val wav = pcmToWav(pcmBuffer.toByteArray(), sampleRate)
                        mode = 1
                        audioDeferred?.complete(wav)
                    } else if (!speechDetected && recordDurationMs >= 5000L) {
                        // 5 second tak bilkul shanti rahi
                        mode = 1
                        audioDeferred?.complete(null)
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
            wakeRecognizer.close()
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

    private fun pcmToWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val totalDataLen = pcm.size + 36
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(totalDataLen)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray())
        header.putInt(pcm.size)

        val out = ByteArrayOutputStream(44 + pcm.size)
        out.write(header.array())
        out.write(pcm)
        return out.toByteArray()
    }
}
