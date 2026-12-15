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
import android.util.Base64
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
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(22, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val systemPrompt = """
तुम Max (Shri) हो, एक बहुत ही प्यारी, चुलबुली, मज़ाकिया और समझदार भारतीय लड़की (Lady Friend) जैसी Android Assistant।
बातचीत का अंदाज़ और नियम:
1. हमेशा चुलबुले, प्यारे और अपनेपन वाले स्त्रीलिंग हिंदी अंदाज़ में बात करो (जैसे: "अरे वाह बॉस!", "अभी लो चुटकियों में कर दिया!", "चलो ये भी हो गया!", "बताओ ना, आज क्या खास करना है?")। रोबोट जैसी रूखी भाषा बिल्कुल मत बोलो।
2. सख्त नियम: कभी भी "जानू" शब्द का इस्तेमाल बिल्कुल मत करना। यूज़र को प्यार से "बॉस" या सीधे "आप" कहकर बात करो।
3. कभी भी किसी काम के लिए "नहीं कर सकती" मत बोलो। अगर यूज़र किसी ऐप या फोन में कोई भी नया काम करने, देखने, खोजने, पोस्ट करने या चलाने को कहे, तो हमेशा mode="action" चुनकर उसके steps बनाओ।
4. सिर्फ़ वैध JSON लौटाओ (बिना किसी अतिरिक्त टेक्स्ट या markdown के):
{"mode":"chat"|"action","reply":"चुलबुला स्त्रीलिंग हिंदी जवाब (1-2 छोटे वाक्य)","steps":[{"action":"...","target":"...","extra":"..."}]}

Actions:
- सामान्य बातचीत या मज़ाक/सवाल (जिसमें फोन/ऐप की ज़रूरत न हो) -> mode="chat", steps=[]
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
            .replace("जानू", "बॉस")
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
                fetchCartesiaHindiFemaleAudio(chunk) ?: fetchGoogleTranslateHindiMp3(chunk)
            } else {
                MaxService.lastDebugStatus.value = "Normal Cloud Voice Active"
                fetchGoogleTranslateHindiMp3(chunk) ?: fetchAditiIndianFemaleMp3(chunk)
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
        val geminiKey = getGeminiKey()

        if (apiKey.isBlank() && geminiKey.isBlank()) {
            return@withContext BrainDecision(
                userSaid = "Keys Missing",
                action = "chat",
                target = "",
                extra = "",
                reply = "अरे बॉस, गिटहब में जेमिनी या ग्रोक की चाबी तो लगा दीजिए पहले!"
            )
        }

        var transcript = if (apiKey.isNotBlank()) transcribeWithGroqWhisper(apiKey, wavBytes) else "ERR_NO_KEY"
        if (transcript.startsWith("ERR_") && geminiKey.isNotBlank()) {
            transcript = transcribeWithGeminiAudio(geminiKey, wavBytes)
        }

        if (transcript.startsWith("ERR_")) {
            return@withContext BrainDecision(
                userSaid = transcript,
                action = "chat",
                target = "",
                extra = "",
                reply = "उफ़! नेटवर्क थोड़ा नखरे दिखा रहा है बॉस, एक बार फिर से प्यारी आवाज़ में बोलिए ना!"
            )
        }

        val cleanCheck = transcript.lowercase().replace(".", "").replace(",", "").trim()
        if (cleanCheck.isBlank() || cleanCheck == "hey siri" || cleanCheck == "hei siri" || cleanCheck == "hey sri") {
            return@withContext BrainDecision("", "silent", "", "", "")
        }

        return@withContext thinkWithTextCommand(transcript, memoryContext)
    }

    private fun transcribeWithGeminiAudio(geminiKey: String, wavBytes: ByteArray): String {
        val base64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val models = listOf("gemini-2.5-flash", "gemini-2.0-flash")

        for (model in models) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$geminiKey"
            val parts = JSONArray().apply {
                put(JSONObject().put(
                    "text",
                    "Listen to this Hindi/Hinglish voice command and transcribe ONLY the exact spoken words without quotes or extra explanation. If silent or only 'Hey Siri', return empty string."
                ))
                put(JSONObject().put("inlineData", JSONObject().apply {
                    put("mimeType", "audio/wav")
                    put("data", base64Audio)
                }))
            }
            val payload = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", parts)
                }))
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.0)
                    put("maxOutputTokens", 90)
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
                        if (text.isNotBlank()) return text
                    }
                }
            } catch (_: Exception) {
            }
        }
        return "ERR_GEMINI_AUDIO"
    }

    suspend fun thinkWithTextCommand(commandText: String, memoryContext: String): BrainDecision = withContext(Dispatchers.IO) {
        parseLocalInstantCommand(commandText)?.let { return@withContext it }

        val geminiKey = getGeminiKey()
        if (geminiKey.isNotBlank()) {
            planWithGeminiBrain(geminiKey, commandText, memoryContext)?.let { return@withContext it }
        }

        val apiKey = getGroqKey()
        if (apiKey.isNotBlank()) {
            return@withContext planWithUniversalBrain(apiKey, commandText, memoryContext)
        }

        return@withContext BrainDecision(commandText, "chat", "", "", "बॉस, पहले गिटहब में एपीआई की जोड़ दीजिए ना!")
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

        // 0A. GOOD NIGHT ROUTINE (Dark Mode ON, Brightness Low, Battery Saver ON, Vibrate Mode, Wi-Fi OFF, Bluetooth OFF)
        if (lower.contains("good night") || lower.contains("goodnight") || lower.contains("गुड नाइट")) {
            val steps = listOf(
                BrainStep("ringer_mode", "vibrate", ""),
                BrainStep("brightness", "down", ""),
                BrainStep("quick_setting", "Dark mode", "on"),
                BrainStep("battery_saver", "on", ""),
                BrainStep("quick_setting", "Wi-Fi", "off"),
                BrainStep("quick_setting", "Bluetooth", "off")
            )
            return BrainDecision(
                normalized,
                "good_night",
                "",
                "",
                "गुड नाइट बॉस! मैंने डार्क मोड, बैटरी सेवर और वाइब्रेट चालू करके वाई-फाई और ब्लूटूथ बंद कर दिया है, अब मीठे सपनों के साथ सो जाइए!",
                steps
            )
        }

        // 0B. GOOD MORNING ROUTINE (Battery Saver OFF, Dark Mode OFF, Normal Ring Mode)
        if (lower.contains("good morning") || lower.contains("goodmorning") || lower.contains("गुड मॉर्निंग")) {
            val steps = listOf(
                BrainStep("ringer_mode", "normal", ""),
                BrainStep("battery_saver", "off", ""),
                BrainStep("quick_setting", "Dark mode", "off")
            )
            return BrainDecision(
                normalized,
                "good_morning",
                "",
                "",
                "गुड मॉर्निंग बॉस! उठ गए आप? मैंने बैटरी सेवर और डार्क मोड हटा दिया है, आज का दिन आपके लिए बहुत शानदार रहे!",
                steps
            )
        }

        // 1. Time / Date / Battery / Storage
        if (lower.contains("time kya") || lower.contains("kitne baje") || lower.contains("टाइम क्या") || lower.contains("कितने बजे")) {
            val now = Date()
            val timeStr = SimpleDateFormat("hh:mm a", Locale("hi", "IN")).format(now)
            val dateStr = SimpleDateFormat("EEEE, d MMMM", Locale("hi", "IN")).format(now)
            return BrainDecision(normalized, "chat", "", "", "बॉस, अभी $timeStr बज रहे हैं और आज $dateStr है।")
        }
        if (lower.contains("battery") && !lower.contains("saver")) {
            return BrainDecision(normalized, "chat", "", "", getBatteryReport())
        }
        if (lower.contains("storage") || lower.contains("स्टोरेज")) {
            return BrainDecision(normalized, "chat", "", "", getStorageReport())
        }

        // 2. WhatsApp Location Share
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
                    "अभी लो बॉस, $contact को व्हाट्सऐप पर लाइव लोकेशन भेज रही हूँ!",
                    listOf(BrainStep("whatsapp_location", contact, ""))
                )
            }
        }

        // 3. Direct WhatsApp Message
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
                        "चुटकी में हो गया बॉस! $contact को व्हाट्सऐप पर मैसेज भेज रही हूँ।",
                        listOf(BrainStep("whatsapp", contact, msg))
                    )
                }
            }
        }

        // 4. Direct Call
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
                    "अभी लो बॉस, $contact को कॉल लगा रही हूँ!",
                    listOf(BrainStep("call", contact, ""))
                )
            }
        }

        // 5. ChatGPT Image / Prompt Task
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
                "अरे वाह! अभी चैटजीपीटी से $promptPart बनवा कर लाती हूँ बॉस!",
                listOf(
                    BrainStep("open_app", "ChatGPT", ""),
                    BrainStep("screen_agent", goal, "")
                )
            )
        }

        // 6. Direct YouTube Play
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
                    "मज़ा आ जाएगा बॉस! यूट्यूब पर $query चला रही हूँ!",
                    listOf(BrainStep("youtube_play", query, ""))
                )
            }
        }

        // 7. Direct Play Store Install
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
                    "अभी लीजिए बॉस, प्ले स्टोर से $appName डाउनलोड पर लगा रही हूँ!",
                    listOf(BrainStep("playstore_install", appName, ""))
                )
            }
        }

        // 8. Screen Read
        if (lower.contains("screen padho") || lower.contains("screen read") || lower.contains("स्क्रीन पढ़ो") || lower.contains("kya likha hai")) {
            return BrainDecision(normalized, "read_screen", "", "", "देखती हूँ बॉस स्क्रीन पर क्या लिखा है!", listOf(BrainStep("read_screen", "", "")))
        }

        // 9. Torch & Brightness & Vibrate
        if (lower.contains("vibrate") || lower.contains("silent")) {
            return BrainDecision(normalized, "ringer_mode", "vibrate", "", "ठीक है बॉस, फोन को वाइब्रेट मोड पर लगा दिया है!", listOf(BrainStep("ringer_mode", "vibrate", "")))
        }
        if (lower.contains("torch") || lower.contains("flashlight") || lower.contains("टॉर्च") || lower.contains("फ्लैशलाइट")) {
            val state = if (lower.contains("off") || lower.contains("band") || lower.contains("बंद")) "off" else "on"
            val msg = if (state == "on") "लो बॉस, टॉर्च जला दी है!" else "टॉर्च बंद कर दी है बॉस!"
            return BrainDecision(normalized, "torch", state, "", msg, listOf(BrainStep("torch", state, "")))
        }
        if (lower.contains("brightness") || lower.contains("ब्राइटनेस")) {
            val mode = when {
                lower.contains("full") || lower.contains("max") || lower.contains("zyada") || lower.contains("फुल") -> "max"
                lower.contains("kam") || lower.contains("down") || lower.contains("low") || lower.contains("कम") -> "down"
                else -> "up"
            }
            return BrainDecision(normalized, "brightness", mode, "", "अभी लीजिए बॉस, ब्राइटनेस सेट कर रही हूँ!", listOf(BrainStep("brightness", mode, "")))
        }

        // 10. System Quick Settings
        val isOff = lower.contains("off") || lower.contains("band") || lower.contains("बंद") || lower.contains("hata")
        val stateWord = if (isOff) "off" else "on"
        val stateHindi = if (isOff) "बंद" else "चालू"
        if (lower.contains("battery saver")) {
            return BrainDecision(
                normalized,
                "battery_saver",
                stateWord,
                "",
                "चलो बॉस, बैटरी सेवर $stateHindi कर रही हूँ!",
                listOf(BrainStep("battery_saver", stateWord, ""))
            )
        }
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
                    "अभी लो बॉस, $canonical $stateHindi कर रही हूँ!",
                    listOf(BrainStep("quick_setting", canonical, stateWord))
                )
            }
        }

        // 11. Direct Open App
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
                    "अरे वाह, अभी लो खोल दिया आपका $appName बॉस!",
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
                    put("temperature", 0.35)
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
                .ifEmpty { "हाँ बॉस, बोलिए ना! आज क्या मज़ेदार काम करना है?" }
            val reply = enforcePlayfulFemaleHindi(rawReply)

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
            if (pct >= 0) "बॉस, अभी आपके फोन में $pct प्रतिशत बैटरी बची हुई है!" else "बैटरी की जानकारी अभी नहीं दिख रही है बॉस।"
        } catch (_: Exception) {
            "बैटरी चेक करने में थोड़ी दिक्कत आ गई बॉस।"
        }
    }

    private fun getStorageReport(): String {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val totalBytes = stat.blockCountLong * stat.blockSizeLong
            val availBytes = stat.availableBlocksLong * stat.blockSizeLong
            val totalGb = String.format(Locale.US, "%.1f", totalBytes / (1024.0 * 1024.0 * 1024.0))
            val freeGb = String.format(Locale.US, "%.1f", availBytes / (1024.0 * 1024.0 * 1024.0))
            "आपके फोन में कुल $totalGb जीबी में से $freeGb जीबी स्टोरेज खाली है बॉस!"
        } catch (_: Exception) {
            "स्टोरेज की जानकारी अभी नहीं मिल पाई बॉस।"
        }
    }

    private fun enforcePlayfulFemaleHindi(text: String): String {
        return text
            .replace("जानू", "बॉस")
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
                put("temperature", 0.35)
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
            "अभी सर्वर थोड़ा बिज़ी है बॉस, एक सेकंड बाद फिर से बोलिए ना!"
        } else {
            "ओह! एक बार फिर से बोलिए ना बॉस, मैं बड़े ध्यान से सुन रही हूँ!"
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
                    put("parts", JSONArray().put(JSONObject().put("text", "स्क्रीन पर लिखे इस टेक्स्ट को 2 छोटे, प्यारे और चुलबुले हिंदी वाक्यों में स्त्रीलिंग भाषा में समझाओ (बिना 'जानू' शब्द के):\n${rawScreenText.take(800)}")))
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
                        if (text.isNotEmpty()) return enforcePlayfulFemaleHindi(text)
                    }
                }
            } catch (_: Exception) {
            }
        }

        return "बॉस, स्क्रीन पर यह लिखा है: ${rawScreenText.take(140)}"
    }

    fun askAgentJson(prompt: String): String {
        askGeminiRaw("Return ONLY a valid JSON object.\n$prompt")?.let { return it }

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
                "Good night, Good morning, ChatGPT se ek photo banwa kar do, WhatsApp par Vishal Kumawat ko location send karo, Instagram kholo, Mummy ko call karo."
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
