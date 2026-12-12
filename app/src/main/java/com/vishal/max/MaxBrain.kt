package com.vishal.max

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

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

    suspend fun decideFromCapture(capture: CommandCapture, memoryContext: String): BrainDecision = withContext(Dispatchers.IO) {
        val lower = capture.matchedText.lowercase().trim()

        // 1. Instant offline app/device shortcuts
        if (lower.isNotEmpty()) {
            if (lower.contains("youtube")) {
                return@withContext BrainDecision(capture.matchedText, "open_app", "youtube", "", "ठीक है बॉस, यूट्यूब खोल रहा हूँ।")
            }
            if (lower.contains("whatsapp")) {
                return@withContext BrainDecision(capture.matchedText, "open_app", "whatsapp", "", "ठीक है बॉस, व्हाट्सएप खोल रहा हूँ।")
            }
            if (lower.contains("instagram")) {
                return@withContext BrainDecision(capture.matchedText, "open_app", "instagram", "", "ठीक है बॉस, इंस्टाग्राम खोल रहा हूँ।")
            }
            if (lower.contains("camera")) {
                return@withContext BrainDecision(capture.matchedText, "open_app", "camera", "", "ठीक है बॉस, कैमरा खोल रहा हूँ।")
            }
            if (lower.contains("settings")) {
                return@withContext BrainDecision(capture.matchedText, "open_app", "settings", "", "ठीक है बॉस, सेटिंग्स खोल रहा हूँ।")
            }
            if (lower.contains("chrome") || lower.contains("google")) {
                return@withContext BrainDecision(capture.matchedText, "open_app", "chrome", "", "ठीक है बॉस, क्रोम खोल रहा हूँ।")
            }
            if (lower.contains("flashlight") || lower.contains("torch")) {
                val state = if (lower.contains("off")) "off" else "on"
                val msg = if (state == "on") "ठीक है बॉस, फ्लैशलाइट चालू कर दी है।" else "ठीक है बॉस, फ्लैशलाइट बंद कर दी है।"
                return@withContext BrainDecision(capture.matchedText, "torch", state, "", msg)
            }
        }

        // 2. Baaki koi bhi Hindi/English sawal ya conversation -> Gemini 2.5 Flash Audio
        val wav = capture.wavBytes ?: return@withContext BrainDecision("", "silent", "", "", "")
        return@withContext askGeminiWithAudio(wav, memoryContext)
    }

    private fun askGeminiWithAudio(wavBytes: ByteArray, memoryContext: String): BrainDecision {
        val apiKey = BuildConfig.GEMINI_API_KEY.trim()
        if (apiKey.isBlank()) {
            return BrainDecision("API Key Missing", "chat", "", "", "बॉस, जेमिनी एपीआई की सेट नहीं है।")
        }

        val b64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val inlineData = JSONObject().apply {
            put("mime_type", "audio/wav")
            put("data", b64Audio)
        }
        val audioPart = JSONObject().apply { put("inline_data", inlineData) }

        val prompt = """
$memoryContext

Is audio mein user (Boss) ne jo kaha hai use dhyan se suno (chahe Hindi mein ho ya English mein, jaise "Hello kya kar rahe ho", "Aaj ka mausam", "YouTube par Arijit Singh ke gaane chalao", etc.) aur SIRF ek valid JSON object return karo (bina ```json markdown ke):
{
  "user_said": "user ne jo bola uska saaf text",
  "action": "open_app | youtube_search | google_search | call | whatsapp | torch | settings | chat",
  "target": "app ka naam, ya search query, ya phone number, ya on/off",
  "extra": "agar whatsapp message ho toh yahan likho, warna khali chhodo",
  "reply": "Devanagari Hindi mein chhota (1-2 line) aur natural jawab, user ko बॉस bulao. English shabdon ko bhi Hindi Devanagari mein likho."
}
        """.trimIndent()

        val textPart = JSONObject().apply { put("text", prompt) }
        val parts = JSONArray().apply {
            put(audioPart)
            put(textPart)
        }
        val content = JSONObject().apply { put("parts", parts) }
        val contents = JSONArray().apply { put(content) }

        val sysPart = JSONObject().apply {
            put(
                "text",
                "तुम मैक्स हो, एक दोस्ताना और स्मार्ट इंडियन एआई फोन असिस्टेंट। हमेशा वैलिड JSON में ही जवाब दो।"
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

        return try {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return BrainDecision(
                        userSaid = "Gemini Error ${resp.code}",
                        action = "chat",
                        target = "",
                        extra = raw.take(120),
                        reply = "बॉस, जेमिनी एपीआई से एरर कोड ${resp.code} आया है, कृपया नई एपीआई की चेक करें।"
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

                parseDecision(rawText)
            }
        } catch (e: Exception) {
            BrainDecision("Network Error", "chat", "", e.message.orEmpty(), "बॉस, इंटरनेट कनेक्शन चेक करें।")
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
                reply = obj.optString("reply", "ठीक है बॉस।")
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
}
