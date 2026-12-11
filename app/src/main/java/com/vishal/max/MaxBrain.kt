package com.vishal.max

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

class MaxBrain(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    // Verified Cartesia Voice IDs (Pehli Hindi/Multilingual, doosri backup)
    private val voiceIds = listOf(
        "95d51f79-c397-46f9-b49a-23763d3eaa2d", // Arushi (Indian Hindi Female)
        "3b554273-4299-48b9-9aaf-eefd438e3941", // Indian Lady (Hindi/English)
        "694f9389-aac1-45b6-b726-9d9369183238"  // Fallback Multilingual
    )

    private var currentTrack: AudioTrack? = null

    fun stopSpeaking() {
        try {
            currentTrack?.pause()
            currentTrack?.flush()
            currentTrack?.release()
        } catch (_: Exception) {
        }
        currentTrack = null
    }

    suspend fun speakGreeting() = withContext(Dispatchers.IO) {
        val cacheFile = File(context.cacheDir, "max_greeting_hi_v3.pcm")
        if (cacheFile.exists() && cacheFile.length() > 1000) {
            playPcm(cacheFile.readBytes())
            return@withContext
        }
        val pcm = fetchCartesiaPcm("बताओ बॉस, क्या करना है?")
        if (pcm != null && pcm.size > 1000) {
            cacheFile.writeBytes(pcm)
            playPcm(pcm)
        }
    }

    suspend fun speakText(text: String) = withContext(Dispatchers.IO) {
        val clean = text
            .replace("*", "")
            .replace("#", "")
            .replace("`", "")
            .trim()
        if (clean.isEmpty()) return@withContext
        val pcm = fetchCartesiaPcm(clean) ?: return@withContext
        playPcm(pcm)
    }

    @SuppressLint("MissingPermission")
    suspend fun recordCommandWav(): ByteArray? = withContext(Dispatchers.IO) {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return@withContext null

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2
        )

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return@withContext null
        }

        val pcmOut = ByteArrayOutputStream()
        val buf = ShortArray(minBuf / 2)
        var speechDetected = false
        var silenceMs = 0L
        var totalMs = 0L
        val maxTotalMs = 12000L
        val maxWaitStartMs = 5500L
        val stopAfterSilenceMs = 1300L

        try {
            recorder.startRecording()
            while (isActive && totalMs < maxTotalMs) {
                val read = recorder.read(buf, 0, buf.size)
                if (read > 0) {
                    val chunkMs = (read * 1000L) / sampleRate
                    totalMs += chunkMs

                    var sumSq = 0.0
                    val byteBuf = ByteBuffer.allocate(read * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until read) {
                        val s = buf[i]
                        sumSq += s.toDouble() * s.toDouble()
                        byteBuf.putShort(s)
                    }
                    pcmOut.write(byteBuf.array())

                    val rms = sqrt(sumSq / read)
                    if (rms > 650.0) {
                        speechDetected = true
                        silenceMs = 0L
                    } else {
                        silenceMs += chunkMs
                    }

                    if (speechDetected && silenceMs >= stopAfterSilenceMs) {
                        break
                    }
                    if (!speechDetected && totalMs >= maxWaitStartMs) {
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

        if (!speechDetected) return@withContext null
        val pcmBytes = pcmOut.toByteArray()
        if (pcmBytes.size < 3200) return@withContext null
        return@withContext pcmToWav(pcmBytes, sampleRate)
    }

    suspend fun askGeminiWithAudio(wavBytes: ByteArray): String = withContext(Dispatchers.IO) {
        val apiKey = BuildConfig.GEMINI_API_KEY
        if (apiKey.isBlank()) {
            return@withContext "बॉस, जेमिनी एपीआई की सेट नहीं है।"
        }

        val b64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)

        val inlineData = JSONObject().apply {
            put("mime_type", "audio/wav")
            put("data", b64Audio)
        }
        val audioPart = JSONObject().apply { put("inline_data", inlineData) }
        val textPart = JSONObject().apply {
            put(
                "text",
                "User ne yeh voice command di hai. Iska seedha, chhota (1 se 2 line) aur natural Hindi (Devanagari script mein) jawab do. User ko बॉस bula sakte ho. English shabdon ko bhi Hindi Devanagari mein likho taaki voice engine saaf bole. Markdown symbols (*, #) mat lagao."
            )
        }

        val parts = JSONArray().apply {
            put(audioPart)
            put(textPart)
        }
        val content = JSONObject().apply { put("parts", parts) }
        val contents = JSONArray().apply { put(content) }

        val sysPart = JSONObject().apply {
            put(
                "text",
                "तुम मैक्स हो, एक स्मार्ट और फ्रेंडली इंडियन एआई वॉइस असिस्टेंट। जवाब हमेशा देवनागरी हिंदी में, छोटा और बोलने लायक दो।"
            )
        }
        val sysInst = JSONObject().apply { put("parts", JSONArray().put(sysPart)) }

        val bodyJson = JSONObject().apply {
            put("system_instruction", sysInst)
            put("contents", contents)
        }

        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey"
        val req = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        try {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext "माफ करना बॉस, अभी जवाब नहीं मिल पाया।"
                }
                val root = JSONObject(raw)
                val reply = root.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text", "")
                    .orEmpty()
                    .trim()
                return@withContext if (reply.isNotEmpty()) reply else "बॉस, मैं समझ नहीं पाया, फिर से बोलिए।"
            }
        } catch (_: Exception) {
            return@withContext "इंटरनेट कनेक्शन चेक करो बॉस।"
        }
    }

    private fun fetchCartesiaPcm(text: String): ByteArray? {
        val apiKey = BuildConfig.CARTESIA_API_KEY
        if (apiKey.isBlank()) return null

        for (id in voiceIds) {
            val pcm = callCartesiaSingleVoice(apiKey, id, text)
            if (pcm != null && pcm.size > 1000) {
                return pcm
            }
        }
        return null
    }

    private fun callCartesiaSingleVoice(apiKey: String, id: String, text: String): ByteArray? {
        val voiceObj = JSONObject().apply {
            put("mode", "id")
            put("id", id)
        }
        val outFormat = JSONObject().apply {
            put("container", "raw")
            put("encoding", "pcm_s16le")
            put("sample_rate", 24000)
        }
        val payload = JSONObject().apply {
            put("model_id", "sonic-3")
            put("transcript", text)
            put("voice", voiceObj)
            put("output_format", outFormat)
            put("language", "hi")
        }

        val req = Request.Builder()
            .url("https://api.cartesia.ai/tts/bytes")
            .addHeader("X-API-Key", apiKey)
            .addHeader("Cartesia-Version", "2024-11-13")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.bytes()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun playPcm(pcm: ByteArray) {
        stopSpeaking()
        val sampleRate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuf, pcm.size)

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        val track = AudioTrack(
            attrs,
            format,
            bufferSize,
            AudioTrack.MODE_STATIC,
            AudioManager.AUDIO_SESSION_ID_GENERATE
        )
        currentTrack = track
        track.write(pcm, 0, pcm.size)
        track.play()

        val durationMs = (pcm.size / 2L) * 1000L / sampleRate
        try {
            Thread.sleep(durationMs + 150L)
        } catch (_: InterruptedException) {
        }
        stopSpeaking()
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
