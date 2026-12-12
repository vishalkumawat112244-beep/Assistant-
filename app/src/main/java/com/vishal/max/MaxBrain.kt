package com.vishal.max

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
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
                reply = "बॉस, ग्रोक सर्वर से कनेक्ट करने में एरर कोड $transcript आया है।"
            )
        }
        if (transcript.isBlank()) {
            return@withContext BrainDecision("", "silent", "", "", "")
        }

        // Fast local shortcut for simple direct app commands
        val fast = tryFastLocalCommand(transcript)
        if (fast != null) {
            return@withContext fast
        }

        return@withContext askGroqLlama(apiKey, transcript, memoryContext)
    }

    private fun tryFastLocalCommand(spokenText: String): BrainDecision? {
        val lower = spokenText.lowercase().trim()
        val hasOpenWord = lower.contains("open") || lower.contains("kholo") || lower.contains("khol") || lower.contains("chalu")
        if (!hasOpenWord && !lower.contains("flashlight") && !lower.contains("torch")) {
            return null
        }
        if (lower.contains("youtube") && !lower.contains("search") && !lower.contains("par") && !lower.contains("pe") && !lower.contains("song") && !lower.contains("gaana")) {
            return BrainDecision(spokenText, "open_app", "youtube", "", "ठीक है बॉस, यूट्यूब खोल रहा हूँ।")
        }
        if (lower.contains("whatsapp") && !lower.contains("message") && !lower.contains("bhejo")) {
            return BrainDecision(spokenText, "open_app", "whatsapp", "", "ठीक है बॉस, व्हाट्सएप खोल रहा हूँ।")
        }
        if (lower.contains("instagram")) {
            return BrainDecision(spokenText, "open_app", "instagram", "", "ठीक है बॉस, इंस्टाग्राम खोल रहा हूँ।")
        }
        if (lower.contains("camera")) {
            return BrainDecision(spokenText, "open_app", "camera", "", "ठीक है बॉस, कैमरा खोल रहा हूँ।")
        }
        if (lower.contains("flashlight") || lower.contains("torch")) {
            val off = lower.contains("off") || lower.contains("band")
            return if (off) {
                BrainDecision(spokenText, "torch", "off", "", "ठीक है बॉस, फ्लैशलाइट बंद कर दी है।")
            } else {
                BrainDecision(spokenText, "torch", "on", "", "ठीक है बॉस, फ्लैशलाइट चालू कर दी है।")
            }
        }
        return null
    }

    private fun fetchAvailableGroqChatModels(apiKey: String): List<String> {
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

        // Preferred models first, then any discovered live models
        val preferred = listOf(
            "llama-3.3-70b-versatile",
            "llama-3.1-8b-instant",
            "openai/gpt-oss-120b",
            "openai/gpt-oss-20b"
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
            .addFormDataPart(
                "prompt",
                "Indian user speaking Hindi and English mixed (Hinglish). Examples: Open YouTube, Open WhatsApp, Hello kya kar rahe ho, Aaj ka mausam kaisa hai, Flashlight on karo."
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

    private fun askGroqLlama(apiKey: String, spokenText: String, memoryContext: String): BrainDecision {
        val models = fetchAvailableGroqChatModels(apiKey)
        var lastCode = 0
        var lastErr = ""

        val systemPrompt = """
$memoryContext

Tum Max ho, ek smart Indian AI phone assistant jo Hindi aur English (Hinglish) dono samajhta hai.
User ne jo kaha hai use samjho aur SIRF ek valid JSON object return karo (bina ```json markdown ke):
{
  "user_said": "$spokenText",
  "action": "open_app | youtube_search | google_search | call | whatsapp | torch | settings | chat",
  "target": "app ka naam (jaise youtube, whatsapp, instagram, camera, settings), ya search query, ya phone number, ya on/off",
  "extra": "agar whatsapp message ho toh yahan likho, warna khali chhodo",
  "reply": "Devanagari Hindi mein chhota (1-2 line) aur natural jawab, user ko बॉस bulao. English shabdon ko bhi Hindi Devanagari mein likho."
}

Examples:
- "Open YouTube" / "YouTube kholo" -> {"user_said":"$spokenText","action":"open_app","target":"youtube","extra":"","reply":"ठीक है बॉस, यूट्यूब खोल रहा हूँ।"}
- "YouTube par Arijit Singh ke gaane chalao" -> {"user_said":"$spokenText","action":"youtube_search","target":"Arijit Singh songs","extra":"","reply":"ठीक है बॉस, यूट्यूब पर अरिजीत सिंह के गाने चला रहा हूँ।"}
- "Hello kya kar rahe ho" -> {"user_said":"$spokenText","action":"chat","target":"","extra":"","reply":"नमस्ते बॉस, मैं आपकी मदद के लिए बिल्कुल तैयार हूँ। बताइए क्या करना है?"}
        """.trimIndent()

        val chatUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.groq.com")
            .addPathSegment("openai")
            .addPathSegment("v1")
            .addPathSegment("chat")
            .addPathSegment("completions")
            .build()

        for (modelName in models.take(4)) {
            val messages = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", spokenText)
                })
            }

            val payload = JSONObject().apply {
                put("model", modelName)
                put("messages", messages)
                put("temperature", 0.3)
            }

            val req = Request.Builder()
                .url(chatUrl)
                .addHeader("Authorization", "Bearer $apiKey")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            try {
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        lastCode = resp.code
                        lastErr = "$modelName ->${raw.take(100)}"
                    } else {
                        val root = JSONObject(raw)
                        val content = root.optJSONArray("choices")
                            ?.optJSONObject(0)
                            ?.optJSONObject("message")
                            ?.optString("content", "")
                            .orEmpty()
                            .trim()
                        return parseDecision(spokenText, content)
                    }
                }
            } catch (e: Exception) {
                return BrainDecision(spokenText, "chat", "", e.message.orEmpty(), "बॉस, इंटरनेट कनेक्शन चेक करें।")
            }
        }

        return BrainDecision(
            userSaid = spokenText,
            action = "chat",
            target = "",
            extra = "HTTP $lastCode:$lastErr",
            reply = "बॉस, ग्रोक मॉडल एरर $lastCode:$lastErr"
        )
    }

    private fun parseDecision(spokenText: String, rawText: String): BrainDecision {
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
                userSaid = obj.optString("user_said", spokenText).ifBlank { spokenText },
                action = obj.optString("action", "chat"),
                target = obj.optString("target", ""),
                extra = obj.optString("extra", ""),
                reply = obj.optString("reply", "ठीक है बॉस।")
            )
        } catch (_: Exception) {
            BrainDecision(spokenText, "chat", "", "", cleaned.ifEmpty { "बॉस, फिर से बोलिए।" })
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
            .setContentType(AudioFormat.CONTENT_TYPE_SPEECH)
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
