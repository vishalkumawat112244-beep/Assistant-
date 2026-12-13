package com.vishal.max

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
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

    private var model: Model? = null
    private var speechService: SpeechService? = null
    private var isListeningWake = false
    private var lastTriggerMs = 0L

    fun start() {
        if (model != null) {
            resumeWakeWord()
            return
        }
        StorageService.unpack(
            context,
            "vosk-model-small-en-in-0.4",
            "model",
            { unpackedModel ->
                model = unpackedModel
                resumeWakeWord()
            },
            { _ ->
            }
        )
    }

    fun resumeWakeWord() {
        val m = model ?: return
        if (isListeningWake && speechService != null) return
        stopWakeServiceOnly()
        try {
            val grammar = "[\"hey siri\", \"siri\", \"max\", \"[unk]\"]"
            val rec = Recognizer(m, 16000.0f, grammar)
            val svc = SpeechService(rec, 16000.0f)
            svc.startListening(this)
            speechService = svc
            isListeningWake = true
        } catch (_: Exception) {
            isListeningWake = false
        }
    }

    fun muteWhileSpeaking() {
        stopWakeServiceOnly()
    }

    fun stop() {
        stopWakeServiceOnly()
        try {
            model?.close()
        } catch (_: Exception) {
        }
        model = null
    }

    private fun stopWakeServiceOnly() {
        isListeningWake = false
        try {
            speechService?.stop()
            speechService?.shutdown()
        } catch (_: Exception) {
        }
        speechService = null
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
        isListeningWake = false
    }

    override fun onTimeout() {
        if (isListeningWake) {
            resumeWakeWord()
        }
    }

    private fun checkWakePhrase(jsonText: String?) {
        if (jsonText.isNullOrBlank()) return
        try {
            val obj = JSONObject(jsonText)
            val said = (obj.optString("partial", "") + " " + obj.optString("text", "")).lowercase()
            if (said.contains("hey siri") || said.contains("siri")) {
                val now = System.currentTimeMillis()
                if (now - lastTriggerMs > 2500L) {
                    lastTriggerMs = now
                    stopWakeServiceOnly()
                    onWakeDetected()
                }
            }
        } catch (_: Exception) {
        }
    }

    suspend fun recordCommandAudio(maxDurationMs: Long = 4500L): ByteArray? = withContext(Dispatchers.IO) {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf, 4096)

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
                    if (frameMax > 520) {
                        heardSpeech = true
                        lastSpeechMs = now
                    } else if (heardSpeech && (now - lastSpeechMs) > 850L && (now - startMs) > 1300L) {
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

        if (peakAmplitude < 320 || pcmOut.size() < 3200) {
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
