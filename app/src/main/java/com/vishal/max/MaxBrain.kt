package com.vishal.max

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class BrainStep(
    val action: String,
    val target: String,
    val extra: String
)

data class BrainDecision(
    val userSaid: String,
    val action: String,
    val target: String,
    val extra: String,
    val reply: String,
    val steps: List<BrainStep> = emptyList()
)

class MaxBrain(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val voiceIds = listOf(
        "4459a9a5-69d6-4680-b970-e13dc51845b6",
        "95d51f79-c397-46f9-b49a-23763d3eaa2d",
        "3b554273-4299-48b9-9aaf-eefd438e3941"
    )

    private var currentTrack: AudioTrack? = null

    private fun getGroqKey(): String {
        val raw = BuildConfig.GROQ_API_KEY.trim()
        return if (raw.startsWith("Gsk_")) "gsk_" + raw.substring(4) else raw
    }

    fun stopSpeaking() {
        try {
            currentTrack?.pause()
            currentTrack?.flush()
            currentTrack?.release()
        } catch (_: Exception) {
        }
        currentTrack = null
    }

    fun playInstantWakeBeep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 85)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 130)
            Thread.sleep(150L)
            tg.release()
        } catch (_: Exception) {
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

    suspend fun thinkWithGroqAudio(wavBytes: ByteArray, memoryContext: String): BrainDecision = withContext(Dispatchers.IO) {
        val apiKey = getGroqKey()
        if (apiKey.isBlank()) {
            return@withContext BrainDecision(
                userSaid = "Groq Key Missing",
                action = "chat",
                target = "",
                extra = "",
                reply = "बॉस, गिटहब सीक्रेट्स में ग्रोक एपीआई की सेट नहीं है।"
            )
        }

        val transcript = transcribeWithGroqWhisper(apiKey, wavBytes)
        if (transcript.startsWith("ERR_")) {
            return@withContext BrainDecision(
                userSaid = transcript,
                action = "chat",
                target = "",
                extra = "",
                reply = "बॉस, ग्रोक सर्वर एरर $transcript आया है।"
            )
        }
        if (transcript.isBlank()) {
            return@withContext BrainDecision("", "silent", "", "", "")
        }

        // Pehle Hindi app names ("यूट्यूब", "वाट्सएप", "सौपसी") ko English mein badlo!
        val normalized = normalizeHindiAppTerms(transcript)

        // 1. Instant local command check (0ms LLM delay)
        val fast = tryFastLocalCommand(transcript, normalized)
        if (fast != null) {
            return@withContext fast
        }

        // 2. Direct Autonomous Agent routing (ek hi fast loop mein poora kaam)
        val directStep = BrainStep("screen_agent", normalized, "")
        return@withContext BrainDecision(
            userSaid = transcript,
            action = "screen_agent",
            target = normalized,
            extra = "",
            reply = "हो गया बॉस!",
            steps = listOf(directStep)
        )
    }

    private fun normalizeHindiAppTerms(raw: String): String {
        return raw
            .replace("सौप सी", "Shopsy")
            .replace("सौपसी", "Shopsy")
            .replace("शॉपी", "Shopsy")
            .replace("मीशो", "Meesho")
            .replace("फ्लिपकार्ट", "Flipkart")
            .replace("अमेज़न", "Amazon")
            .replace("अमेजन", "Amazon")
            .replace("इंस्टाग्राम", "Instagram")
            .replace("वाट्सएप", "WhatsApp")
            .replace("व्हाट्सएप", "WhatsApp")
            .replace("यूट्यूब", "YouTube")
            .replace("यूटूब", "YouTube")
            .replace("प्ले स्टोर", "Play Store")
            .replace("जाय जड़ अचीवर", "ZArchiver")
            .replace("जेड अचीवर", "ZArchiver")
            .replace("गैलरी", "Gallery")
            .replace("कैमरा", "Camera")
            .replace("सेटिंग्स", "Settings")
            .replace("सेटिंग", "Settings")
            .replace("क्रोम", "Chrome")
            .replace("ब्लेक", "Black")
            .replace("ब्लैक", "Black")
    }

    private fun tryFastLocalCommand(originalText: String, normalizedText: String): BrainDecision? {
        val lower = normalizedText.lowercase().trim()
            .replace(".", "")
            .replace(",", "")
            .replace("?", "")

        val isMulti = lower.contains("aur") || lower.contains("phir") || lower.contains("split") ||
            lower.contains("follow") || lower.contains("status") || lower.contains("download") ||
            lower.contains("search") || lower.contains("और") || lower.contains("फिर") ||
            lower.contains("सर्च") || lower.contains("फॉलो") || lower.contains("सेम टैम") ||
            lower.contains("एक साथ") || lower.contains("कॉल") || lower.contains("call")

        if (!isMulti) {
            if (lower == "home" || lower == "home screen" || lower.contains("home par") || lower.contains("होम")) {
                return BrainDecision(originalText, "nav_home", "", "", "होम स्क्रीन आ गई बॉस!")
            }
            if (lower == "back" || lower == "back karo" || lower.contains("peeche") || lower.contains("बैक") || lower.contains("पीछे")) {
                return BrainDecision(originalText, "nav_back", "", "", "बैक कर दिया बॉस!")
            }
            if (lower.contains("recent")) {
                return BrainDecision(originalText, "nav_recents", "", "", "रीसेंट ऐप्स खोल दिए बॉस!")
            }
            if (lower.contains("scroll") || lower.contains("swipe") || lower.contains("स्क्रॉल")) {
                val dir = when {
                    lower.contains("up") || lower.contains("upar") || lower.contains("ऊपर") -> "up"
                    else -> "down"
                }
                return BrainDecision(originalText, "scroll", dir, "", "स्क्रॉल कर दिया बॉस!")
            }
            if (lower.contains("wi-fi") || lower.contains("wifi") || lower.contains("वाई-फाई") || lower.contains("वाईफाई")) {
                val state = if (lower.contains("off") || lower.contains("band") || lower.contains("बंद")) "off" else "on"
                return BrainDecision(originalText, "wifi", state, "", if (state == "on") "वाई-फाई ऑन कर दिया बॉस!" else "वाई-फाई बंद कर दिया बॉस!")
            }
            if (lower.contains("bluetooth") || lower.contains("ब्लूटूथ")) {
                val state = if (lower.contains("off") || lower.contains("band") || lower.contains("बंद")) "off" else "on"
                return BrainDecision(originalText, "bluetooth", state, "", if (state == "on") "ब्लूटूथ ऑन कर दिया बॉस!" else "ब्लूटूथ बंद कर दिया बॉस!")
            }
            if (lower.contains("mobile data") || lower.contains("internet") || lower.contains("डेटा")) {
                val state = if (lower.contains("off") || lower.contains("band") || lower.contains("बंद")) "off" else "on"
                return BrainDecision(originalText, "mobile_data", state, "", "मोबाइल डेटा सेट कर दिया बॉस!")
            }
            if (lower.contains("volume") || lower.contains("वॉल्यूम") || lower.contains("आवाज")) {
                val dir = if (lower.contains("kam") || lower.contains("down") || lower.contains("low") || lower.contains("कम")) "down" else "up"
                return BrainDecision(originalText, "volume", dir, "", "आवाज़ एडजस्ट कर दी बॉस!")
            }
            if (lower.contains("flashlight") || lower.contains("torch") || lower.contains("टॉर्च") || lower.contains("फ्लैशलाइट")) {
                val off = lower.contains("off") || lower.contains("band") || lower.contains("बंद")
                return BrainDecision(originalText, "torch", if (off) "off" else "on", "", if (off) "फ्लैशलाइट बंद कर दी बॉस!" else "फ्लैशलाइट जला दी बॉस!")
            }
            if (lower.contains("read screen") || lower.contains("screen padh") || lower.contains("screen par kya") || lower.contains("स्क्रीन") || lower.contains("पढ़")) {
                return BrainDecision(originalText, "read_screen", "", "", "")
            }
            if (lower.contains("kholo") || lower.contains("open") || lower.contains("chalao") || lower.contains("खोलो") || lower.contains("चलाओ") || lower.contains("ओपन")) {
                val cleanApp = normalizedText
                    .replace("open", "", true)
                    .replace("kholo", "", true)
                    .replace("chalao", "", true)
                    .replace("karo", "", true)
                    .replace("ओपन", "")
                    .replace("खोलो", "")
                    .replace("चलाओ", "")
                    .replace("करो", "")
                    .replace(".", "")
                    .trim()
                if (cleanApp.length in 2..28) {
                    return BrainDecision(originalText, "open_app", cleanApp, "", "$cleanApp खोल दिया बॉस!")
                }
            }
        }
        return null
    }

    fun summarizeScreenTextInHindi(rawScreenText: String): String {
        val apiKey = getGroqKey()
        if (apiKey.isBlank()) return "बॉस, स्क्रीन पर यह लिखा है: ${rawScreenText.take(160)}"

        val chatUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.groq.com")
            .addPathSegment("openai")
            .addPathSegment("v1")
            .addPathSegment("chat")
            .addPathSegment("completions")
            .build()

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", "Tum Max ho. Screen par dikh raha raw text 2 chhoti Devanagari Hindi lines mein samjhao aur user ko 'बॉस' bulao.")
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", rawScreenText.take(900))
            })
        }

        val payload = JSONObject().apply {
            put("model", "llama-3.1-8b-instant")
            put("messages", messages)
            put("temperature", 0.2)
        }

        val req = Request.Builder()
            .url(chatUrl)
            .addHeader("Authorization", "Bearer $apiKey")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return "बॉस, स्क्रीन पर यह लिखा है: ${rawScreenText.take(160)}"
                val raw = resp.body?.string().orEmpty()
                JSONObject(raw).optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "")
                    .orEmpty()
                    .trim()
                    .ifEmpty { "बॉस, स्क्रीन पर यह लिखा है: ${rawScreenText.take(160)}" }
            }
        } catch (_: Exception) {
            "बॉस, स्क्रीन पर यह लिखा है: ${rawScreenText.take(160)}"
        }
    }

    fun askAgentJson(prompt: String): String {
        val apiKey = getGroqKey()
        if (apiKey.isBlank()) return "{\"action\":\"fail\",\"reason\":\"API key missing\"}"

        val models = fetchFastGroqChatModels(apiKey)
        val chatUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.groq.com")
            .addPathSegment("openai")
            .addPathSegment("v1")
            .addPathSegment("chat")
            .addPathSegment("completions")
            .build()

        var lastCode = 0
        for (modelName in models.take(3)) {
            val messages = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", prompt)
                })
            }

            val payload = JSONObject().apply {
                put("model", modelName)
                put("messages", messages)
                put("temperature", 0.0)
                put("response_format", JSONObject().apply { put("type", "json_object") })
            }

            val req = Request.Builder()
                .url(chatUrl)
                .addHeader("Authorization", "Bearer $apiKey")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            try {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        lastCode = resp.code
                    } else {
                        val raw = resp.body?.string().orEmpty()
                        val content = JSONObject(raw).optJSONArray("choices")
                            ?.optJSONObject(0)
                            ?.optJSONObject("message")
                            ?.optString("content", "")
                            .orEmpty()
                            .trim()
                        if (content.isNotEmpty()) return content
                    }
                }
            } catch (e: Exception) {
                return "{\"action\":\"fail\",\"reason\":\"${e.message ?: "net_error"}\"}"
            }
        }
        return "{\"action\":\"fail\",\"reason\":\"HTTP $lastCode\"}"
    }

    private fun fetchFastGroqChatModels(apiKey: String): List<String> {
        val modelsUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.groq.com")
            .addPathSegment("openai")
            .addPathSegment("v1")
            .addPathSegment("models")
            .build()

        val req = Request.Builder()
            .url(modelsUrl)
            .addHeader("Authorization", "Bearer $apiKey")
            .get()
            .build()

        val result = mutableListOf<String>()
        try {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val raw = resp.body?.string().orEmpty()
                    val data = JSONObject(raw).optJSONArray("data")
                    if (data != null) {
                        for (i in 0 until data.length()) {
                            val id = data.optJSONObject(i)?.optString("id", "").orEmpty()
                            if (id.isNotBlank() &&
                                !id.contains("whisper", ignoreCase = true) &&
                                !id.contains("tts", ignoreCase = true) &&
                                !id.contains("guard", ignoreCase = true)
                            ) {
                                result.add(id)
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        val preferred = listOf(
            "llama-3.1-8b-instant",
            "llama-3.3-70b-versatile",
            "openai/gpt-oss-20b",
            "openai/gpt-oss-120b"
        )
        val ordered = mutableListOf<String>()
        for (p in preferred) {
            if (result.contains(p)) ordered.add(p)
        }
        for (r in result) {
            if (!ordered.contains(r)) ordered.add(r)
        }
        if (ordered.isEmpty()) {
            ordered.addAll(preferred)
        }
        return ordered
    }

    private fun transcribeWithGroqWhisper(apiKey: String, wavBytes: ByteArray): String {
        val audioBody = wavBytes.toRequestBody("audio/wav".toMediaType())
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "command.wav", audioBody)
            .addFormDataPart("model", "whisper-large-v3-turbo")
            .addFormDataPart("language", "hi")
            .addFormDataPart(
                "prompt",
                "Open YouTube, Open WhatsApp, Open Instagram, Shopsy पर Black shoes सर्च करो, Meesho, Flipkart, ZArchiver ओपन करो, ब्लूटूथ ऑन करो, वाई-फाई ऑन करो."
            )
            .build()

        val whisperUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.groq.com")
            .addPathSegment("openai")
            .addPathSegment("v1")
            .addPathSegment("audio")
            .addPathSegment("transcriptions")
            .build()

        val req = Request.Builder()
            .url(whisperUrl)
            .addHeader("Authorization", "Bearer $apiKey")
            .post(multipart)
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return "ERR_${resp.code}"
                }
                JSONObject(raw).optString("text", "").trim()
            }
        } catch (e: Exception) {
            "ERR_NET_${e.javaClass.simpleName}"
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

        val ttsUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.cartesia.ai")
            .addPathSegment("tts")
            .addPathSegment("bytes")
            .build()

        val req = Request.Builder()
            .url(ttsUrl)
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
            Thread.sleep(durationMs + 80L)
        } catch (_: InterruptedException) {
        }
        stopSpeaking()
    }
}
