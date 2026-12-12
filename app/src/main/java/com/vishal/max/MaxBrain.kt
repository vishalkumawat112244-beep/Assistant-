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
import kotlinx.coroutines.delay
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

data class BrainDecision(
    val userSaid: String,
    val action: String,
    val target: String,
    val extra: String,
    val reply: String
)

class MaxBrain(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val voiceIds = listOf(
        "95d51f79-c397-46f9-b49a-23763d3eaa2d",
        "3b554273-4299-48b9-9aaf-eefd438e3941",
        "694f9389-aac1-45b6-b726-9d9369183238"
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
    suspend fun recordCommandWavSilent(): ByteArray? = withContext(Dispatchers.IO) {
        // Wake-word AudioRecord ko poori tarah release hone ke liye 450ms pause
        delay(450L)

        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return@withContext null

        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.DEFAULT
        )

        var recorder: AudioRecord? = null
        for (attempt in 1..3) {
            for (src in sources) {
                val r = AudioRecord(
                    src,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (r.state == AudioRecord.STATE_INITIALIZED) {
                    recorder = r
                    break
                } else {
                    r.release()
                }
            }
            if (recorder != null) break
            delay(250L)
        }

        val activeRec = recorder ?: return@withContext null

        val pcmOut = ByteArrayOutputStream()
        val buf = ShortArray(minBuf / 2)
        var speechDetected = false
        var silenceMs = 0L
        var totalMs = 0L
        val minRecordMs = 3000L
        val maxTotalMs = 8500L
        val stopAfterSilenceMs = 1100L

        try {
            activeRec.startRecording()
            while (isActive && totalMs < maxTotalMs) {
                val read = activeRec.read(buf, 0, buf.size)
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
                    if (rms > 150.0) {
                        speechDetected = true
                        silenceMs = 0L
                    } else {
                        silenceMs += chunkMs
                    }

                    if (totalMs >= minRecordMs && speechDetected && silenceMs >= stopAfterSilenceMs) {
                        break
                    }
                    if (totalMs >= 4200L && !speechDetected) {
                        break
                    }
                } else if (read < 0) {
                    break
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                activeRec.stop()
            } catch (_: Exception) {
            }
            activeRec.release()
        }

        val pcmBytes = pcmOut.toByteArray()
        if (pcmBytes.size < 3200) return@withContext null
        return@withContext pcmToWav(pcmBytes, sampleRate)
    }

    suspend fun thinkWithAudio(wavBytes: ByteArray, memoryContext: String): BrainDecision = withContext(Dispatchers.IO) {
        val apiKey = BuildConfig.GEMINI_API_KEY.trim()
        if (apiKey.isBlank()) {
            return@withContext BrainDecision(
                userSaid = "API Key Missing",
                action = "chat",
                target = "",
                extra = "",
                reply = "बॉस, जेमिनी एपीआई की सेट नहीं है।"
            )
        }

        val b64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)

        val inlineData = JSONObject().apply {
            put("mime_type", "audio/wav")
            put("data", b64Audio)
        }
        val audioPart = JSONObject().apply { put("inline_data", inlineData) }

        val instruction = """
$memoryContext

Is audio mein user (Boss) ne jo kaha hai use dhyan se suno aur SIRF ek valid JSON object return karo (bina ```json markdown ke).
JSON format:
{
  "user_said": "user ne jo bola uska saaf text",
  "action": "open_app | youtube_search | google_search | call | whatsapp | torch | settings | chat",
  "target": "app ka naam (jaise youtube, whatsapp, instagram, camera), ya search query, ya phone number, ya on/off",
  "extra": "agar whatsapp message ho toh yahan likho, warna khali chhodo",
  "reply": "Devanagari Hindi mein chhota (1-2 line) aur natural jawab, user ko बॉस bulao. English shabdon ko bhi Hindi Devanagari mein likho."
}

Examples:
- "Open WhatsApp" / "WhatsApp kholo" -> {"user_said":"Open WhatsApp","action":"open_app","target":"whatsapp","extra":"","reply":"ठीक है बॉस, व्हाट्सएप खोल रहा हूँ।"}
- "Open YouTube" / "YouTube kholo" -> {"user_said":"Open YouTube","action":"open_app","target":"youtube","extra":"","reply":"ठीक है बॉस, यूट्यूब खोल रहा हूँ।"}
- "YouTube par Arijit Singh ke gaane chalao" -> {"user_said":"YouTube par Arijit Singh ke gaane chalao","action":"youtube_search","target":"Arijit Singh songs","extra":"","reply":"ठीक है बॉस, यूट्यूब पर अरिजीत सिंह के गाने चला रहा हूँ।"}
- "Tum kya kar sakti ho" -> {"user_said":"Tum kya kar sakti ho","action":"chat","target":"","extra":"","reply":"बॉस, मैं आपके लिए ऐप्स खोल सकती हूँ, यूट्यूब पर गाने चला सकती हूँ, सर्च कर सकती हूँ और आपके हर सवाल का जवाब दे सकती हूँ।"}
        """.trimIndent()

        val textPart = JSONObject().apply { put("text", instruction) }
        val parts = JSONArray().apply {
            put(audioPart)
            put(textPart)
        }
        val content = JSONObject().apply { put("parts", parts) }
        val contents = JSONArray().apply { put(content) }

        val sysPart = JSONObject().apply {
            put(
                "text",
                "तुम मैक्स हो, एक स्मार्ट इंडियन एआई फोन असिस्टेंट। हमेशा वैलिड JSON में ही जवाब दो।"
            )
        }
        val sysInst = JSONObject().apply { put("parts", JSONArray().put(sysPart)) }

        val bodyJson = JSONObject().apply {
            put("system_instruction", sysInst)
            put("contents", contents)
        }

        val url = "[https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey](https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey)"
        val req = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        try {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val code = resp.code
                    return@withContext BrainDecision(
                        userSaid = "Gemini Error $code",
                        action = "chat",
                        target = "",
                        extra = raw.take(120),
                        reply = "बॉस, जेमिनी एपीआई से एरर कोड $code आया है।"
                    )
                }
                val root = JSONObject(raw)
                val rawText = root.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text", "")
                    .orEmpty()
                    .trim()

                return@withContext parseDecision(rawText)
            }
        } catch (e: Exception) {
            return@withContext BrainDecision(
                userSaid = "Network Error",
                action = "chat",
                target = "",
                extra = e.message.orEmpty(),
                reply = "बॉस, इंटरनेट कनेक्शन में दिक्कत आ रही है।"
            )
        }
    }

    private fun parseDecision(rawText: String): BrainDecision {
        val cleaned = rawText
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        return try {
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            val jsonStr = if (start >= 0 && end > start) cleaned.substring(start, end + 1) else cleaned
            val obj = JSONObject(jsonStr)
            BrainDecision(
                userSaid = obj.optString("user_said", "Voice command").ifBlank { "Voice command" },
                action = obj.optString("action", "chat"),
                target = obj.optString("target", ""),
                extra = obj.optString("extra", ""),
                reply = obj.optString("reply", "ठीक है बॉस。")
            )
        } catch (_: Exception) {
            BrainDecision("Voice command", "chat", "", "", cleaned.ifEmpty { "बॉस, फिर से बोलिए।" })
        }
    }

    private fun fetchCartesiaPcm(text: String): ByteArray? {
        val apiKey = BuildConfig.CARTESIA_API_KEY.trim()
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
