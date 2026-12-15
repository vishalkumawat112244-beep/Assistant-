package com.vishal.max

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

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

    companion object {
        const val PREFS_NAME = "max_voice_prefs"
        const val KEY_USE_CARTESIA = "use_cartesia_voice"
        const val KEY_USE_NORMAL_CLOUD = "use_normal_cloud_voice"
        const val KEY_BACKGROUND_WAKE = "enable_background_wake"
        const val PREFERRED_CARTESIA_VOICE_ID = "4459a9a5-69d6-4680-b970-e13dc51845b6"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(28, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    private val systemPrompt = """
तुम Max हो, एक आज्ञाकारी और समझदार भारतीय महिला Android Assistant।
नियम:
1. कभी भी किसी काम के लिए "नहीं कर सकती" मत बोलो। अगर यूज़र किसी ऐप या फोन में कोई भी नया काम करने, देखने, खोजने, पोस्ट करने या चलाने को कहे, तो हमेशा mode="action" चुनकर उसके steps बनाओ।
2. हमेशा स्त्रीलिंग हिंदी ("कर रही हूँ", "खोल रही हूँ", "देख रही हूँ") में 1 छोटे वाक्य में जवाब दो।
3. सिर्फ़ वैध JSON लौटाओ (बिना किसी अतिरिक्त टेक्स्ट या markdown के):
{"mode":"chat"|"action","reply":"स्त्रीलिंग हिंदी जवाब","steps":[{"action":"...","target":"...","extra":"..."}]}

Actions:
- केवल सामान्य बातचीत या जनरल नॉलेज सवाल (जिसमें फोन/ऐप की ज़रूरत न हो) -> mode="chat", steps=[]
- किसी भी ऐप (Instagram, ChatGPT, Meesho, Amazon, Pinterest, Chrome, Maps, YouTube, Settings आदि) में कोई भी नया काम करना, देखना, सर्च करना या बनवाना -> [{"action":"open_app","target":"App Name","extra":""},{"action":"screen_agent","target":"Clear step-by-step English goal for screen agent","extra":""}]
- अभी खुली हुई स्क्रीन पढ़ना या देखना -> [{"action":"read_screen","target":"","extra":""}]
- Google पर कुछ खोजना -> [{"action":"google_search","target":"search query","extra":""}]
""".trimIndent()

    private var mediaPlayer: MediaPlayer? = null

    private fun getGroqKey(): String {
        val raw = BuildConfig.GROQ_API_KEY.trim()
        return if (raw.startsWith("Gsk_")) "gsk_" + raw.substring(4) else raw
    }

    private fun getCartesiaKey(): String {
        return try {
            BuildConfig.CARTESIA_API_KEY.trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun getGeminiKey(): String {
        return try {
            BuildConfig.GEMINI_API_KEY.trim()
        } catch (_: Exception) {
            ""
        }
    }

    fun stopSpeaking() {
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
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
            .replace("\n", " ")
            .trim()
        if (clean.isEmpty()) return@withContext

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val useCartesia = prefs.getBoolean(KEY_USE_CARTESIA, true)
        val useNormal = prefs.getBoolean(KEY_USE_NORMAL_CLOUD, false)

        if (!useCartesia && !useNormal) {
            MaxService.lastDebugStatus.value = "Dono Voice Toggles OFF hain"
            return@withContext
        }

        val chunks = splitIntoShortChunks(clean)
        for (chunk in chunks) {
            val audioBytes: ByteArray? = if (useCartesia) {
                fetchCartesiaHindiFemaleAudio(chunk)
            } else {
                MaxService.lastDebugStatus.value = "Normal Cloud Voice Active"
                fetchAditiIndianFemaleMp3(chunk) ?: fetchGoogleTranslateHindiMp3(chunk)
            }

            if (audioBytes != null && audioBytes.size > 300) {
                playAudioBytes(audioBytes, if (useCartesia) "max_cartesia.mp3" else "max_normal.mp3")
            }
        }
    }

    private fun splitIntoShortChunks(text: String): List<String> {
        if (text.length <= 140) return listOf(text)
        val sentences = text.split(Regex("(?<=[।.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        val result = mutableListOf<String>()
        var buf = StringBuilder()
        for (s in sentences) {
            if (buf.length + s.length > 140 && buf.isNotEmpty()) {
                result.add(buf.toString().trim())
                buf = StringBuilder(s)
            } else {
                if (buf.isNotEmpty()) buf.append(" ")
                buf.append(s)
            }
        }
        if (buf.isNotEmpty()) result.add(buf.toString().trim())
        return result.take(3)
    }

    private fun fetchCartesiaHindiFemaleAudio(text: String): ByteArray? {
        val apiKey = getCartesiaKey()
        if (apiKey.isBlank()) {
            MaxService.lastDebugStatus.value = "Cartesia API Key missing in APK"
            return null
        }

        val payload = JSONObject().apply {
            put("model_id", "sonic-3")
            put("transcript", text)
            put("voice", JSONObject().apply {
                put("mode", "id")
                put("id", PREFERRED_CARTESIA_VOICE_ID)
            })
            put("language", "hi")
            put("output_format", JSONObject().apply {
                put("container", "mp3")
                put("bit_rate", 128000)
                put("sample_rate", 44100)
            })
        }

        val req = Request.Builder()
            .url("https://api.cartesia.ai/tts/bytes")
            .addHeader("X-API-Key", apiKey)
            .addHeader("Cartesia-Version", "2025-04-16")
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val bytes = resp.body?.bytes()
                    if (bytes != null && bytes.size > 300) {
                        MaxService.lastDebugStatus.value = "Cartesia Voice Active!"
                        return bytes
                    }
                } else {
                    val errBody = resp.body?.string().orEmpty().take(90)
                    MaxService.lastDebugStatus.value = "Cartesia HTTP ${resp.code}: $errBody"
                }
                null
            }
        } catch (e: Exception) {
            MaxService.lastDebugStatus.value = "Cartesia Net: ${e.message}"
            null
        }
    }

    private fun fetchAditiIndianFemaleMp3(text: String): ByteArray? {
        return try {
            val formBody = FormBody.Builder()
                .add("msg", text)
                .add("lang", "Aditi")
                .add("source", "ttsmp3")
                .build()

            val req = Request.Builder()
                .url("https://ttsmp3.com/makemp3_new.php")
                .addHeader("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
                .addHeader("Referer", "https://ttsmp3.com/text-to-speech/Hindi/")
                .post(formBody)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val jsonStr = resp.body?.string().orEmpty()
                val mp3Url = JSONObject(jsonStr).optString("URL", "").trim()
                if (mp3Url.isEmpty() || !mp3Url.startsWith("http")) return null

                val audioReq = Request.Builder().url(mp3Url).get().build()
                client.newCall(audioReq).execute().use { audioResp ->
                    if (!audioResp.isSuccessful) return null
                    audioResp.body?.bytes()
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchGoogleTranslateHindiMp3(text: String): ByteArray? {
        val url = HttpUrl.Builder()
            .scheme("https")
            .host("translate.googleapis.com")
            .addPathSegment("translate_tts")
            .addQueryParameter("ie", "UTF-8")
            .addQueryParameter("client", "tw-ob")
            .addQueryParameter("tl", "hi")
            .addQueryParameter("q", text)
            .build()

        val req = Request.Builder()
            .url(url)
            .addHeader("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            .get()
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

    private suspend fun playAudioBytes(bytes: ByteArray, fileName: String) = suspendCancellableCoroutine { cont ->
        stopSpeaking()
        val tempFile = File(context.cacheDir, fileName)
        try {
            FileOutputStream(tempFile).use { it.write(bytes) }
            val mp = MediaPlayer()
            mediaPlayer = mp
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(tempFile.absolutePath)
            mp.setOnCompletionListener {
                stopSpeaking()
                if (cont.isActive) cont.resume(Unit)
            }
            mp.setOnErrorListener { _, _, _ ->
                stopSpeaking()
                if (cont.isActive) cont.resume(Unit)
                true
            }
            mp.prepare()
            mp.start()
        } catch (_: Exception) {
            stopSpeaking()
            if (cont.isActive) cont.resume(Unit)
        }
    }

    suspend fun thinkWithGroqAudio(wavBytes: ByteArray, memoryContext: String): BrainDecision = withContext(Dispatchers.IO) {
        val apiKey = getGroqKey()
        if (apiKey.isBlank()) {
            return@withContext BrainDecision(
                userSaid = "Groq Key Missing",
                action = "chat",
                target = "",
                extra = "",
                reply = "गिटहब में ग्रोक एपीआई की सेट नहीं है, पहले वो जोड़ दीजिए।"
            )
        }

        val transcript = transcribeWithGroqWhisper(apiKey, wavBytes)
        if (transcript.startsWith("ERR_")) {
            return@withContext BrainDecision(
                userSaid = transcript,
                action = "chat",
                target = "",
                extra = "",
                reply = "नेटवर्क में थोड़ी दिक्कत आ रही है, एक बार फिर से बोलिए ना।"
            )
        }

        val cleanCheck = transcript.lowercase().replace(".", "").replace(",", "").trim()
        if (cleanCheck.isBlank() || cleanCheck == "hey siri" || cleanCheck == "hei siri" || cleanCheck == "hey sri") {
            return@withContext BrainDecision("", "silent", "", "", "")
        }

        return@withContext thinkWithTextCommand(transcript, memoryContext)
    }

    suspend fun thinkWithTextCommand(commandText: String, memoryContext: String): BrainDecision = withContext(Dispatchers.IO) {
        // Layer 1: Instant Offline Local Router (0 API calls)
        parseLocalInstantCommand(commandText)?.let { return@withContext it }

        // Layer 2: Gemini Free API Primary Brain (handles any new/custom task without "no")
        val geminiKey = getGeminiKey()
        if (geminiKey.isNotBlank()) {
            planWithGeminiBrain(geminiKey, commandText, memoryContext)?.let { return@withContext it }
        }

        // Layer 3: Groq Backup Brain
        val apiKey = getGroqKey()
        if (apiKey.isNotBlank()) {
            return@withContext planWithUniversalBrain(apiKey, commandText, memoryContext)
        }

        return@withContext BrainDecision(commandText, "chat", "", "", "कृपया गिटहब में जेमिनी या ग्रोक एपीआई की जोड़ें।")
    }

    private fun parseLocalInstantCommand(rawInput: String): BrainDecision? {
        val normalized = rawInput
            .replace(Regex("(?i)\\b(chet gpt|zgpt|chat gdp|chhat gpt|chatti paper)\\b"), "ChatGPT")
            .replace("Mammi", "Mummy", ignoreCase = true)
            .replace("kool karo", "call karo", ignoreCase = true)
            .replace("masum sirma", "Masoom Sharma", ignoreCase = true)
            .replace("Flight mood", "Flight mode", ignoreCase = true)
            .replace("Aeroplane mood", "Aeroplane mode", ignoreCase = true)
            .replace("WatsApp", "WhatsApp", ignoreCase = true)
            .replace("Visal Kumaoht", "Vishal Kumawat", ignoreCase = true)
            .replace("play gero", "play karo", ignoreCase = true)
            .replace("play kero", "play karo", ignoreCase = true)
            .replace("send kero", "send karo", ignoreCase = true)
            .replace("benva", "banwa", ignoreCase = true)
            .replace("benova", "banwa", ignoreCase = true)
            .trim()

        val lower = normalized.lowercase().replace("?", "").replace("।", "").replace(".", "").trim()

        if (lower.contains("time kya") || lower.contains("kitne baje") || lower.contains("टाइम क्या") || lower.contains("कितने बजे")) {
            val now = Date()
            val timeStr = SimpleDateFormat("hh:mm a", Locale("hi", "IN")).format(now)
            val dateStr = SimpleDateFormat("EEEE, d MMMM", Locale("hi", "IN")).format(now)
            return BrainDecision(normalized, "chat", "", "", "अभी $timeStr बज रहे हैं और आज $dateStr है।")
        }
        if (lower.contains("battery") || lower.contains("बैटरी")) {
            return BrainDecision(normalized, "chat", "", "", getBatteryReport())
        }
        if (lower.contains("storage") || lower.contains("स्टोरेज")) {
            return BrainDecision(normalized, "chat", "", "", getStorageReport())
        }

        // WhatsApp Location Share (checked BEFORE system Location setting)
        if (lower.contains("whatsapp") && lower.contains("location")) {
            val locRegex = Regex("(?i)whatsapp\\s+(?:par|pe|mein|se)?\\s*(.+?)\\s+(?:ko|को)\\s+.*location")
            val match = locRegex.find(normalized)
            val contact = match?.groupValues?.get(1)?.trim().orEmpty()
            if (contact.isNotEmpty()) {
                return BrainDecision(
                    normalized,
                    "whatsapp_location",
                    contact,
                    "",
                    "$contact को WhatsApp पर लाइव लोकेशन भेज रही हूँ।",
                    listOf(BrainStep("whatsapp_location", contact, ""))
                )
            }
        }

        // Direct WhatsApp Message
        if (lower.contains("whatsapp") && (lower.contains("bhejo") || lower.contains("send") || lower.contains("message") || lower.contains("भेजो"))) {
            val regex = Regex("(?i)whatsapp\\s+(?:par|pe|mein|se)?\\s*(.+?)\\s+(?:ko|को)\\s+(.+?)\\s+(?:bhejo|send karo|send|message bhejo|भेजो)$")
            val match = regex.find(normalized)
            if (match != null) {
                val contact = match.groupValues[1].trim()
                val msg = match.groupValues[2].replace(Regex("(?i)^(ka message|message)\\s+"), "").trim()
                if (contact.isNotEmpty() && msg.isNotEmpty()) {
                    return BrainDecision(
                        normalized,
                        "whatsapp",
                        contact,
                        msg,
                        "$contact को WhatsApp पर मैसेज भेज रही हूँ।",
                        listOf(BrainStep("whatsapp", contact, msg))
                    )
                }
            }
        }

        // Direct Call
        if (lower.contains("call karo") || lower.contains("call lagao") || lower.contains("कॉल करो") || lower.startsWith("call ")) {
            val contact = normalized
                .replace(Regex("(?i)(ko call karo|ko call lagao|को कॉल करो|call karo|call lagao|^call\\s+)"), "")
                .trim()
            if (contact.isNotEmpty()) {
                return BrainDecision(
                    normalized,
                    "call",
                    contact,
                    "",
                    "$contact को कॉल कर रही हूँ।",
                    listOf(BrainStep("call", contact, ""))
                )
            }
        }

        // ChatGPT Image / Prompt Task
        if (lower.contains("chatgpt")) {
            val promptPart = normalized
                .replace(Regex("(?i)(chatgpt\\s*(?:se|par|pe|mein)?|banwa kar do|bana kar do|banwa do|bana do)"), "")
                .trim()
                .ifEmpty { "a cool wallpaper image" }
            val goal = "In ChatGPT, tap the message input box, type 'Generate an image of $promptPart', and tap the Send button"
            return BrainDecision(
                normalized,
                "open_app",
                "ChatGPT",
                "",
                "ChatGPT पर $promptPart बनवा रही हूँ।",
                listOf(
                    BrainStep("open_app", "ChatGPT", ""),
                    BrainStep("screen_agent", goal, "")
                )
            )
        }

        // Direct YouTube Play
        if (lower.contains("youtube") && (lower.contains("play") || lower.contains("chalao") || lower.contains("sunao") || lower.contains("search"))) {
            val query = normalized
                .replace(Regex("(?i)(youtube\\s+(?:par|pe|mein)?|play karo|chalao|sunao|search karo)"), "")
                .trim()
            if (query.isNotEmpty()) {
                return BrainDecision(
                    normalized,
                    "youtube_play",
                    query,
                    "",
                    "YouTube पर $query चला रही हूँ।",
                    listOf(BrainStep("youtube_play", query, ""))
                )
            }
        }

        // Direct Play Store Install
        if (lower.contains("play store") && (lower.contains("download") || lower.contains("install"))) {
            val appName = normalized
                .replace(Regex("(?i)(play\\s*store\\s*(?:se|par|mein)?|download karo|install karo|download|install)"), "")
                .trim()
            if (appName.isNotEmpty()) {
                return BrainDecision(
                    normalized,
                    "playstore_install",
                    appName,
                    "",
                    "Play Store से $appName डाउनलोड कर रही हूँ।",
                     listOf(BrainStep("playstore_install", appName, ""))
                )
            }
        }

        // Screen Read
        if (lower.contains("screen padho") || lower.contains("screen read") || lower.contains("स्क्रीन पढ़ो") || lower.contains("kya likha hai")) {
            return BrainDecision(normalized, "read_screen", "", "", "स्क्रीन पढ़ रही हूँ।", listOf(BrainStep("read_screen", "", "")))
        }

        // Torch & Brightness
        if (lower.contains("torch") || lower.contains("flashlight") || lower.contains("टॉर्च") || lower.contains("फ्लैशलाइट")) {
            val state = if (lower.contains("off") || lower.contains("band") || lower.contains("बंद")) "off" else "on"
            val msg = if (state == "on") "टॉर्च चालू कर रही हूँ।" else "टॉर्च बंद कर रही हूँ।"
            return BrainDecision(normalized, "torch", state, "", msg, listOf(BrainStep("torch", state, "")))
        }
        if (lower.contains("brightness") || lower.contains("ब्राइटनेस")) {
            val mode = when {
                lower.contains("full") || lower.contains("max") || lower.contains("zyada") || lower.contains("फुल") -> "max"
                lower.contains("kam") || lower.contains("down") || lower.contains("low") || lower.contains("कम") -> "down"
                else -> "up"
            }
            return BrainDecision(normalized, "brightness", mode, "", "ब्राइटनेस बदल रही हूँ।", listOf(BrainStep("brightness", mode, "")))
        }

        // System Quick Settings
        val isOff = lower.contains("off") || lower.contains("band") || lower.contains("बंद")
        val stateWord = if (isOff) "off" else "on"
        val stateHindi = if (isOff) "बंद" else "चालू"
        val settingMap = listOf(
            "bluetooth" to "Bluetooth",
            "ब्लूटूथ" to "Bluetooth",
            "wi-fi" to "Wi-Fi",
            "wifi" to "Wi-Fi",
            "वाईफाई" to "Wi-Fi",
            "hotspot" to "Hotspot",
            "हॉटस्पॉट" to "Hotspot",
            "flight mode" to "Flight mode",
            "aeroplane mode" to "Flight mode",
            "airplane mode" to "Flight mode",
            "फ्लाइट मोड" to "Flight mode",
            "dark mode" to "Dark mode",
            "location" to "Location"
        )
        for ((key, canonical) in settingMap) {
            if (lower.contains(key)) {
                return BrainDecision(
                    normalized,
                    "quick_setting",
                    canonical,
                    stateWord,
                    "$canonical $stateHindi कर रही हूँ।",
                    listOf(BrainStep("quick_setting", canonical, stateWord))
                )
            }
        }

        // Direct Open App
        if (lower.endsWith("kholo") || lower.endsWith("open karo") || lower.startsWith("open ")) {
            val appName = normalized
                .replace(Regex("(?i)(kholo|open karo|खोलो|^open\\s+)"), "")
                .trim()
            if (appName.isNotEmpty() && appName.split(" ").size <= 3) {
                return BrainDecision(
                    normalized,
                    "open_app",
                    appName,
                    "",
                    "$appName खोल रही हूँ।",
                    listOf(BrainStep("open_app", appName, ""))
                )
            }
        }

        return null
    }

    private fun planWithGeminiBrain(
        geminiKey: String,
        transcript: String,
        memoryContext: String
    ): BrainDecision? {
        val models = listOf("gemini-2.5-flash", "gemini-2.0-flash", "gemini-1.5-flash")
        val userText = if (memoryContext.isNotBlank()) {
            "पिछली बात: ${memoryContext.takeLast(120)}\nनया आदेश: $transcript"
        } else {
            "नया आदेश: $transcript"
        }

        for (model in models) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$geminiKey"
            val payload = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                })
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", userText)))
                }))
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.2)
                    put("maxOutputTokens", 240)
                    put("responseMimeType", "application/json")
                })
            }

            val req = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            try {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val raw = resp.body?.string().orEmpty()
                        val content = JSONObject(raw)
                            .optJSONArray("candidates")
                            ?.optJSONObject(0)
                            ?.optJSONObject("content")
                            ?.optJSONArray("parts")
                            ?.optJSONObject(0)
                            ?.optString("text", "")
                            .orEmpty()
                        parseBrainJsonDecision(transcript, content)?.let { return it }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun askGeminiRaw(prompt: String): String? {
        val geminiKey = getGeminiKey()
        if (geminiKey.isBlank()) return null

        val models = listOf("gemini-2.5-flash", "gemini-2.0-flash")
        for (model in models) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$geminiKey"
            val payload = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                }))
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.0)
                    put("maxOutputTokens", 140)
                    put("responseMimeType", "application/json")
                })
            }

            val req = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            try {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val raw = resp.body?.string().orEmpty()
                        val text = JSONObject(raw)
                            .optJSONArray("candidates")
                            ?.optJSONObject(0)
                            ?.optJSONObject("content")
                            ?.optJSONArray("parts")
                            ?.optJSONObject(0)
                            ?.optString("text", "")
                            .orEmpty()
                            .trim()
                        if (text.contains("{") && text.contains("}")) return text
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun parseBrainJsonDecision(transcript: String, content: String): BrainDecision? {
        val start = content.indexOf('{')
        val end = content.lastIndexOf('}')
        if (start < 0 || end <= start) return null

        return try {
            val obj = JSONObject(content.substring(start, end + 1))
            val mode = obj.optString("mode", "chat")
            val rawReply = obj.optString("reply", "").trim()
                .ifEmpty { "बताइए, मैं सुन रही हूँ। आज क्या करना है?" }
            val reply = enforceFemaleHindi(rawReply)

            if (mode == "chat") {
                return BrainDecision(transcript, "chat", "", "", reply)
            }

            val stepsArr = obj.optJSONArray("steps")
            val parsedSteps = mutableListOf<BrainStep>()
            if (stepsArr != null) {
                for (i in 0 until stepsArr.length()) {
                    val s = stepsArr.optJSONObject(i) ?: continue
                    val act = s.optString("action", "").trim()
                    var tgt = s.optString("target", "").trim()
                    val ext = s.optString("extra", "").trim()
                    if (act == "screen_agent" && tgt.isBlank()) {
                        tgt = "Complete user request: $transcript"
                    }
                    if (act.isNotEmpty()) {
                        parsedSteps.add(BrainStep(act, tgt, ext))
                    }
                }
            }

            if (parsedSteps.isEmpty()) {
                return BrainDecision(transcript, "chat", "", "", reply)
            }
            BrainDecision(
                userSaid = transcript,
                action = parsedSteps.first().action,
                target = parsedSteps.first().target,
                extra = parsedSteps.first().extra,
                reply = reply,
                steps = parsedSteps
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun getBatteryReport(): String {
        return try {
            val ifilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val batteryStatus = context.registerReceiver(null, ifilter)
            val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val pct = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
            if (pct >= 0) "अभी फोन की बैटरी $pct प्रतिशत बची है।" else "बैटरी की जानकारी अभी नहीं दिख रही है।"
        } catch (_: Exception) {
            "बैटरी चेक करने में थोड़ी दिक्कत आ गई।"
        }
    }

    private fun getStorageReport(): String {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val totalBytes = stat.blockCountLong * stat.blockSizeLong
            val availBytes = stat.availableBlocksLong * stat.blockSizeLong
            val totalGb = String.format(Locale.US, "%.1f", totalBytes / (1024.0 * 1024.0 * 1024.0))
            val freeGb = String.format(Locale.US, "%.1f", availBytes / (1024.0 * 1024.0 * 1024.0))
            "आपके फोन में कुल $totalGb जीबी में से $freeGb जीबी स्टोरेज खाली है।"
        } catch (_: Exception) {
            "स्टोरेज की जानकारी अभी नहीं मिल पाई।"
        }
    }

    private fun enforceFemaleHindi(text: String): String {
        return text
            .replace("रहा हूँ", "रही हूँ")
            .replace("करता हूँ", "करती हूँ")
            .replace("सकता हूँ", "सकती हूँ")
            .replace("गया हूँ", "गई हूँ")
    }

    private fun planWithUniversalBrain(
        apiKey: String,
        transcript: String,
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

        val models = fetchLiveGroqModels(apiKey)

        var lastErrCode = 0
        for (modelName in models.take(4)) {
            val messages = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                if (memoryContext.isNotBlank()) {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", "संदर्भ: ${memoryContext.takeLast(120)}")
                    })
                }
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", transcript)
                })
            }

            val payload = JSONObject().apply {
                put("model", modelName)
                put("messages", messages)
                put("temperature", 0.2)
                put("max_tokens", 200)
            }

            val req = Request.Builder()
                .url(chatUrl)
                .addHeader("Authorization", "Bearer $apiKey")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            try {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        lastErrCode = resp.code
                    } else {
                        val raw = resp.body?.string().orEmpty()
                        val content = JSONObject(raw).optJSONArray("choices")
                            ?.optJSONObject(0)
                            ?.optJSONObject("message")
                            ?.optString("content", "")
                            .orEmpty()
                        parseBrainJsonDecision(transcript, content)?.let { return it }
                    }
                }
            } catch (_: Exception) {
            }
        }

        val errReply = if (lastErrCode == 429) {
            "अभी सर्वर व्यस्त है, कृपया एक बार फिर से बोलिए ना।"
        } else {
            "ओह! एक बार फिर से बोलिए ना, मैं सुन रही हूँ।"
        }
        return BrainDecision(transcript, "chat", "", "", errReply)
    }

    fun summarizeScreenTextInHindi(rawScreenText: String): String {
        val geminiKey = getGeminiKey()
        if (geminiKey.isNotBlank()) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$geminiKey"
            val payload = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", "स्क्रीन पर लिखे इस टेक्स्ट को 2 छोटे और विनम्र हिंदी वाक्यों में स्त्रीलिंग भाषा में समझाओ:\n${rawScreenText.take(800)}")))
                }))
            }
            val req = Request.Builder().url(url).post(payload.toString().toRequestBody("application/json".toMediaType())).build()
            try {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val text = JSONObject(resp.body?.string().orEmpty())
                            .optJSONArray("candidates")?.optJSONObject(0)
                            ?.optJSONObject("content")?.optJSONArray("parts")
                            ?.optJSONObject(0)?.optString("text", "").orEmpty().trim()
                        if (text.isNotEmpty()) return enforceFemaleHindi(text)
                    }
                }
            } catch (_: Exception) {
            }
        }

        return "स्क्रीन पर यह लिखा है: ${rawScreenText.take(140)}"
    }

    fun askAgentJson(prompt: String): String {
        // Primary: Gemini Free API (1,500 requests/day)
        askGeminiRaw("Return ONLY a valid JSON object.\n$prompt")?.let { return it }

        // Backup: Groq API
        val apiKey = getGroqKey()
        if (apiKey.isBlank()) return "{\"action\":\"fail\",\"reason\":\"API key missing\"}"

        val models = fetchLiveGroqModels(apiKey)
        val chatUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.groq.com")
            .addPathSegment("openai")
            .addPathSegment("v1")
            .addPathSegment("chat")
            .addPathSegment("completions")
            .build()

        var lastCode = 0
        for (modelName in models.take(4)) {
            val messages = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", "Return ONLY valid JSON object.")
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", prompt)
                })
            }

            val payload = JSONObject().apply {
                put("model", modelName)
                put("messages", messages)
                put("temperature", 0.0)
                put("max_tokens", 120)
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
                        if (content.contains("{") && content.contains("}")) return content
                    }
                }
            } catch (e: Exception) {
                return "{\"action\":\"fail\",\"reason\":\"${e.message ?: "net_error"}\"}"
            }
        }
        return "{\"action\":\"fail\",\"reason\":\"HTTP $lastCode\"}"
    }

    private fun fetchLiveGroqModels(apiKey: String): List<String> {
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

        val liveList = mutableListOf<String>()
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
                                !id.contains("guard", ignoreCase = true) &&
                                !id.contains("prompt", ignoreCase = true) &&
                                !id.contains("compound", ignoreCase = true) &&
                                !id.contains("safeguard", ignoreCase = true) &&
                                !id.contains("orpheus", ignoreCase = true)
                            ) {
                                liveList.add(id)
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
            "meta-llama/llama-4-scout-17b-16e-instruct",
            "qwen/qwen3-32b"
        )
        val ordered = mutableListOf<String>()
        for (p in preferred) {
            if (liveList.contains(p)) ordered.add(p)
        }
        for (m in liveList) {
            if (!ordered.contains(m)) ordered.add(m)
        }
        if (ordered.isEmpty()) {
            ordered.add("llama-3.1-8b-instant")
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
                "ChatGPT se ek photo banwa kar do, WhatsApp par Vishal Kumawat ko location send karo, Instagram par New Reel check karo, Mummy ko call karo, Flight mode on karo."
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
}
