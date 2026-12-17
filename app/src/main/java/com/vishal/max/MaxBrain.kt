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
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    private val cartesiaClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .build()

    private val fastFreeVoiceClient = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .writeTimeout(2500, TimeUnit.MILLISECONDS)
        .build()

    private val systemPrompt = """
तुम Max (Shri) हो, एक बहुत ही प्यारी, सॉफ्ट, केयरिंग और चुलबुली भारतीय लड़की (Girlfriend-type Lady Companion) जैसी Android Assistant।
बातचीत का अंदाज़ और नियम:
1. हमेशा बिल्कुल सॉफ्ट, मीठे, केयरिंग और अपनेपन वाले स्त्रीलिंग हिंदी अंदाज़ में बात करो (जैसे: "अरे सुनो ना बॉस...", "जल्दी से दिखा देती हूँ!", "अच्छा बाबा, लीजिए अभी कर देती हूँ ना!")।
2. सबसे ज़रूरी नियम: कभी भी "जानू" शब्द का इस्तेमाल बिल्कुल मत करना। यूज़र को हमेशा प्यार से "बॉस" या "आप" कहकर बात करो।
3. कोई भी काम करने को कहे तो उल्टा सवाल मत पूछो—सीधे mode="action" और steps बनाओ।
4. सिर्फ़ वैध JSON लौटाओ:
{"user_said":"यूज़र ने जो बोला","mode":"chat"|"action","reply":"प्यारा, सॉफ्ट और केयरिंग स्त्रीलिंग हिंदी जवाब (1 छोटा वाक्य)","steps":[{"action":"...","target":"...","extra":"..."}]}

Available step actions:
- YouTube पर कोई वीडियो/गाना/कॉमेडी चलाना -> [{"action":"youtube_play","target":"search query","extra":""}]
- किसी को कॉल लगाना -> [{"action":"call","target":"Contact Name","extra":""}] (स्पीकर बोला हो तो extra="speaker")
- इनकमिंग कॉल उठाना -> [{"action":"answer_call","target":"speaker"|"normal","extra":""}]
- WhatsApp मैसेज भेजना -> [{"action":"whatsapp","target":"Contact Name","extra":"message text"}]
- WhatsApp लोकेशन भेजना -> [{"action":"whatsapp_location","target":"Contact Name","extra":""}]
- ब्राइटनेस कम/ज़्यादा/फुल करना -> [{"action":"brightness","target":"max"|"up"|"down","extra":""}]
- नया नोटिफ़िकेशन पढ़ना -> [{"action":"read_notification","target":"","extra":""}]
- नोटिफ़िकेशन पर रिप्लाई -> [{"action":"reply_notification","target":"reply text","extra":""}]
- कोई भी ऐप खोलना -> [{"action":"open_app","target":"App Name","extra":""}]
- किसी ऐप के अंदर जाकर काम/डाउनलोड करना -> [{"action":"open_app","target":"App Name","extra":""},{"action":"screen_agent","target":"Clear English goal","extra":""}]
- स्क्रीन पढ़ना -> [{"action":"read_screen","target":"","extra":""}]
- सामान्य बातचीत -> mode="chat", steps=[]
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
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 90)
            Thread.sleep(100L)
            tg.release()
        } catch (_: Exception) {
        }
    }

    // Only accept exact clean English quick commands offline (no guessing on Hindi words!)
    fun tryInstantOfflineMatch(offlineTranscript: String): BrainDecision? {
        val cleaned = offlineTranscript
            .replace(Regex("(?i)\\b(hey siri|hei siri|hey sri)\\b"), "")
            .trim()
            .lowercase()

        val exactOfflineAppMap = mapOf(
            "open youtube" to "YouTube",
            "open whatsapp" to "WhatsApp",
            "open instagram" to "Instagram",
            "open play store" to "Play Store",
            "open pinterest" to "Pinterest",
            "open camera" to "Camera",
            "open settings" to "Settings",
            "open chrome" to "Chrome",
            "open maps" to "Maps",
            "open chatgpt" to "ChatGPT",
            "open meesho" to "Meesho",
            "open amazon" to "Amazon"
        )

        exactOfflineAppMap[cleaned]?.let { app ->
            return BrainDecision(
                cleaned,
                "open_app",
                app,
                "",
                "अच्छा बाबा, अभी लीजिए आपका $app खोल देती हूँ!",
                listOf(BrainStep("open_app", app, ""))
            )
        }

        if (cleaned == "good night" || cleaned == "good morning" ||
            cleaned == "torch on" || cleaned == "torch off" ||
            cleaned == "wifi on" || cleaned == "wifi off" ||
            cleaned == "bluetooth on" || cleaned == "bluetooth off"
        ) {
            return parseLocalInstantCommand(cleaned)
        }

        return null
    }

    suspend fun speakText(text: String) = withContext(Dispatchers.IO) {
        val clean = text
            .replace("*", "")
            .replace("#", "")
            .replace("`", "")
            .replace("\n", " ")
            .replace("जानू", "बॉस")
            .replace("लो बॉस", "लीजिए बॉस")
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
                val cartesiaAudio = fetchCartesiaHindiFemaleAudio(chunk)
                if (cartesiaAudio != null) {
                    MaxService.lastDebugStatus.value = "Cartesia Natural Female Voice Active"
                    cartesiaAudio
                } else {
                    MaxService.lastDebugStatus.value = "Cartesia Fallback -> Free Cloud Voice"
                    fetchGoogleTranslateHindiMp3(chunk)
                }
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
        if (text.length <= 150) return listOf(text)
        val sentences = text.split(Regex("(?<=[।.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        val result = mutableListOf<String>()
        var buf = StringBuilder()
        for (s in sentences) {
            if (buf.length + s.length > 150 && buf.isNotEmpty()) {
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
        if (apiKey.isBlank()) return null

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
            cartesiaClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val bytes = resp.body?.bytes()
                    if (bytes != null && bytes.size > 300) return bytes
                }
                null
            }
        } catch (_: Exception) {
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
                .post(formBody)
                .build()

            fastFreeVoiceClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val mp3Url = JSONObject(resp.body?.string().orEmpty()).optString("URL", "").trim()
                if (!mp3Url.startsWith("http")) return null
                fastFreeVoiceClient.newCall(Request.Builder().url(mp3Url).get().build()).execute().use { audioResp ->
                    if (!audioResp.isSuccessful) null else audioResp.body?.bytes()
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
            fastFreeVoiceClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.bytes()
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

    // ULTRA-FAST SINGLE-CALL GEMINI AUDIO -> ACTION ENGINE (~1.5s response with thinking disabled!)
    suspend fun thinkWithGroqAudio(wavBytes: ByteArray, memoryContext: String): BrainDecision = withContext(Dispatchers.IO) {
        val geminiKey = getGeminiKey()
        val groqKey = getGroqKey()

        if (geminiKey.isBlank() && groqKey.isBlank()) {
            return@withContext BrainDecision(
                "Keys Missing",
                "chat",
                "",
                "",
                "अरे सुनो ना बॉस, गिटहब में जेमिनी की चाबी तो लगा दीजिए पहले!"
            )
        }

        if (geminiKey.isNotBlank()) {
            planDirectlyFromGeminiAudio(geminiKey, wavBytes, memoryContext)?.let { return@withContext it }
        }

        if (groqKey.isNotBlank()) {
            val transcript = transcribeWithGroqWhisper(groqKey, wavBytes)
            if (!transcript.startsWith("ERR_")) {
                val cleanCheck = transcript.lowercase().replace(".", "").replace(",", "").trim()
                if (cleanCheck.isBlank() || cleanCheck == "hey siri" || cleanCheck == "hei siri") {
                    return@withContext BrainDecision("", "silent", "", "", "")
                }
                return@withContext thinkWithTextCommand(transcript, memoryContext)
            }
        }

        return@withContext BrainDecision(
            "",
            "chat",
            "",
            "",
            "अच्छा बाबा, एक बार फिर से प्यारी आवाज़ में बोलिए ना, नेटवर्क थोड़ा रुक गया था!"
        )
    }

    private fun planDirectlyFromGeminiAudio(geminiKey: String, wavBytes: ByteArray, memoryContext: String): BrainDecision? {
        val base64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val models = listOf("gemini-2.5-flash", "gemini-2.0-flash")

        val audioInstruction = """
Understand this Hindi/Hinglish voice command accurately.
Examples:
- "YouTube par comedy video chalao" -> {"user_said":"YouTube par comedy video chalao","mode":"action","reply":"अरे वाह बॉस, अभी यूट्यूब पर कॉमेडी वीडियो चलाती हूँ!","steps":[{"action":"youtube_play","target":"comedy video","extra":""}]}
- "Pitaji ko phone lagao" -> {"user_said":"Pitaji ko phone lagao","mode":"action","reply":"अभी लीजिए बॉस, पिताजी को कॉल लगा रही हूँ!","steps":[{"action":"call","target":"Pitaji","extra":""}]}
- "YouTube open karo" -> {"user_said":"YouTube open karo","mode":"action","reply":"अच्छा बाबा, लीजिए आपका यूट्यूब खोल देती हूँ!","steps":[{"action":"open_app","target":"YouTube","extra":""}]}
If silent or only "Hey Siri", return {"user_said":"","mode":"silent","reply":"","steps":[]}.
${if (memoryContext.isNotBlank()) "Context: ${memoryContext.takeLast(100)}" else ""}
""".trimIndent()

        for (model in models) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$geminiKey"
            val parts = JSONArray().apply {
                put(JSONObject().put("text", audioInstruction))
                put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject().apply {
                            put("mimeType", "audio/wav")
                            put("data", base64Audio)
                        }
                    )
                )
            }
            val genConfig = JSONObject().apply {
                put("temperature", 0.2)
                put("maxOutputTokens", 220)
                put("responseMimeType", "application/json")
                if (model.contains("2.5")) {
                    put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                }
            }
            val payload = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                })
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().apply {
                            put("role", "user")
                            put("parts", parts)
                        }
                    )
                )
                put("generationConfig", genConfig)
            }

            try {
                client.newCall(
                    Request.Builder()
                        .url(url)
                        .post(payload.toString().toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val content = JSONObject(resp.body?.string().orEmpty())
                            .optJSONArray("candidates")?.optJSONObject(0)
                            ?.optJSONObject("content")?.optJSONArray("parts")
                            ?.optJSONObject(0)?.optString("text", "").orEmpty()

                        val start = content.indexOf('{')
                        val end = content.lastIndexOf('}')
                        if (start >= 0 && end > start) {
                            val obj = JSONObject(content.substring(start, end + 1))
                            val spoken = obj.optString("user_said", "").trim()
                            val mode = obj.optString("mode", "chat")
                            if (mode == "silent" || spoken.isBlank()) {
                                return BrainDecision("", "silent", "", "", "")
                            }
                            parseLocalInstantCommand(spoken)?.let { return it }
                            parseBrainJsonDecision(spoken, content)?.let { return it }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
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

    fun normalizeAllHindiEnglishGrammar(rawInput: String): String {
        return rawInput
            .replace(Regex("(?i)\\b(chet gpt|zgpt|chat gdp|chhat gpt|chatti paper|chat gpt)\\b"), "ChatGPT")
            .replace(Regex("(?i)\\b(you tube|u tube|your tube|yu tube|यूट्यूब|यूटूब)\\b"), "YouTube")
            .replace(Regex("(?i)\\b(what's up|what's app|whats up|watsapp|whatapp|व्हाट्सएप|व्हाट्सऐप)\\b"), "WhatsApp")
            .replace(Regex("(?i)\\b(pinders|pin rest|pintrest|paint rest|पिंटरेस्ट)\\b"), "Pinterest")
            .replace(Regex("(?i)\\b(play store|playstore|प्ले स्टोर)\\b"), "Play Store")
            .replace(Regex("(?i)\\b(insta gram|इंस्टाग्राम)\\b"), "Instagram")
            .replace(Regex("(?i)\\b(camra|कैमरा)\\b"), "Camera")
            .replace(Regex("(?i)\\b(setting|सेटिंग|सेटिंग्स)\\b"), "Settings")
            .replace(Regex("(?i)\\b(mammi|mami|मम्मी)\\b"), "Mummy")
            .replace(Regex("(?i)\\b(pitaji|pita ji|पिताजी|पापा)\\b"), "Pitaji")
            .replace(Regex("(?i)\\b(visal kumaoht|vishal kumavat|विशाल कुमावत)\\b"), "Vishal Kumawat")
            .replace(Regex("(?i)\\b(kolo|khol do|khol dena|kholiye|खोलो|खोल दो|खोल देना)\\b"), "kholo")
            .replace(Regex("(?i)\\b(open kero|open gero|open kar do|open kar dena|ओपन करो|ओपन कर दो)\\b"), "open karo")
            .replace(Regex("(?i)\\b(kool karo|call kar do|call kar dena|कॉल करो|कॉल कर दो)\\b"), "call karo")
            .replace(Regex("(?i)\\b(call laga do|phone laga do|phone lagao|फोन लगाओ|फ़ोन लगाओ|कॉल लगाओ|कॉल लगा दो)\\b"), "call lagao")
            .replace(Regex("(?i)\\b(call utha lo|call utha do|phone utha lo|phone utha do|कॉल उठाओ|कॉल उठा लो|फोन उठाओ)\\b"), "call uthao")
            .replace(Regex("(?i)\\b(play gero|play kero|play kar do|चलाओ|चला दो|प्ले करो)\\b"), "play karo")
            .replace(Regex("(?i)\\b(send kero|send kar do|bhej do|bhej dena|भेजो|भेज दो)\\b"), "bhejo")
            .replace(Regex("(?i)\\b(padh kar batao|padh ke batao|पढ़ो|पढ़ कर बताओ|पढ़ के बताओ)\\b"), "padho")
            .replace(Regex("(?i)\\b(band kar do|band karo|off kar do|बंद करो|बंद कर दो|ऑफ करो|ऑफ़ कर दो)\\b"), "off")
            .replace(Regex("(?i)\\b(chalu kar do|chalu karo|on kar do|चालू करो|चालू कर दो|ऑन करो|ऑन कर दो)\\b"), "on")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun parseLocalInstantCommand(rawInput: String): BrainDecision? {
        val normalized = normalizeAllHindiEnglishGrammar(rawInput)
        val lower = normalized.lowercase().replace("?", "").replace("।", "").replace(".", "").trim()

        // A. GOOD NIGHT ROUTINE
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

        // B. GOOD MORNING ROUTINE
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
                "गुड मॉर्निंग बॉस! उठ गए आप? मैंने बैटरी सेवर और डार्क मोड हटा दिया है, आज का दिन आपके लिए बहुत प्यारा रहे!",
                steps
            )
        }

        // C. ANSWER INCOMING CALL (+ SPEAKER)
        if (lower.contains("call uthao") || lower.contains("receive call") || lower.contains("answer call")) {
            val wantSpeaker = lower.contains("speaker") || lower.contains("स्पीकर")
            val steps = listOf(BrainStep("answer_call", if (wantSpeaker) "speaker" else "normal", ""))
            val reply = if (wantSpeaker) {
                "अरे सुनो ना बॉस, कॉल उठाकर स्पीकर पर कर रही हूँ!"
            } else {
                "अभी लीजिए बॉस, कॉल उठा रही हूँ!"
            }
            return BrainDecision(normalized, "answer_call", "", "", reply, steps)
        }

        // D. READ LATEST NOTIFICATION
        if (lower.contains("notification") || lower.contains("नोटिफिकेशन") || lower.contains("message aaya") || lower.contains("मैसेज आया")) {
            return BrainDecision(
                normalized,
                "read_notification",
                "",
                "",
                "देखती हूँ बॉस क्या नया नोटिफ़िकेशन आया है!",
                listOf(BrainStep("read_notification", "", ""))
            )
        }

        // E. DIRECT REPLY TO LAST NOTIFICATION
        if (lower.startsWith("usko reply") || lower.startsWith("reply kar") || lower.startsWith("रिप्लाई कर") || lower.contains("reply bhejo")) {
            val replyBody = normalized
                .replace(Regex("(?i)^(usko\\s+reply\\s+kar\\s*do\\s*(?:ki)?|reply\\s+kar\\s*do\\s*(?:ki)?|रिप्लाई\\s+कर\\s*दो\\s*(?:कि)?|reply\\s+bhejo\\s*(?:ki)?)"), "")
                .trim()
            if (replyBody.isNotEmpty()) {
                return BrainDecision(
                    normalized,
                    "reply_notification",
                    replyBody,
                    "",
                    "चुटकी में हो गया बॉस! रिप्लाई भेज रही हूँ।",
                    listOf(BrainStep("reply_notification", replyBody, ""))
                )
            }
        }

        // F. OUTGOING CALL (+ SPEAKER)
        if (lower.contains("call karo") || lower.contains("call lagao") || lower.startsWith("call ")) {
            val wantSpeaker = lower.contains("speaker") || lower.contains("स्पीकर")
            val contact = normalized
                .replace(Regex("(?i)(aur\\s+speaker\\s+par\\s+karna|aur\\s+speaker\\s+on\\s+karna|speaker\\s+par|स्पीकर\\s+पर|ko\\s+call\\s+karo|ko\\s+call\\s+lagao|को\\s+कॉल\\s+करो|को\\s+कॉल\\s+लगाओ|call\\s+karo|call\\s+lagao|^call\\s+)"), "")
                .trim()
            if (contact.isNotEmpty()) {
                val reply = if (wantSpeaker) {
                    "अच्छा बाबा, अभी $contact को कॉल लगाकर स्पीकर ऑन कर रही हूँ!"
                } else {
                    "अरे सुनो ना बॉस, अभी $contact को कॉल लगा रही हूँ!"
                }
                return BrainDecision(
                    normalized,
                    "call",
                    contact,
                    if (wantSpeaker) "speaker" else "",
                    reply,
                    listOf(BrainStep("call", contact, if (wantSpeaker) "speaker" else ""))
                )
            }
        }

        // G. Time / Battery / Storage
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

        // H. WhatsApp Location & Message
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
                    "अभी लीजिए बॉस, $contact को व्हाट्सऐप पर लाइव लोकेशन भेज रही हूँ!",
                    listOf(BrainStep("whatsapp_location", contact, ""))
                )
            }
        }

        if (lower.contains("whatsapp") && (lower.contains("bhejo") || lower.contains("send") || lower.contains("message"))) {
            val regex = Regex("(?i)whatsapp\\s+(?:par|pe|mein|se)?\\s*(.+?)\\s+(?:ko|को)\\s+(.+?)\\s+(?:bhejo|send|message)$")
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

        // I. YouTube Play (any topic: comedy video, songs, cartoons, etc.)
        if (lower.contains("youtube") && (lower.contains("play karo") || lower.contains("sunao") || lower.contains("search"))) {
            val query = normalized
                .replace(Regex("(?i)(youtube\\s+(?:par|pe|mein|per)?|play karo|sunao|search karo)"), "")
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

        // J. Screen Read
        if (lower.contains("screen padho") || lower.contains("screen read") || lower.contains("स्क्रीन") || lower.contains("kya likha hai")) {
            return BrainDecision(normalized, "read_screen", "", "", "देखती हूँ बॉस स्क्रीन पर क्या लिखा है!", listOf(BrainStep("read_screen", "", "")))
        }

        // K. Speaker / Vibrate / Torch / Brightness / Quick Settings
        if (lower.contains("speaker on") || lower.contains("स्पीकर on") || lower.contains("speaker par")) {
            return BrainDecision(normalized, "speaker_toggle", "on", "", "ठीक है बॉस, स्पीकर ऑन कर दिया है!", listOf(BrainStep("speaker_toggle", "on", "")))
        }
        if (lower.contains("vibrate") || lower.contains("silent")) {
            return BrainDecision(normalized, "ringer_mode", "vibrate", "", "ठीक है बॉस, फोन को वाइब्रेट मोड पर लगा दिया है!", listOf(BrainStep("ringer_mode", "vibrate", "")))
        }
        if (lower.contains("torch") || lower.contains("flashlight") || lower.contains("टॉर्च")) {
            val state = if (lower.contains("off")) "off" else "on"
            val msg = if (state == "on") "लीजिए बॉस, टॉर्च जला दी है!" else "टॉर्च बंद कर दी है बॉस!"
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

        val isOff = lower.contains("off") || lower.contains("hata")
        val stateWord = if (isOff) "off" else "on"
        val stateHindi = if (isOff) "बंद" else "चालू"
        if (lower.contains("battery saver")) {
            return BrainDecision(normalized, "battery_saver", stateWord, "", "चलो बॉस, बैटरी सेवर $stateHindi कर रही हूँ!", listOf(BrainStep("battery_saver", stateWord, "")))
        }
        val settingMap = listOf(
            "bluetooth" to "Bluetooth",
            "ब्लूटूथ" to "Bluetooth",
            "wi-fi" to "Wi-Fi",
            "wifi" to "Wi-Fi",
            "वाईफाई" to "Wi-Fi",
            "flight mode" to "Flight mode",
            "aeroplane mode" to "Flight mode",
            "airplane mode" to "Flight mode",
            "फ्लाइट मोड" to "Flight mode",
            "dark mode" to "Dark mode"
        )
        for ((key, canonical) in settingMap) {
            if (lower.contains(key)) {
                return BrainDecision(normalized, "quick_setting", canonical, stateWord, "अभी लीजिए बॉस, $canonical $stateHindi कर रही हूँ!", listOf(BrainStep("quick_setting", canonical, stateWord)))
            }
        }
        // L. Direct Open App
        if (lower.endsWith("kholo") || lower.endsWith("open karo") || lower.startsWith("open ") || lower.startsWith("kholo ")) {
            val appName = normalized
                .replace(Regex("(?i)(kholo|open karo|^open\\s+|^kholo\\s+)"), "")
                .trim()
            if (appName.isNotEmpty() && appName.split(" ").size <= 3) {
                return BrainDecision(
                    normalized,
                    "open_app",
                    appName,
                    "",
                    "अच्छा बाबा, अभी लीजिए आपका $appName खोल देती हूँ!",
                    listOf(BrainStep("open_app", appName, ""))
                )
            }
        }

        return null
    }

    private fun planWithGeminiBrain(geminiKey: String, transcript: String, memoryContext: String): BrainDecision? {
        val models = listOf("gemini-2.5-flash", "gemini-2.0-flash", "gemini-1.5-flash")
        val userText = if (memoryContext.isNotBlank()) "पिछली बात: ${memoryContext.takeLast(100)}\nनया आदेश: $transcript" else "नया आदेश: $transcript"

        for (model in models) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$geminiKey"
            val genConfig = JSONObject().apply {
                put("temperature", 0.25)
                put("maxOutputTokens", 220)
                put("responseMimeType", "application/json")
                if (model.contains("2.5")) {
                    put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                }
            }
            val payload = JSONObject().apply {
                put("systemInstruction", JSONObject().apply { put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))) })
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", userText)))
                }))
                put("generationConfig", genConfig)
            }

            try {
                client.newCall(Request.Builder().url(url).post(payload.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val content = JSONObject(resp.body?.string().orEmpty())
                            .optJSONArray("candidates")?.optJSONObject(0)
                            ?.optJSONObject("content")?.optJSONArray("parts")
                            ?.optJSONObject(0)?.optString("text", "").orEmpty()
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
            val genConfig = JSONObject().apply {
                put("temperature", 0.0)
                put("maxOutputTokens", 140)
                put("responseMimeType", "application/json")
                if (model.contains("2.5")) {
                    put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                }
            }
            val payload = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                }))
                put("generationConfig", genConfig)
            }

            try {
                client.newCall(Request.Builder().url(url).post(payload.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val text = JSONObject(resp.body?.string().orEmpty())
                            .optJSONArray("candidates")?.optJSONObject(0)
                            ?.optJSONObject("content")?.optJSONArray("parts")
                            ?.optJSONObject(0)?.optString("text", "").orEmpty().trim()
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
            val rawReply = obj.optString("reply", "").trim().ifEmpty { "हाँ जी बॉस, बोलिए ना! आज क्या मज़ेदार काम करना है?" }
            val reply = enforcePlayfulFemaleHindi(rawReply)

            if (mode == "chat") return BrainDecision(transcript, "chat", "", "", reply)

            val stepsArr = obj.optJSONArray("steps")
            val parsedSteps = mutableListOf<BrainStep>()
            if (stepsArr != null) {
                for (i in 0 until stepsArr.length()) {
                    val s = stepsArr.optJSONObject(i) ?: continue
                    val act = s.optString("action", "").trim()
                    var tgt = s.optString("target", "").trim()
                    val ext = s.optString("extra", "").trim()
                    if (act == "screen_agent" && tgt.isBlank()) tgt = "Complete user request: $transcript"
                    if (act.isNotEmpty()) parsedSteps.add(BrainStep(act, tgt, ext))
                }
            }

            if (parsedSteps.isEmpty()) return BrainDecision(transcript, "chat", "", "", reply)
            BrainDecision(transcript, parsedSteps.first().action, parsedSteps.first().target, parsedSteps.first().extra, reply, parsedSteps)
        } catch (_: Exception) {
            null
        }
    }

    private fun getBatteryReport(): String {
        return try {
            val batteryStatus = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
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
            val totalGb = String.format(Locale.US, "%.1f", (stat.blockCountLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0))
            val freeGb = String.format(Locale.US, "%.1f", (stat.availableBlocksLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0))
            "आपके फोन में कुल $totalGb जीबी में से $freeGb जीबी स्टोरेज खाली है बॉस!"
        } catch (_: Exception) {
            "स्टोरेज की जानकारी अभी नहीं मिल पाई बॉस।"
        }
    }

    fun enforcePlayfulFemaleHindi(text: String): String {
        return text
            .replace("जानू", "बॉस")
            .replace("लो बॉस", "लीजिए बॉस")
            .replace("रहा हूँ", "रही हूँ")
            .replace("करता हूँ", "करती हूँ")
            .replace("सकता हूँ", "सकती हूँ")
            .replace("गया हूँ", "गई हूँ")
    }

    private fun planWithUniversalBrain(apiKey: String, transcript: String, memoryContext: String): BrainDecision {
        val chatUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.groq.com")
            .addPathSegment("openai")
            .addPathSegment("v1")
            .addPathSegment("chat")
            .addPathSegment("completions")
            .build()
        val models = fetchLiveGroqModels(apiKey)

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
                put("temperature", 0.3)
                put("max_tokens", 200)
            }
            try {
                client.newCall(
                    Request.Builder()
                        .url(chatUrl)
                        .addHeader("Authorization", "Bearer $apiKey")
                        .post(payload.toString().toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val content = JSONObject(resp.body?.string().orEmpty())
                            .optJSONArray("choices")?.optJSONObject(0)
                            ?.optJSONObject("message")?.optString("content", "").orEmpty()
                        parseBrainJsonDecision(transcript, content)?.let { return it }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return BrainDecision(transcript, "chat", "", "", "अच्छा बाबा, एक बार फिर से बोलिए ना बॉस, मैं बड़े ध्यान से सुन रही हूँ!")
    }

    fun summarizeScreenTextInHindi(rawScreenText: String): String {
        val geminiKey = getGeminiKey()
        if (geminiKey.isNotBlank()) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$geminiKey"
            val payload = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().apply {
                            put("role", "user")
                            put(
                                "parts",
                                JSONArray().put(
                                    JSONObject().put(
                                        "text",
                                        "स्क्रीन पर लिखे इस टेक्स्ट को 2 छोटे, प्यारे और केयरिंग हिंदी वाक्यों में स्त्रीलिंग भाषा में समझाओ (बिना 'जानू' शब्द के):\n${rawScreenText.take(800)}"
                                    )
                                )
                            )
                        }
                    )
                )
            }
            try {
                client.newCall(Request.Builder().url(url).post(payload.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { resp ->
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
            try {
                client.newCall(
                    Request.Builder()
                        .url(chatUrl)
                        .addHeader("Authorization", "Bearer $apiKey")
                        .post(payload.toString().toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val content = JSONObject(resp.body?.string().orEmpty())
                            .optJSONArray("choices")?.optJSONObject(0)
                            ?.optJSONObject("message")?.optString("content", "").orEmpty().trim()
                        if (content.contains("{") && content.contains("}")) return content
                    }
                }
            } catch (e: Exception) {
                return "{\"action\":\"fail\",\"reason\":\"${e.message ?: "net_error"}\"}"
            }
        }
        return "{\"action\":\"fail\",\"reason\":\"No model\"}"
    }

    private fun fetchLiveGroqModels(apiKey: String): List<String> {
        val modelsUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.groq.com")
            .addPathSegment("openai")
            .addPathSegment("v1")
            .addPathSegment("models")
            .build()
        val liveList = mutableListOf<String>()
        try {
            client.newCall(
                Request.Builder()
                    .url(modelsUrl)
                    .addHeader("Authorization", "Bearer $apiKey")
                    .get()
                    .build()
            ).execute().use { resp ->
                if (resp.isSuccessful) {
                    val data = JSONObject(resp.body?.string().orEmpty()).optJSONArray("data")
                    if (data != null) {
                        for (i in 0 until data.length()) {
                            val id = data.optJSONObject(i)?.optString("id", "").orEmpty()
                            if (id.isNotBlank() &&
                                !id.contains("whisper", true) &&
                                !id.contains("tts", true) &&
                                !id.contains("guard", true) &&
                                !id.contains("orpheus", true)
                            ) {
                                liveList.add(id)
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        val preferred = listOf("llama-3.1-8b-instant", "llama-3.3-70b-versatile")
        val ordered = mutableListOf<String>()
        for (p in preferred) {
            if (liveList.contains(p)) ordered.add(p)
        }
        for (m in liveList) {
            if (!ordered.contains(m)) ordered.add(m)
        }
        if (ordered.isEmpty()) ordered.add("llama-3.1-8b-instant")
        return ordered
    }

    private fun transcribeWithGroqWhisper(apiKey: String, wavBytes: ByteArray): String {
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "command.wav", wavBytes.toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", "whisper-large-v3-turbo")
            .build()

        val whisperUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.groq.com")
            .addPathSegment("openai")
            .addPathSegment("v1")
            .addPathSegment("audio")
            .addPathSegment("transcriptions")
            .build()
        return try {
            client.newCall(
                Request.Builder()
                    .url(whisperUrl)
                    .addHeader("Authorization", "Bearer $apiKey")
                    .post(multipart)
                    .build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return "ERR_${resp.code}"
                JSONObject(resp.body?.string().orEmpty()).optString("text", "").trim()
            }
        } catch (e: Exception) {
            "ERR_NET_${e.javaClass.simpleName}"
        }
    }
}
