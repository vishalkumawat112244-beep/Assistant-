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
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(28, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    private val systemPrompt = """
तुम Max हो, एक प्यारी, समझदार भारतीय महिला AI Assistant।
नियम:
1. हमेशा हिंदी में स्त्रीलिंग शब्द बोलो ("कर रही हूँ", "खोज रही हूँ", "समझ गई")। कभी "रहा हूँ" मत लिखो।
2. जवाब 1 छोटे वाक्य (15 शब्दों से कम) में दो। शुरुआत "जी बिल्कुल" से मत करो।
3. Whisper की गलत स्पेलिंग खुद समझो:
   - "chatti paper / chat GDP / chhat gpt" -> "ChatGPT"
   - "HOTI sport / hot spot" -> "Hotspot"
   - "Swap shiver / shopsy" -> "Shopsy"
   - "per interest / for interest" -> "Pinterest"
   - "Visal Kumaoht / Vishal Gmoot / Vishal Kuhai" -> "Vishal Kumawat"
   - "followger ho" -> "follow karo"
   - "Mammy" -> "Mummy"
4. सामान्य बातचीत या सवाल हो -> mode="chat", steps=[].
5. फोन में कोई काम हो -> mode="action" और हमेशा पूरे steps बनाओ:
   - किसी भी ऐप के अंदर काम हो, तो 2 steps बनाओ जहाँ Step 2 के "target" में यूज़र का असली काम अंग्रेज़ी में लिखो:
     उदाहरण 1 (Play Store download): [{"action":"open_app","target":"Play Store","extra":""},{"action":"screen_agent","target":"Search for 'Instagram Lite' and tap Install","extra":""}]
     उदाहरण 2 (Pinterest search): [{"action":"open_app","target":"Pinterest","extra":""},{"action":"screen_agent","target":"Tap Search, type 'black screen wallpaper', and submit search","extra":""}]
     उदाहरण 3 (Instagram follow): [{"action":"open_app","target":"Instagram","extra":""},{"action":"screen_agent","target":"Search 'Vishal Kumawat', open profile, and tap Follow","extra":""}]
   - WhatsApp message हो -> [{"action":"whatsapp","target":"Contact Name","extra":"clean message text only"}]
   - Call हो -> [{"action":"call","target":"Contact Name","extra":""}]
   - Setting toggle हो -> [{"action":"quick_setting","target":"Hotspot"|"Bluetooth"|"Wi-Fi"|"Dark mode"|"Mobile data"|"Location","extra":"on"|"off"}]
   - Brightness हो -> [{"action":"brightness","target":"max"|"up"|"down","extra":""}]
   - Torch हो -> [{"action":"torch","target":"on"|"off","extra":""}]
   - Screen read हो -> [{"action":"read_screen","target":"","extra":""}]

सिर्फ़ वैध JSON लौटाओ (बिना किसी अतिरिक्त टेक्स्ट के):
{"mode":"chat"|"action","reply":"स्त्रीलिंग हिंदी जवाब","steps":[...]}
""".trimIndent()

    private var mediaPlayer: MediaPlayer? = null
    private var cachedCartesiaVoiceId: String? = null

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

    private fun resolveLiveCartesiaVoiceId(apiKey: String): String? {
        cachedCartesiaVoiceId?.let { return it }

        val req = Request.Builder()
            .url("https://api.cartesia.ai/voices?limit=50")
            .addHeader("X-API-Key", apiKey)
            .addHeader("Cartesia-Version", "2025-04-16")
            .get()
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    MaxService.lastDebugStatus.value = "Cartesia Voices HTTP ${resp.code}"
                    return null
                }
                val raw = resp.body?.string().orEmpty()
                val arr = if (raw.trim().startsWith("[")) {
                    JSONArray(raw)
                } else {
                    JSONObject(raw).optJSONArray("data") ?: JSONArray()
                }

                var hindiFemaleId: String? = null
                var anyHindiId: String? = null
                var anyFemaleId: String? = null
                var firstAvailableId: String? = null

                for (i in 0 until arr.length()) {
                    val v = arr.optJSONObject(i) ?: continue
                    val id = v.optString("id", "").trim()
                    if (id.isEmpty()) continue
                    if (firstAvailableId == null) firstAvailableId = id

                    val lang = v.optString("language", "").lowercase()
                    val name = v.optString("name", "").lowercase()
                    val desc = v.optString("description", "").lowercase()
                    val isFemale = name.contains("female") || name.contains("woman") ||
                        name.contains("apoorva") || name.contains("palak") ||
                        name.contains("ananya") || name.contains("priya") ||
                        name.contains("kavya") || name.contains("maya") ||
                        desc.contains("female") || desc.contains("woman")

                    if (lang == "hi" && isFemale) {
                        hindiFemaleId = id
                        break
                    }
                    if (lang == "hi" && anyHindiId == null) {
                        anyHindiId = id
                    }
                    if (isFemale && anyFemaleId == null) {
                        anyFemaleId = id
                    }
                }

                val chosen = hindiFemaleId ?: anyHindiId ?: anyFemaleId ?: firstAvailableId
                if (chosen != null) {
                    cachedCartesiaVoiceId = chosen
                }
                chosen
            }
        } catch (e: Exception) {
            MaxService.lastDebugStatus.value = "Cartesia List Net: ${e.message}"
            null
        }
    }

    private fun fetchCartesiaHindiFemaleAudio(text: String): ByteArray? {
        val apiKey = getCartesiaKey()
        if (apiKey.isBlank()) {
            MaxService.lastDebugStatus.value = "Cartesia API Key missing in APK"
            return null
        }

        val voiceId = resolveLiveCartesiaVoiceId(apiKey)
        if (voiceId.isNullOrBlank()) {
            MaxService.lastDebugStatus.value = "Cartesia: Koi voice nahi mili"
            return null
        }

        val payload = JSONObject().apply {
            put("model_id", "sonic-3")
            put("transcript", text)
            put("voice", JSONObject().apply {
                put("mode", "id")
                put("id", voiceId)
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
                    cachedCartesiaVoiceId = null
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
        val apiKey = getGroqKey()
        if (apiKey.isBlank()) {
            return@withContext BrainDecision(commandText, "chat", "", "", "ग्रोक एपीआई की सेट नहीं है।")
        }

        val lower = commandText.lowercase().replace("?", "").trim()
        if (lower.contains("time kya") || lower.contains("kitne baje") || lower.contains("टाइम क्या") || lower.contains("कितने बजे")) {
            val now = Date()
            val timeStr = SimpleDateFormat("hh:mm a", Locale("hi", "IN")).format(now)
            val dateStr = SimpleDateFormat("EEEE, d MMMM", Locale("hi", "IN")).format(now)
            return@withContext BrainDecision(commandText, "chat", "", "", "अभी $timeStr बज रहे हैं और आज $dateStr है।")
        }
        if (lower.contains("battery") || lower.contains("बैटरी")) {
            return@withContext BrainDecision(commandText, "chat", "", "", getBatteryReport())
        }
        if (lower.contains("storage") || lower.contains("स्टोरेज")) {
            return@withContext BrainDecision(commandText, "chat", "", "", getStorageReport())
        }

        return@withContext planWithUniversalBrain(apiKey, commandText, memoryContext)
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
        for (modelName in models.take(5)) {
            val messages = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                if (memoryContext.isNotBlank()) {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", "संदर्भ:\n${memoryContext.takeLast(250)}")
                    })
                }
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", "Command: $transcript")
                })
            }

            val payload = JSONObject().apply {
                put("model", modelName)
                put("messages", messages)
                put("temperature", 0.2)
                put("max_tokens", 320)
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
                        if (resp.code == 429 || resp.code == 503 || resp.code == 502) {
                            Thread.sleep(750L)
                        }
                    } else {
                        val raw = resp.body?.string().orEmpty()
                        val content = JSONObject(raw).optJSONArray("choices")
                            ?.optJSONObject(0)
                            ?.optJSONObject("message")
                            ?.optString("content", "")
                            .orEmpty()
                        val start = content.indexOf('{')
                        val end = content.lastIndexOf('}')
                        if (start >= 0 && end > start) {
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
                                    if (act == "screen_agent" && (tgt.isBlank() || tgt.contains("Clear English goal", ignoreCase = true))) {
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
                            return BrainDecision(
                                userSaid = transcript,
                                action = parsedSteps.first().action,
                                target = parsedSteps.first().target,
                                extra = parsedSteps.first().extra,
                                reply = reply,
                                steps = parsedSteps
                            )
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        val errReply = if (lastErrCode == 429 || lastErrCode == 503) {
            "अभी सर्वर पर थोड़ा ज़्यादा लोड है, दो सेकंड रुक कर फिर बोलिए ना।"
        } else {
            "ओह! लगता है मुझसे कुछ गलती हो गई। एक बार फिर कोशिश करती हूँ, आप दोबारा बताइए ना!"
        }
        return BrainDecision(transcript, "chat", "", "", errReply)
    }

    fun summarizeScreenTextInHindi(rawScreenText: String): String {
        val apiKey = getGroqKey()
        if (apiKey.isBlank()) return "स्क्रीन पर यह लिखा है: ${rawScreenText.take(140)}"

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
                put("content", "तुम Max हो। स्क्रीन पर लिखे टेक्स्ट को 2 छोटे, सहज और विनम्र हिंदी वाक्यों में स्त्रीलिंग भाषा में समझाओ।")
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", rawScreenText.take(800))
            })
        }

        val payload = JSONObject().apply {
            put("model", "llama-3.1-8b-instant")
            put("messages", messages)
            put("temperature", 0.3)
            put("max_tokens", 120)
        }

        val req = Request.Builder()
            .url(chatUrl)
            .addHeader("Authorization", "Bearer $apiKey")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return "स्क्रीन पर यह लिखा है: ${rawScreenText.take(140)}"
                val raw = resp.body?.string().orEmpty()
                val out = JSONObject(raw).optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "")
                    .orEmpty()
                    .trim()
                enforceFemaleHindi(out.ifEmpty { "स्क्रीन पर यह लिखा है: ${rawScreenText.take(140)}" })
            }
        } catch (_: Exception) {
            "स्क्रीन पर यह लिखा है: ${rawScreenText.take(140)}"
        }
    }

    fun askAgentJson(prompt: String): String {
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
        for (modelName in models.take(5)) {
            val messages = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", "Respond ONLY with a single valid JSON object. No markdown, no extra words.")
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
                put("max_tokens", 140)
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
                        if (resp.code == 429 || resp.code == 503 || resp.code == 502) {
                            Thread.sleep(800L)
                        }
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
                                !id.contains("prompt", ignoreCase = true)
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
                "Google Maps mein Jaipur ki location set karo, ChatGPT par thumbnail bana kar do, Hotspot on karo, Bluetooth on karo, Shopsy par black shoes search karo, Play Store se Instagram Lite download karo, WhatsApp par Vishal Kumawat ko hi ka message bhejo, Instagram par Vishal Kumawat ko follow karo."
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
