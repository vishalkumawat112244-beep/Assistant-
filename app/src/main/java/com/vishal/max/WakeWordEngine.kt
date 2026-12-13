package com.vishal.max

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class WakeWordEngine(
    private val context: Context,
    private val onWakeDetected: () -> Unit
) : RecognitionListener {

    private val handler = Handler(Looper.getMainLooper())
    private var model: Model? = null
    private var speechService: SpeechService? = null
    private var shouldListenWake = false
    private var lastTriggerMs = 0L

    fun start() {
        shouldListenWake = true
        if (model != null) {
            resumeWakeWord()
            return
        }
        MaxService.lastDebugStatus.value = "Vosk model load ho raha hai..."
        StorageService.unpack(
            context,
            "vosk-model-small-en-in-0.4",
            "model",
            { unpackedModel ->
                model = unpackedModel
                if (shouldListenWake) {
                    resumeWakeWord()
                }
            },
            { err ->
                MaxService.lastDebugStatus.value = "Vosk unpack error: ${err?.message}"
            }
        )
    }

    fun resumeWakeWord() {
        shouldListenWake = true
        val m = model ?: return
        stopWakeServiceInternal()
        try {
            // Indian-English Vosk model ke liye phonetic variants + [unk]
            val grammar = "[\"hey siri\", \"hey sri\", \"hey sree\", \"he siri\", \"siri\", \"sri\", \"[unk]\"]"
            val rec = Recognizer(m, 16000.0f, grammar)
            val svc = SpeechService(rec, 16000.0f)
            svc.startListening(this)
            speechService = svc
            MaxService.lastDebugStatus.value = "Mic Active: 'Hey Siri' sun raha hai"
        } catch (e: Exception) {
            MaxService.lastDebugStatus.value = "Mic busy/error: ${e.message}"
            scheduleRestart()
        }
    }

    fun muteWhileSpeaking() {
        shouldListenWake = false
        handler.removeCallbacksAndMessages(null)
        stopWakeServiceInternal()
    }

    fun stop() {
        shouldListenWake = false
        handler.removeCallbacksAndMessages(null)
        stopWakeServiceInternal()
        try {
            model?.close()
        } catch (_: Exception) {
        }
        model = null
    }

    private fun stopWakeServiceInternal() {
        try {
            speechService?.stop()
            speechService?.shutdown()
        } catch (_: Exception) {
        }
        speechService = null
    }

    private fun scheduleRestart() {
        if (!shouldListenWake) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            if (shouldListenWake && speechService == null) {
                resumeWakeWord()
            }
        }, 600L)
    }

    override fun onPartialResult(hypothesis: String?) {
        checkWakePhrase(hypothesis)
    }

    override fun onResult(hypothesis: String?) {
        checkWakePhrase(hypothesis)
    }

    override fun onFinalResult(hypothesis: String?) {
        checkWakePhrase(hypothesis)
    }

    override fun onError(exception: Exception?) {
        stopWakeServiceInternal()
        scheduleRestart()
    }

    override fun onTimeout() {
        stopWakeServiceInternal()
        scheduleRestart()
    }

    private fun checkWakePhrase(jsonText: String?) {
        if (jsonText.isNullOrBlank() || !shouldListenWake) return
        try {
            val obj = JSONObject(jsonText)
            val said = (obj.optString("partial", "") + " " + obj.optString("text", ""))
                .lowercase()
                .trim()

            val matched = said.contains("hey siri") ||
                said.contains("hey sri") ||
                said.contains("hey sree") ||
                said.contains("he siri") ||
                said.contains("siri") ||
                said.contains("sri")

            if (matched) {
                val now = System.currentTimeMillis()
                if (now - lastTriggerMs > 2000L) {
                    lastTriggerMs = now
                    shouldListenWake = false
                    stopWakeServiceInternal()
                    onWakeDetected()
                }
            }
        } catch (_: Exception) {
        }
    }

    suspend fun recordCommandAudio(maxDurationMs: Long = 3800L): ByteArray? = withContext(Dispatchers.IO) {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf, 3200)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize
            )
        } catch (_: Exception) {
            return@withContext null
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return@withContext null
        }

        val pcmOut = ByteArrayOutputStream()
        val buffer = ShortArray(bufSize / 2)
        var peakAmplitude = 0
        var heardSpeech = false
        var lastSpeechMs = System.currentTimeMillis()
        val startMs = System.currentTimeMillis()

        try {
            recorder.startRecording()
            while (System.currentTimeMillis() - startMs < maxDurationMs) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read > 0) {
                    var frameMax = 0
                    for (i in 0 until read) {
                        val v = abs(buffer[i].toInt())
                        if (v > frameMax) frameMax = v
                        if (v > peakAmplitude) peakAmplitude = v
                        pcmOut.write(buffer[i].toInt() and 0xFF)
                        pcmOut.write((buffer[i].toInt() shr 8) and 0xFF)
                    }
                    val now = System.currentTimeMillis()
                    if (frameMax > 480) {
                        heardSpeech = true
                        lastSpeechMs = now
                    } else if (heardSpeech && (now - lastSpeechMs) > 550L && (now - startMs) > 950L) {
                        break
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
        }

        if (peakAmplitude < 280 || pcmOut.size() < 2400) {
            return@withContext null
        }
        return@withContext pcmToWav(pcmOut.toByteArray(), sampleRate)
    }

    private fun pcmToWav(pcmData: ByteArray, sampleRate: Int): ByteArray {
        val totalDataLen = pcmData.size + 36
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)

        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(totalDataLen)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(pcmData.size)

        val out = ByteArray(44 + pcmData.size)
        System.arraycopy(header.array(), 0, out, 0, 44)
        System.arraycopy(pcmData, 0, out, 44, pcmData.size)
        return out
    }
}
