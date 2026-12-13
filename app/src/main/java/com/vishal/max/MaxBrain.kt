package com.vishal.max

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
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

        val normalized = normalizeHindiAppTerms(transcript)

        // 1. Instant local command check (Time, Battery, Storage, Brightness, Dark Mode, Incoming Call, Routines, Open App)
        val fast = tryFastLocalCommand(transcript, normalized, memoryContext)
        if (fast != null) {
            return@withContext fast
        }

        // 2. Direct Autonomous Agent routing (Cross-app actions, search, follow, status, etc.)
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

    private fun getBatteryReport(): String {
        return try {
            val ifilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val batteryStatus = context.registerReceiver(null, ifilter)
            val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val status = batteryStatus?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val pct = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            if (pct >= 0) {
                if (isCharging) "बॉस, अभी बैटरी $pct प्रतिशत है और फोन चार्ज हो रहा है।"
                else "बॉस, अभी फोन की बैटरी $pct प्रतिशत बची है।"
            } else {
                "बॉस, बैटरी की जानकारी नहीं मिल पाई।"
            }
        } catch (_: Exception) {
            "बॉस, बैटरी चेक करने में दिक्कत आई।"
        }
    }

    private fun getStorageReport(): String {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val totalBytes = stat.blockCountLong * stat.blockSizeLong
            val availBytes = stat.availableBlocksLong * stat.blockSizeLong
            val totalGb = String.format(Locale.US, "%.1f", totalBytes / (1024.0 * 1024.0 * 1024.0))
            val freeGb = String.format(Locale.US, "%.1f", availBytes / (1024.0 * 1024.0 * 1024.0))
            "बॉस, आपके फोन में कुल $totalGb जीबी में से $freeGb जीबी स्टोरेज खाली है।"
        } catch (_: Exception) {
            "बॉस, स्टोरेज की जानकारी नहीं मिल पाई।"
        }
    }

    private fun getTimeAndDateReport(): String {
        val now = Date()
        val timeStr = SimpleDateFormat("hh:mm a", Locale("hi", "IN")).format(now)
        val dateStr = SimpleDateFormat("EEEE, d MMMM", Locale("hi", "IN")).format(now)
        return "बॉस, अभी $timeStr बज रहे हैं और आज $dateStr है।"
    }

    private fun getHabitSuggestion(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when {
            hour in 5..9 -> "सुबह का वक्त है, क्या आज वर्कआउट या काम की लिस्ट शुरू करें?"
            hour in 17..20 -> "शाम के 6 बजने वाले हैं, क्या आप जिम या वर्कआउट करने वाले हैं?"
            hour >= 22 -> "काफी रात हो गई है, क्या मैं डार्क मोड और साइलेंट सेट कर दूँ?"
            else -> ""
        }
    }

    private fun tryFastLocalCommand(
        originalText: String,
        normalizedText: String,
        memoryContext: String
    ): BrainDecision? {
        val lower = normalizedText.lowercase().trim()
            .replace(".", "")
            .replace(",", "")
            .replace("?", "")

        // 1. Time / Date puchhne par
        if (lower.contains("time kya") || lower.contains("kya time") || lower.contains("kitne baje") ||
            lower.contains("samay kya") || lower.contains("टाइम क्या") || lower.contains("कितने बजे") ||
            lower.contains("समय क्या") || lower.contains("तारीख") || lower.contains("date kya")
        ) {
            return BrainDecision(originalText, "chat", "", "", getTimeAndDateReport())
        }

        // 2. Battery ki jankari
        if (lower.contains("battery") || lower.contains("बैटरी") || lower.contains("चार्जिंग")) {
            return BrainDecision(originalText, "chat", "", "", getBatteryReport())
        }

        // 3. Storage ki jankari
        if (lower.contains("storage") || lower.contains("space") || lower.contains("memory kitni") ||
            lower.contains("स्टोरेज") || lower.contains("मेमोरी कितनी") || lower.contains("जगह कितनी")
        ) {
            return BrainDecision(originalText, "chat", "", "", getStorageReport())
        }

        // 4. Smart Routine: "Good Morning" / "Good Night"
        if (lower.contains("good morning") || lower.contains("गुड मॉर्निंग")) {
            val routineReply = "गुड मॉर्निंग बॉस! ${getTimeAndDateReport()} ${getBatteryReport()} ${getHabitSuggestion()}"
            return BrainDecision(originalText, "chat", "", "", routineReply)
        }
        if (lower.contains("good night") || lower.contains("गुड नाइट")) {
            return BrainDecision(
                originalText,
                "dark_mode",
                "on",
                "",
                "गुड नाइट बॉस! डार्क मोड ऑन कर दिया है, आराम कीजिए।"
            )
        }

        // 5. Incoming Call Receive / Reject voice commands
        if (lower.contains("call uthao") || lower.contains("call receive") || lower.contains("phone uthao") ||
            lower.contains("कॉल उठाओ") || lower.contains("फोन उठाओ") || lower.contains("रिसीव करो")
        ) {
            return BrainDecision(originalText, "answer_call", "", "", "कॉल उठा ली है बॉस!")
        }
        if (lower.contains("call kaat") || lower.contains("call cut") || lower.contains("call reject") ||
            lower.contains("कॉल काट") || lower.contains("फोन काट") || lower.contains("रिजेक्ट करो")
        ) {
            return BrainDecision(originalText, "reject_call", "", "", "कॉल काट दी है बॉस!")
        }

        // 6. Brightness Adjust
        if (lower.contains("brightness") || lower.contains("ब्राइटनेस") || lower.contains("रोशनी")) {
            val mode = when {
                lower.contains("full") || lower.contains("max") || lower.contains("100") || lower.contains("फुल") -> "max"
                lower.contains("kam") || lower.contains("down") || lower.contains("low") || lower.contains("कम") -> "down"
                else -> "up"
            }
            return BrainDecision(originalText, "brightness", mode, "", "ब्राइटनेस एडजस्ट कर दी बॉस!")
        }

        // 7. Dark Mode Toggle
        if (lower.contains("dark mode") || lower.contains("डार्क मोड") || lower.contains("night mode")) {
            val state = if (lower.contains("off") || lower.contains("band") || lower.contains("बंद") || lower.contains("हटा")) "off" else "on"
            return BrainDecision(
                originalText,
                "dark_mode",
                state,
                "",
                if (state == "on") "डार्क मोड ऑन कर दिया बॉस!" else "डार्क मोड बंद कर दिया बॉस!"
            )
        }

        // 8. Instagram Story / Status Open
        if (lower.contains("instagram") && (lower.contains("status") || lower.contains("story") || lower.contains("स्टेटस") || lower.contains("स्टोरी"))) {
            return BrainDecision(
                originalText,
                "screen_agent",
                "Open Instagram and click on 'Your story' at the top left to open Instagram story",
                "",
                "इंस्टाग्राम स्टोरी खोल रहा हूँ बॉस!"
            )
        }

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
                "टाइम क्या हो रहा है, बैटरी कितनी है, स्टोरेज कितना खाली है, ब्राइटनेस बढ़ाओ, डार्क मोड ऑन करो, कॉल उठाओ, Instagram पर status open करो, Shopsy पर Black shoes सर्च करो."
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
