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
import kotlin.random.Random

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
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(28, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val voiceIds = listOf(
        "4459a9a5-69d6-4680-b970-e13dc51845b6",
        "95d51f79-c397-46f9-b49a-23763d3eaa2d",
        "3b554273-4299-48b9-9aaf-eefd438e3941"
    )

    private val chulbuleGreetings = listOf(
        "हाँ जी बॉस, हुक्म कीजिए, आज क्या धमाल करना है?",
        "बोलिए बॉस, आपकी खिदमत में मैक्स हाज़िर है!",
        "ओके बॉस, बताइए किस काम को चुटकियों में निपटाना है?",
        "जी बॉस, कान और दिमाग दोनों खुले हैं, बताइए क्या करना है?",
        "आ गया मैं बॉस! बताइए किसको कॉल लगाना है या क्या खोलना है?",
        "यस बॉस! बताइए आज कौन सा नया काम करना है?"
    )

    private var currentTrack: AudioTrack? = null
    private var lastGreetingIndex = -1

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
        var idx = Random.nextInt(chulbuleGreetings.size)
        if (idx == lastGreetingIndex) {
            idx = (idx + 1) % chulbuleGreetings.size
        }
        lastGreetingIndex = idx

        val cacheFile = File(context.cacheDir, "max_greet_v4_$idx.pcm")
        if (cacheFile.exists() && cacheFile.length() > 1000) {
            playPcm(cacheFile.readBytes())
            return@withContext
        }
        val pcm = fetchCartesiaPcm(chulbuleGreetings[idx])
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

        val fast = tryFastLocalCommand(transcript)
        if (fast != null) {
            return@withContext fast
        }

        return@withContext askGroqLlama(apiKey, transcript, memoryContext)
    }

    private fun tryFastLocalCommand(spokenText: String): BrainDecision? {
        val lower = spokenText.lowercase().trim()
            .replace(".", "")
            .replace(",", "")
            .replace("?", "")

        val isMulti = lower.contains("aur") || lower.contains("phir") || lower.contains("split") ||
            lower.contains("follow") || lower.contains("status") || lower.contains("download") ||
            lower.contains("search") || lower.contains("और") || lower.contains("फिर")

        if (!isMulti) {
            if (lower == "home" || lower == "home screen" || lower.contains("home par") || lower.contains("होम")) {
                return BrainDecision(spokenText, "nav_home", "", "", "लो बॉस, होम स्क्रीन आ गई!")
            }
            if (lower == "back" || lower == "back karo" || lower.contains("peeche") || lower.contains("बैक") || lower.contains("पीछे")) {
                return BrainDecision(spokenText, "nav_back", "", "", "बैक कर दिया बॉस!")
            }
            if (lower.contains("recent")) {
                return BrainDecision(spokenText, "nav_recents", "", "", "रीसेंट ऐप्स खोल दिए बॉस!")
            }
            if (lower.contains("scroll") || lower.contains("swipe") || lower.contains("स्क्रॉल")) {
                val dir = when {
                    lower.contains("up") || lower.contains("upar") || lower.contains("ऊपर") -> "up"
                    lower.contains("left") || lower.contains("baaye") || lower.contains("बाएं") -> "left"
                    lower.contains("right") || lower.contains("daaye") || lower.contains("दाएं") -> "right"
                    else -> "down"
                }
                return BrainDecision(spokenText, "scroll", dir, "", "स्क्रॉल कर दिया बॉस!")
            }
            if (lower.contains("wi-fi") || lower.contains("wifi") || lower.contains("वाई-फाई") || lower.contains("वाईफाई")) {
                val state = if (lower.contains("off") || lower.contains("band") || lower.contains("बंद")) "off" else "on"
                return BrainDecision(
                    spokenText,
                    "wifi",
                    state,
                    "",
                    if (state == "on") "लो बॉस, वाई-फाई ऑन कर दिया!" else "लो बॉस, वाई-फाई बंद कर दिया!"
                )
            }
            if (lower.contains("bluetooth") || lower.contains("ब्लूटूथ")) {
                val state = if (lower.contains("off") || lower.contains("band") || lower.contains("बंद")) "off" else "on"
                return BrainDecision(
                    spokenText,
                    "bluetooth",
                    state,
                    "",
                    if (state == "on") "लो बॉस, ब्लूटूथ ऑन कर दिया!" else "लो बॉस, ब्लूटूथ बंद कर दिया!"
                )
            }
            if (lower.contains("mobile data") || lower.contains("internet") || lower.contains("डेटा")) {
                val state = if (lower.contains("off") || lower.contains("band") || lower.contains("बंद")) "off" else "on"
                return BrainDecision(spokenText, "mobile_data", state, "", "लो बॉस, मोबाइल डेटा सेट कर दिया!")
            }
            if (lower.contains("volume") || lower.contains("वॉल्यूम") || lower.contains("आवाज")) {
                val dir = if (lower.contains("kam") || lower.contains("down") || lower.contains("low") || lower.contains("कम")) "down" else "up"
                return BrainDecision(spokenText, "volume", dir, "", "आवाज़ एडजस्ट कर दी बॉस!")
            }
            if (lower.contains("flashlight") || lower.contains("torch") || lower.contains("टॉर्च") || lower.contains("फ्लैशलाइट")) {
                val off = lower.contains("off") || lower.contains("band") || lower.contains("बंद")
                return if (off) {
                    BrainDecision(spokenText, "torch", "off", "", "लो बॉस, फ्लैशलाइट बंद कर दी!")
                } else {
                    BrainDecision(spokenText, "torch", "on", "", "लो बॉस, फ्लैशलाइट जला दी!")
                }
            }
            if (lower.contains("read screen") || lower.contains("screen padh") || lower.contains("screen par kya") || lower.contains("स्क्रीन") || lower.contains("पढ़")) {
                return BrainDecision(spokenText, "read_screen", "", "", "")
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
                put("content", "Tum Max ho. Neeche phone ki screen par dikh raha raw text diya gaya hai. User ko 2-3 chhoti, clear Devanagari Hindi lines mein batao ki abhi screen par kya khula hai aur kya likha hai. User ko 'बॉस' bulao.")
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", rawScreenText.take(1200))
            })
        }

        val payload = JSONObject().apply {
            put("model", "llama-3.1-8b-instant")
            put("messages", messages)
            put("temperature", 0.3)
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
                put("role", "user")
                put("content", prompt)
            })
        }

        val payload = JSONObject().apply {
            put("model", "llama-3.3-70b-versatile")
            put("messages", messages)
            put("temperature", 0.0)
            put("response_format", JSONObject().apply { put("type", "json_object") })
        }

        val req = Request.Builder()
            .url(chatUrl)
            .addHeader("Authorization", "Bearer $apiKey")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return "{\"action\":\"fail\",\"reason\":\"HTTP ${resp.code}\"}"
                }
                val raw = resp.body?.string().orEmpty()
                JSONObject(raw).optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "")
                    .orEmpty()
                    .trim()
            }
        } catch (e: Exception) {
            "{\"action\":\"fail\",\"reason\":\"${e.message ?: "net_error"}\"}"
        }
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
            .addFormDataPart("language", "hi")
            .addFormDataPart(
                "prompt",
                "स्क्रीन पर क्या लिखा है पढ़ कर बताओ, ब्लूटूथ ऑन करो, वाई-फाई ऑन करो, इस फोटो को व्हाट्सएप पर स्टेटस लगा दो, इंस्टाग्राम और व्हाट्सएप को एक साथ खोलो, इंस्टाग्राम खोलो विशाल कुमावत को फॉलो करो, प्ले स्टोर पर स्नैपचैट सर्च करके डाउनलोड करो, यूट्यूब पर अरिजीत सिंह या मासूम शर्मा के गाने चलाओ, करीम को कॉल करो, मम्मी को कॉल करो."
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

Tum Max ho, ek Autonomous Android AI Agent jo Hindi aur English (Hinglish) dono samajhta hai.
Har kaam ke liye alag hard-coded rule ki zaroorat nahi hai—tum Generic Agent Loop ("screen_agent") chala sakte ho jo kisi bhi app ko khol kar screen dekh kar step-by-step kaam karta hai!

Available actions:
- "open_app": target = kisi bhi installed app ka naam (English mein likho, jaise "instagram", "whatsapp", "play store", "amazon", "youtube", "gallery")
- "split_screen": target = "app1|app2" (jaise "instagram|whatsapp" - dono apps ek saath split screen mein kholne ke liye)
- "youtube_play": target = song/video search query
- "screen_agent": target = poora goal (kisi bhi app ya current screen par search, click, follow, status lagana, download, ya kuchh bhi karne ke liye)
- "whatsapp": target = contact name/number, extra = message text
- "call": target = contact name/number
- "read_screen": target = ""
- "nav_home": target = ""
- "nav_back": target = ""
- "scroll": target = "down | up | left | right"
- "wifi": target = "on | off"
- "bluetooth": target = "on | off"
- "mobile_data": target = "on | off"
- "volume": target = "up | down"
- "torch": target = "on | off"
- "google_search": target = search query
- "chat": target = ""

SIRF ek valid JSON object return karo (bina ```json markdown ke):
{
  "user_said": "$spokenText",
  "action": "primary action",
  "target": "primary target",
  "extra": "optional extra",
  "steps": [
    {"action": "step1_action", "target": "step1_target", "extra": ""}
  ],
  "reply": "Devanagari Hindi mein chhota (1-2 line), friendly aur chulbula jawab, user ko बॉस bulao."
}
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
                put("temperature", 0.25)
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
            }
        } catch (e: Exception) {
            "{\"action\":\"fail\",\"reason\":\"${e.message ?: "net_error"}\"}"
        }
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
            .addFormDataPart("language", "hi")
            .addFormDataPart(
                "prompt",
                "स्क्रीन पर क्या लिखा है पढ़ कर बताओ, ब्लूटूथ ऑन करो, वाई-फाई ऑन करो, इस फोटो को व्हाट्सएप पर स्टेटस लगा दो, इंस्टाग्राम और व्हाट्सएप को एक साथ खोलो, इंस्टाग्राम खोलो विशाल कुमावत को फॉलो करो, प्ले स्टोर पर स्नैपचैट सर्च करके डाउनलोड करो, यूट्यूब पर अरिजीत सिंह या मासूम शर्मा के गाने चलाओ, करीम को कॉल करो, मम्मी को कॉल करो."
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

Tum Max ho, ek Autonomous Android AI Agent jo Hindi aur English (Hinglish) dono samajhta hai.
Har kaam ke liye alag hard-coded rule ki zaroorat nahi hai—tum Generic Agent Loop ("screen_agent") chala sakte ho jo kisi bhi app ko khol kar screen dekh kar step-by-step kaam karta hai!

Available actions:
- "open_app": target = kisi bhi installed app ka naam (English mein likho, jaise "instagram", "whatsapp", "play store", "amazon", "youtube", "gallery")
- "split_screen": target = "app1|app2" (jaise "instagram|whatsapp" - dono apps ek saath split screen mein kholne ke liye)
- "youtube_play": target = song/video search query
- "screen_agent": target = poora goal (kisi bhi app ya current screen par search, click, follow, status lagana, download, ya kuchh bhi karne ke liye)
- "whatsapp": target = contact name/number, extra = message text
- "call": target = contact name/number
- "read_screen": target = ""
- "nav_home": target = ""
- "nav_back": target = ""
- "scroll": target = "down | up | left | right"
- "wifi": target = "on | off"
- "bluetooth": target = "on | off"
- "mobile_data": target = "on | off"
- "volume": target = "up | down"
- "torch": target = "on | off"
- "google_search": target = search query
- "chat": target = ""

SIRF ek valid JSON object return karo (bina ```json markdown ke):
{
  "user_said": "$spokenText",
  "action": "primary action",
  "target": "primary target",
  "extra": "optional extra",
  "steps": [
    {"action": "step1_action", "target": "step1_target", "extra": ""}
  ],
  "reply": "Devanagari Hindi mein chhota (1-2 line), friendly aur chulbula jawab, user ko बॉस bulao."
}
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
                put("temperature", 0.25)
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
            reply = "बॉस, ग्रोक मॉडल एरर $lastCode आया है।"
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
            val action = obj.optString("action", "chat")
            val target = obj.optString("target", "")
            val extra = obj.optString("extra", "")
            val stepsArr = obj.optJSONArray("steps")
            val stepsList = mutableListOf<BrainStep>()
            if (stepsArr != null) {
                for (i in 0 until stepsArr.length()) {
                    val s = stepsArr.optJSONObject(i) ?: continue
                    val sa = s.optString("action", "")
                    if (sa.isNotBlank()) {
                        stepsList.add(BrainStep(sa, s.optString("target", ""), s.optString("extra", "")))
                    }
                }
            }
            if (stepsList.isEmpty() && action != "chat" && action != "silent") {
                stepsList.add(BrainStep(action, target, extra))
            }
            BrainDecision(
                userSaid = obj.optString("user_said", spokenText).ifBlank { spokenText },
                action = action,
                target = target,
                extra = extra,
                reply = obj.optString("reply", "ठीक है बॉस!"),
                steps = stepsList
            )
        } catch (_: Exception) {
            BrainDecision(spokenText, "chat", "", "", cleaned.ifEmpty { "बॉस, फिर से बोलिए!" })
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
            Thread.sleep(durationMs + 150L)
        } catch (_: InterruptedException) {
        }
        stopSpeaking()
    }
        }
