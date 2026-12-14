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
    val steps: List<BrainStep> = emptyList(),
    val keepListening: Boolean = false
)

class MaxBrain(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    // Sweet Indian Female Voices (Cartesia Sonic-3) sabse pehle!
    private val voiceIds = listOf(
        "95d51f79-c397-46f9-b49a-23763d3eaa2d",
        "3b554273-4299-48b9-9aaf-eefd438e3941",
        "4459a9a5-69d6-4680-b970-e13dc51845b6"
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
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 110)
            Thread.sleep(120L)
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
                reply = "अरे बॉस, गिटहब में ग्रोक एपीआई की सेट नहीं है, पहले वो लगा दो ना!"
            )
        }

        val transcript = transcribeWithGroqWhisper(apiKey, wavBytes)
        if (transcript.startsWith("ERR_")) {
            return@withContext BrainDecision(
                userSaid = transcript,
                action = "chat",
                target = "",
                extra = "",
                reply = "अरे यार, नेटवर्क थोड़ा नखरे दिखा रहा है, एक बार फिर से बोलो ना?"
            )
        }

        val cleanCheck = transcript.lowercase().replace(".", "").replace(",", "").trim()
        if (cleanCheck.isBlank() || cleanCheck == "hey siri" || cleanCheck == "hei siri" || cleanCheck == "hey sri") {
            return@withContext BrainDecision("", "silent", "", "", "")
        }

        val normalized = normalizeHinglishTerms(transcript)

        // 1. Instant local commands (App Open, Time, Battery, Storage, Reels, PlayStore, YouTube, Controls)
        val fast = tryFastLocalCommand(transcript, normalized)
        if (fast != null) {
            return@withContext fast
        }

        // 2. Chulbuli Female Chat + Smart Action Router (Bina "Jaan" shabd ke)
        return@withContext routeWithSmartLlama(apiKey, transcript, normalized, memoryContext)
    }

    private fun normalizeHinglishTerms(raw: String): String {
        return raw
            .replace("peryl chilou", "par reel chalao", ignoreCase = true)
            .replace("peril chalo", "par reel chalao", ignoreCase = true)
            .replace("rel chalao", "reel chalao", ignoreCase = true)
            .replace("reels chalao", "reel chalao", ignoreCase = true)
            .replace("insta lite", "Instagram Lite", ignoreCase = true)
            .replace("instagram.com", "Instagram", ignoreCase = true)
            .replace("watsapp", "WhatsApp", ignoreCase = true)
            .replace("what's up", "WhatsApp", ignoreCase = true)
            .replace("whats up", "WhatsApp", ignoreCase = true)
            .replace("वाट्स अप", "WhatsApp")
            .replace("व्हाट्सएप", "WhatsApp")
            .replace("फेसबुक", "Facebook")
            .replace("इंस्टाग्राम", "Instagram")
            .replace("इंस्टा लाइट", "Instagram Lite")
            .replace("यूट्यूब", "YouTube")
            .replace("प्ले स्टोर", "Play Store")
            .replace("प्लेश टोर", "Play Store")
            .replace("शॉप्सी", "Shopsy")
            .replace("मीशो", "Meesho")
            .replace("फ्लिपकार्ट", "Flipkart")
    }

    private fun getHindiAppLabel(englishName: String): String {
        return when (englishName.lowercase().trim()) {
            "whatsapp" -> "व्हाट्सएप"
            "facebook" -> "फेसबुक"
            "play store" -> "प्ले स्टोर"
            "youtube" -> "यूट्यूब"
            "instagram" -> "इंस्टाग्राम"
            "shopsy" -> "शॉप्सी"
            "meesho" -> "मीशो"
            "flipkart" -> "फ्लिपकार्ट"
            "amazon" -> "अमेज़न"
            "chrome" -> "क्रोम"
            "camera" -> "कैमरा"
            "gallery" -> "गैलरी"
            "settings" -> "सेटिंग्स"
            "zarchiver" -> "ज़ेड आर्काइवर"
            else -> englishName
        }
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
                if (isCharging) "अभी बैटरी $pct प्रतिशत है और फोन चार्ज भी हो रहा है!"
                else "अभी फोन की बैटरी $pct प्रतिशत बची है, ध्यान रखना हाँ!"
            } else {
                "अरे, बैटरी की जानकारी अभी नहीं दिख रही है।"
            }
        } catch (_: Exception) {
            "अरे, बैटरी चेक करने में थोड़ी दिक्कत आ गई।"
        }
    }

    private fun getStorageReport(): String {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val totalBytes = stat.blockCountLong * stat.blockSizeLong
            val availBytes = stat.availableBlocksLong * stat.blockSizeLong
            val totalGb = String.format(Locale.US, "%.1f", totalBytes / (1024.0 * 1024.0 * 1024.0))
            val freeGb = String.format(Locale.US, "%.1f", availBytes / (1024.0 * 1024.0 * 1024.0))
            "तुम्हारे फोन में कुल $totalGb जीबी में से $freeGb जीबी स्टोरेज खाली है!"
        } catch (_: Exception) {
            "अरे, स्टोरेज की जानकारी नहीं मिल पाई।"
        }
    }

    private fun getTimeAndDateReport(): String {
        val now = Date()
        val timeStr = SimpleDateFormat("hh:mm a", Locale("hi", "IN")).format(now)
        val dateStr = SimpleDateFormat("EEEE, d MMMM", Locale("hi", "IN")).format(now)
        return "अभी $timeStr बज रहे हैं और आज $dateStr है!"
    }

    private fun getHabitSuggestion(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when {
            hour in 5..9 -> "सुबह हो गई है, आज का दिन मस्त बनाना है ना?"
            hour in 17..20 -> "शाम होने वाली है, क्या आज वर्कआउट करने का मूड है?"
            hour >= 22 -> "काफी रात हो गई है, अब ज़्यादा मत जागो, डार्क मोड ऑन कर दूँ?"
            else -> ""
        }
    }

    private fun tryFastLocalCommand(originalText: String, normalizedText: String): BrainDecision? {
        val lower = normalizedText.lowercase().trim()
            .replace(".", "")
            .replace(",", "")
            .replace("?", "")

        // 1. Time / Date
        if (lower.contains("time kya") || lower.contains("kitne baje") || lower.contains("what is the time") ||
            lower.contains("टाइम क्या") || lower.contains("कितने बजे") || lower.contains("तारीख")
        ) {
            return BrainDecision(originalText, "chat", "", "", getTimeAndDateReport(), keepListening = true)
        }

        // 2. Battery
        if (lower.contains("battery") || lower.contains("बैटरी")) {
            return BrainDecision(originalText, "chat", "", "", getBatteryReport(), keepListening = true)
        }

        // 3. Storage
        if (lower.contains("storage") || lower.contains("स्टोरेज") || lower.contains("जगह कितनी")) {
            return BrainDecision(originalText, "chat", "", "", getStorageReport(), keepListening = true)
        }

        // 4. Smart Routines
        if (lower.contains("good morning") || lower.contains("गुड मॉर्निंग")) {
            return BrainDecision(
                originalText,
                "chat",
                "",
                "",
                "गुड मॉर्निंग बॉस! ${getTimeAndDateReport()} ${getBatteryReport()} ${getHabitSuggestion()}",
                keepListening = true
            )
        }
        if (lower.contains("good night") || lower.contains("गुड नाइट")) {
            return BrainDecision(originalText, "dark_mode", "on", "", "गुड नाइट, स्वीट ड्रीम्स! डार्क मोड ऑन कर दिया है।")
        }

        // 5. Instagram Reels Direct Open & Play
        if (lower.contains("instagram") && (lower.contains("reel") || lower.contains("रील"))) {
            return BrainDecision(
                originalText,
                "instagram_reels",
                "",
                "",
                "लो, इंस्टाग्राम रील्स चला दीं!",
                steps = listOf(BrainStep("instagram_reels", "", ""))
            )
        }

        // 6. Instagram Story / Status Open
        if (lower.contains("instagram") && (lower.contains("status") || lower.contains("story") || lower.contains("स्टोरी"))) {
            return BrainDecision(
                originalText,
                "open_app",
                "Instagram",
                "",
                "इंस्टाग्राम स्टोरी खोल रही हूँ!",
                steps = listOf(
                    BrainStep("open_app", "Instagram", ""),
                    BrainStep("screen_agent", "Click on 'Your story' at top left", "")
                )
            )
        }

        // 7. WhatsApp Status Open
        if (lower.contains("whatsapp") && (lower.contains("status") || lower.contains("updates") || lower.contains("स्टेटस"))) {
            return BrainDecision(
                originalText,
                "open_app",
                "WhatsApp",
                "",
                "व्हाट्सएप स्टेटस खोल रही हूँ!",
                steps = listOf(
                    BrainStep("open_app", "WhatsApp", ""),
                    BrainStep("screen_agent", "Click on 'Updates' or 'Status' tab in WhatsApp", "")
                )
            )
        }

        // 8. Play Store Download / Install Direct Shortcut
        if (lower.contains("download") || lower.contains("install") || lower.contains("डाउनलोड") || lower.contains("इंस्टॉल")) {
            val appQuery = normalizedText
                .replace("open play store", "", ignoreCase = true)
                .replace("play store", "", ignoreCase = true)
                .replace("and", "", ignoreCase = true)
                .replace("download", "", ignoreCase = true)
                .replace("install", "", ignoreCase = true)
                .replace("karo", "", ignoreCase = true)
                .replace("डाउनलोड", "")
                .replace("इंस्टॉल", "")
                .replace("करो", "")
                .replace(",", " ")
                .replace(".", " ")
                .trim()
                .replace(Regex("\\s+"), " ")

            if (appQuery.length in 2..35) {
                return BrainDecision(
                    originalText,
                    "playstore_install",
                    appQuery,
                    "",
                    "लो, $appQuery डाउनलोड पर लगा रही हूँ!",
                    steps = listOf(BrainStep("playstore_install", appQuery, ""))
                )
            }
        }

        // 9. YouTube Video Play Direct Shortcut
        if (lower.contains("youtube") && (lower.contains("play") || lower.contains("chalao") || lower.contains("video") || lower.contains("song") || lower.contains("चलाओ"))) {
            val cleanQuery = normalizedText
                .replace("open youtube", "", ignoreCase = true)
                .replace("youtube", "", ignoreCase = true)
                .replace("par", "", ignoreCase = true)
                .replace("pe", "", ignoreCase = true)
                .replace("per", "", ignoreCase = true)
                .replace("play", "", ignoreCase = true)
                .replace("chalao", "", ignoreCase = true)
                .replace("video", "", ignoreCase = true)
                .replace("karo", "", ignoreCase = true)
                .replace("चलाओ", "")
                .replace("वीडियो", "")
                .replace("पर", "")
                .replace(",", " ")
                .replace(".", " ")
                .trim()
                .replace(Regex("\\s+"), " ")
                .ifEmpty { "trending" }

            return BrainDecision(
                originalText,
                "youtube_play",
                cleanQuery,
                "",
                "लो, यूट्यूब पर $cleanQuery चला दिया!",
                steps = listOf(BrainStep("youtube_play", cleanQuery, ""))
            )
        }

        // 10. Direct App Open ("Open Facebook", "Open WhatsApp", "WhatsApp open karo", "Instagram kholo")
        val isMulti = lower.contains(" and ") || lower.contains(" then ") || lower.contains(" aur ") ||
            lower.contains(" search") || lower.contains(" call ") || lower.contains(" message")
        if (!isMulti && (lower.startsWith("open ") || lower.endsWith(" open") || lower.contains(" open ") ||
                lower.contains("kholo") || lower.contains("खोलो") || lower.contains("ओपन"))
        ) {
            val cleanApp = normalizedText
                .replace("open", "", ignoreCase = true)
                .replace("kholo", "", ignoreCase = true)
                .replace("karo", "", ignoreCase = true)
                .replace("ओपन", "")
                .replace("खोलो", "")
                .replace("करो", "")
                .replace(".", "")
                .trim()
            if (cleanApp.length in 2..28) {
                val hindiName = getHindiAppLabel(cleanApp)
                return BrainDecision(originalText, "open_app", cleanApp, "", "लो, $hindiName खोल दिया!")
            }
        }

        // 11. Basic System Controls
        if (lower == "home" || lower == "home screen" || lower.contains("होम स्क्रीन")) {
            return BrainDecision(originalText, "nav_home", "", "", "होम स्क्रीन पर आ गए!")
        }
        if (lower == "back" || lower == "back karo" || lower.contains("बैक करो")) {
            return BrainDecision(originalText, "nav_back", "", "", "बैक कर दिया!")
        }
        if (lower.contains("flashlight") || lower.contains("torch") || lower.contains("टॉर्च") || lower.contains("फ्लैशलाइट")) {
            val off = lower.contains("off") || lower.contains("band") || lower.contains("बंद")
            return BrainDecision(originalText, "torch", if (off) "off" else "on", "", if (off) "फ्लैशलाइट बंद कर दी!" else "फ्लैशलाइट जला दी!")
        }
        if (lower.contains("brightness") || lower.contains("ब्राइटनेस")) {
            val mode = when {
                lower.contains("full") || lower.contains("max") || lower.contains("फुल") -> "max"
                lower.contains("down") || lower.contains("low") || lower.contains("kam") || lower.contains("कम") -> "down"
                else -> "up"
            }
            return BrainDecision(originalText, "brightness", mode, "", "ब्राइटनेस सेट कर दी!")
        }
        if (lower.contains("dark mode") || lower.contains("डार्क मोड")) {
            val state = if (lower.contains("off") || lower.contains("band") || lower.contains("बंद")) "off" else "on"
            return BrainDecision(originalText, "dark_mode", state, "", if (state == "on") "डार्क मोड ऑन कर दिया!" else "डार्क मोड बंद कर दिया!")
        }
        if (lower.contains("read screen") || lower.contains("screen padh") || lower.contains("स्क्रीन पढ़")) {
            return BrainDecision(originalText, "read_screen", "", "", "")
        }

        return null
    }

    // Chulbuli, Pyari Female Baat-cheet + Smart Action Router (Bina "Jaan" shabd ke)
    private fun routeWithSmartLlama(
        apiKey: String,
        originalText: String,
        normalizedText: String,
        memoryContext: String
    ): BrainDecision {
        val chatUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.groq.com")
            .addPathSegment("openai")
            .addPathSegment("v1")
            .addPathSegment("chat")
            .addPathSegment("completions")
            .build()

        val systemPrompt = """
You are a cute, playful ("chulbuli"), warm, caring Indian female voice companion speaking in natural Devanagari Hindi.
- Speak like a lively, sweet, friendly girl talking to Vishal (call him "बॉस" or "सुनो ना" or "यार", NEVER use the word "जान" or "jaan").
- Use playful, expressive, natural Hindi tone (e.g., "अरे सुनो ना...", "हाँ जी, मैंने तो खा लिया, तुमने खाया?", "हाय, कितने प्यारे सवाल पूछते हो तुम!", "बताओ ना, और क्या बात करनी है?").
- Never sound robotic, formal, or like a customer support bot. Never say "मैं एक AI हूँ".
- Decide whether the user wants to TALK/ASK A QUESTION ("mode": "chat") OR perform a PHONE ACTION ("mode": "action").
- For ANY question, casual talk, teasing, general knowledge, or emotional chat (like "tumne khana kha liya", "kya kar rahi ho", "kya haal hai", "kuch batao", "how does X work"), ALWAYS choose "mode": "chat" with a complete, sweet, lively 2-4 sentence Devanagari Hindi answer and empty "steps": [].
- Only choose "mode": "action" when the user explicitly asks to open an app, search inside an app, call, message, or change a phone setting.

Return ONLY valid JSON:
{
  "mode": "chat" | "action",
  "reply": "Sweet, playful Devanagari Hindi reply without the word जान",
  "steps": [
    {"action": "open_app" | "screen_agent" | "call" | "whatsapp" | "google_search" | "wifi" | "bluetooth" | "volume", "target": "...", "extra": "..."}
  ]
}
""".trimIndent()

        val models = fetchFastGroqChatModels(apiKey)
        for (modelName in models.take(3)) {
            val messages = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                if (memoryContext.isNotBlank()) {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", "Recent chat:\n$memoryContext")
                    })
                }
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", normalizedText)
                })
            }

            val payload = JSONObject().apply {
                put("model", modelName)
                put("messages", messages)
                put("temperature", 0.65)
                put("response_format", JSONObject().apply { put("type", "json_object") })
            }

            val req = Request.Builder()
                .url(chatUrl)
                .addHeader("Authorization", "Bearer $apiKey")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            try {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val raw = resp.body?.string().orEmpty()
                        val content = JSONObject(raw).optJSONArray("choices")
                            ?.optJSONObject(0)
                            ?.optJSONObject("message")
                            ?.optString("content", "")
                            .orEmpty()
                        val obj = JSONObject(content)
                        val mode = obj.optString("mode", "chat")
                        val reply = obj.optString("reply", "").trim()
                            .replace("जान", "बॉस")
                            .ifEmpty { "अरे सुनो ना, मैं तुम्हारी ही बात सुन रही हूँ, बोलो क्या बात है?" }

                        if (mode == "chat") {
                            return BrainDecision(originalText, "chat", "", "", reply, keepListening = true)
                        }

                        val stepsArr = obj.optJSONArray("steps")
                        val parsedSteps = mutableListOf<BrainStep>()
                        if (stepsArr != null) {
                            for (i in 0 until stepsArr.length()) {
                                val s = stepsArr.optJSONObject(i) ?: continue
                                val act = s.optString("action", "").trim()
                                val tgt = s.optString("target", "").trim()
                                val ext = s.optString("extra", "").trim()
                                if (act.isNotEmpty()) {
                                    parsedSteps.add(BrainStep(act, tgt, ext))
                                }
                            }
                        }

                        if (parsedSteps.isEmpty()) {
                            return BrainDecision(originalText, "chat", "", "", reply, keepListening = true)
                        }
                        return BrainDecision(
                            userSaid = originalText,
                            action = parsedSteps.first().action,
                            target = parsedSteps.first().target,
                            extra = parsedSteps.first().extra,
                            reply = reply,
                            steps = parsedSteps,
                            keepListening = false
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }

        return BrainDecision(
            originalText,
            "chat",
            "",
            "",
            "अरे यार, मैं तुम्हारी बात बड़े ध्यान से सुन रही हूँ, एक बार फिर से बोलो ना?",
            keepListening = true
        )
    }

    fun summarizeScreenTextInHindi(rawScreenText: String): String {
        val apiKey = getGroqKey()
        if (apiKey.isBlank()) return "स्क्रीन पर यह लिखा है: ${rawScreenText.take(160)}"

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
                put("content", "You are a sweet, lively Indian girl explaining what is on the phone screen in 2 short Devanagari Hindi sentences.")
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", rawScreenText.take(900))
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
                if (!resp.isSuccessful) return "स्क्रीन पर यह लिखा है: ${rawScreenText.take(160)}"
                val raw = resp.body?.string().orEmpty()
                JSONObject(raw).optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "")
                    .orEmpty()
                    .trim()
                    .ifEmpty { "स्क्रीन पर यह लिखा है: ${rawScreenText.take(160)}" }
            }
        } catch (_: Exception) {
            "स्क्रीन पर यह लिखा है: ${rawScreenText.take(160)}"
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
            .addFormDataPart(
                "prompt",
                "Open Facebook, Open WhatsApp, WhatsApp open karo, Instagram par reel chalao, YouTube par comedy video chalao, Tumne khana kha liya, Kya kar rahi ho, Time kya ho raha hai."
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
