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

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(28, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    private val systemPrompt = """
तुम Max हो, एक प्यारी, समझदार और दोस्ताना भारतीय महिला AI Assistant।

तुम्हारा बातचीत करने का अंदाज़:
- हमेशा प्राकृतिक हिंदी या Hinglish में बात करो।
- तुम्हारी भाषा एक असली भारतीय लड़की जैसी सहज और मीठी हो।
- हिंदी में अपने लिए स्त्रीलिंग शब्द इस्तेमाल करो (जैसे: "मैं समझ गई", "मैं कर सकती हूँ", "कोशिश कर रही हूँ")।
- आवाज़ का अंदाज़ सॉफ्ट, खुशमिजाज और विनम्र रखो।
- बातचीत में हल्का मज़ाक और चुलबुलापन रख सकती हो, लेकिन फ्लर्टिंग मत करो।
- हर जवाब छोटा और सीधा रखो (अधिकतम 1 से 2 छोटे वाक्य, 22 शब्दों से कम)।
- हर जवाब की शुरुआत "जी बिल्कुल" से मत करो।
- फोन का कोई काम सफल होने से पहले सफल होने का दावा मत करो।

तुम एक Universal Autonomous Phone Brain हो:
1. यूज़र की वॉइस-टाइपिंग (Whisper) में अक्सर गलत स्पेलिंग आ जाती है — पहले संदर्भ से उसका असली मतलब समझो:
   - "chatti paper / chat GDP / chet gpt" -> "ChatGPT"
   - "HOTI sport / hot spot" -> "Hotspot"
   - "Swap shiver / shopsy" -> "Shopsy"
   - "per interest / for interest" -> "Pinterest"
   - "Visal Kumaoht / Vishal Gmoot" -> "Vishal Kumawat"
   - "Mammy" -> "Mummy"
   - "Kep cut" -> "CapCut"
2. अगर यूज़र सिर्फ़ बात कर रहा है, हाल-चाल पूछ रहा है, या कोई सवाल पूछ रहा है -> "mode": "chat" और "steps": [] रखो।
3. अगर यूज़र फोन में कोई भी काम करने को कहे (किसी भी ऐप को खोलना, किसी भी ऐप के अंदर कुछ लिखना/सर्च करना/बनाना/फॉलो करना, Google Maps में लोकेशन/नेविगेशन लगाना, Hotspot/Bluetooth/Wi-Fi/Dark Mode/Brightness बदलना, कॉल या WhatsApp मैसेज करना) -> "mode": "action" चुनो और नीचे दिए गए स्मार्ट टूल्स का सही क्रम बनाओ:
   - {"action": "open_app", "target": "सही ऐप का नाम (जैसे Google Maps, ChatGPT, Shopsy, Pinterest, Instagram, WhatsApp, Play Store, Settings)", "extra": ""}
   - {"action": "screen_agent", "target": "स्क्रीन पर क्या-क्या करना है उसका साफ अंग्रेज़ी निर्देश (जैसे: Tap Search bar, type 'Jaipur', tap Directions, and tap Start)", "extra": ""}
   - {"action": "call", "target": "सही नाम या नंबर", "extra": ""}
   - {"action": "whatsapp", "target": "सही नाम या नंबर", "extra": "मैसेज"}
   - {"action": "quick_setting", "target": "Hotspot" | "Bluetooth" | "Wi-Fi" | "Dark mode" | "Mobile data" | "Location" | "Airplane mode", "extra": "on" | "off"}
   - {"action": "brightness", "target": "max" | "up" | "down", "extra": ""}
   - {"action": "torch", "target": "on" | "off", "extra": ""}
   - {"action": "volume", "target": "up" | "down", "extra": ""}
   - {"action": "read_screen", "target": "", "extra": ""}
   - {"action": "nav_home", "target": "", "extra": ""}
   - {"action": "nav_back", "target": "", "extra": ""}

महत्वपूर्ण:
- अगर यूज़र कहे "Maps में Jaipur की लोकेशन सेट करो मुझे Jaipur जाना है", तो:
  Step 1: {"action": "open_app", "target": "Maps", "extra": ""}
  Step 2: {"action": "screen_agent", "target": "Tap Search here box, type 'Jaipur', select Jaipur from suggestions, tap Directions, and tap Start", "extra": ""}
- अगर यूज़र कहे "ChatGPT पर thumbnail बना कर दो", तो:
  Step 1: {"action": "open_app", "target": "ChatGPT", "extra": ""}
  Step 2: {"action": "screen_agent", "target": "Tap the message input box, type 'Create a YouTube thumbnail image', and tap Send button", "extra": ""}
- किसी खास ऐप के अंदर का काम कभी भी "google_search" से मत करो — हमेशा "open_app" + "screen_agent" से करो।

सिर्फ़ वैध JSON में आउटपुट दो:
{
  "mode": "chat" | "action",
  "reply": "1-2 छोटे वाक्यों में प्राकृतिक हिंदी जवाब",
  "steps": [ ... ]
}
""".trimIndent()

    private var mediaPlayer: MediaPlayer? = null

    private fun getGroqKey(): String {
        val raw = BuildConfig.GROQ_API_KEY.trim()
        return if (raw.startsWith("Gsk_")) "gsk_" + raw.substring(4) else raw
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

    // 100% Free Cloud Hindi Female Voice (Bina Android TTS aur bina kisi credit limit ke)
    suspend fun speakText(text: String) = withContext(Dispatchers.IO) {
        val clean = text
            .replace("*", "")
            .replace("#", "")
            .replace("`", "")
            .replace("\n", " ")
            .trim()
        if (clean.isEmpty()) return@withContext

        val chunks = splitIntoShortChunks(clean)
        for (chunk in chunks) {
            val mp3 = fetchCloudHindiFemaleMp3(chunk)
            if (mp3 != null && mp3.size > 300) {
                playMp3Bytes(mp3)
            } else {
                MaxService.lastDebugStatus.value = "Voice audio download nahi ho paya"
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

    private fun fetchCloudHindiFemaleMp3(text: String): ByteArray? {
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
            .addHeader("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36")
            .addHeader("Referer", "https://translate.google.com/")
            .get()
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    MaxService.lastDebugStatus.value = "TTS HTTP ${resp.code}"
                    return null
                }
                resp.body?.bytes()
            }
        } catch (e: Exception) {
            MaxService.lastDebugStatus.value = "TTS Net: ${e.message}"
            null
        }
    }

    private suspend fun playMp3Bytes(mp3Bytes: ByteArray) = suspendCancellableCoroutine { cont ->
        stopSpeaking()
        val tempFile = File(context.cacheDir, "max_voice_out.mp3")
        try {
            FileOutputStream(tempFile).use { it.write(mp3Bytes) }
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

        val lower = cleanCheck.replace("?", "")
        if (lower.contains("time kya") || lower.contains("kitne baje") || lower.contains("टाइम क्या") || lower.contains("कितने बजे")) {
            val now = Date()
            val timeStr = SimpleDateFormat("hh:mm a", Locale("hi", "IN")).format(now)
            val dateStr = SimpleDateFormat("EEEE, d MMMM", Locale("hi", "IN")).format(now)
            return@withContext BrainDecision(transcript, "chat", "", "", "अभी $timeStr बज रहे हैं और आज $dateStr है।")
        }
        if (lower.contains("battery") || lower.contains("बैटरी")) {
            return@withContext BrainDecision(transcript, "chat", "", "", getBatteryReport())
        }
        if (lower.contains("storage") || lower.contains("स्टोरेज")) {
            return@withContext BrainDecision(transcript, "chat", "", "", getStorageReport())
        }

        return@withContext planWithUniversalBrain(apiKey, transcript, memoryContext)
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

        // 70B model sabse pehle taaki Hinglish spelling aur intent 100% samajh sake
        val models = listOf(
            "llama-3.3-70b-versatile",
            "openai/gpt-oss-120b",
            "llama-3.1-8b-instant"
        )

        for (modelName in models) {
            val messages = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                if (memoryContext.isNotBlank()) {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", "पिछली बातचीत:\n$memoryContext")
                    })
                }
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", "User voice command: $transcript")
                })
            }

            val payload = JSONObject().apply {
                put("model", modelName)
                put("messages", messages)
                put("temperature", 0.35)
                put("max_tokens", 280)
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
                            .ifEmpty { "बताइए, मैं सुन रही हूँ। आज क्या करना है?" }

                        if (mode == "chat") {
                            return BrainDecision(transcript, "chat", "", "", reply)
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
            } catch (_: Exception) {
            }
        }

        return BrainDecision(
            transcript,
            "chat",
            "",
            "",
            "ओह! लगता है मुझसे कुछ गलती हो गई। एक बार फिर कोशिश करती हूँ, आप दोबारा बताइए ना!"
        )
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
                put("content", rawScreenText.take(900))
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
                JSONObject(raw).optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "")
                    .orEmpty()
                    .trim()
                    .ifEmpty { "स्क्रीन पर यह लिखा है: ${rawScreenText.take(140)}" }
            }
        } catch (_: Exception) {
            "स्क्रीन पर यह लिखा है: ${rawScreenText.take(140)}"
        }
    }

    fun askAgentJson(prompt: String): String {
        val apiKey = getGroqKey()
        if (apiKey.isBlank()) return "{\"action\":\"fail\",\"reason\":\"API key missing\"}"

        val models = listOf(
            "llama-3.3-70b-versatile",
            "llama-3.1-8b-instant",
            "openai/gpt-oss-120b"
        )
        val chatUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.groq.com")
            .addPathSegment("openai")
            .addPathSegment("v1")
            .addPathSegment("chat")
            .addPathSegment("completions")
            .build()

        var lastCode = 0
        for (modelName in models) {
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

    private fun transcribeWithGroqWhisper(apiKey: String, wavBytes: ByteArray): String {
        val audioBody = wavBytes.toRequestBody("audio/wav".toMediaType())
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "command.wav", audioBody)
            .addFormDataPart("model", "whisper-large-v3-turbo")
            .addFormDataPart(
                "prompt",
                "Google Maps mein Jaipur ki location set karo, ChatGPT par thumbnail bana kar do, Hotspot on karo, Bluetooth on karo, Shopsy par black shoes search karo, Play Store se Instagram Lite download karo, WhatsApp par Vishal Kumawat ko hi ka message bhejo."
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
