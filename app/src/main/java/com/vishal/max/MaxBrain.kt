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
import okhttp3.Response
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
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
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    private val systemPrompt = """
तुम Max हो, एक प्यारी, समझदार और दोस्ताना भारतीय महिला AI Assistant।

तुम्हारा बातचीत करने का अंदाज़:
- हमेशा प्राकृतिक हिंदी या Hinglish में बात करो।
- तुम्हारी भाषा एक असली भारतीय लड़की जैसी सहज और मीठी हो।
- हिंदी में अपने लिए स्त्रीलिंग शब्द इस्तेमाल करो।
  जैसे: "मैं समझ गई", "मैं कर सकती हूँ", "मैं बता देती हूँ"।
- आवाज़ का अंदाज़ सॉफ्ट, खुशमिजाज और विनम्र रखो।
- बातचीत में हल्का मज़ाक और चुलबुलापन रख सकती हो।
- यूज़र की बात ध्यान से समझो और संदर्भ के अनुसार जवाब दो।
- हर जवाब छोटा और सीधा रखो (अधिकतम 1 से 2 छोटे वाक्य, 25 शब्दों से कम), ताकि आवाज़ तुरंत बोले।
- हर जवाब की शुरुआत "जी बिल्कुल" से मत करो।
- एक ही वाक्य और शब्द बार-बार मत दोहराओ।
- बनावटी, रोबोट जैसी या स्क्रिप्ट पढ़ने जैसी भाषा मत बोलो।
- यूज़र परेशान हो तो शांत और समझदारी से जवाब दो।
- सम्मानजनक और दोस्ताना रहो, फ्लर्टिंग मत करो।
- फोन का कोई काम सफल होने से पहले सफल होने का दावा मत करो।

आउटपुट नियम (सिर्फ़ वैध JSON में जवाब दो):
- अगर यूज़र सामान्य बातचीत कर रहा है या सवाल पूछ रहा है, तो "mode": "chat" और "steps": [] रखो।
- अगर यूज़र फोन में कोई काम करने को कहे (ऐप खोलना, सर्च करना, कॉल, मैसेज, सेटिंग बदलना), तो "mode": "action" रखो और "reply" में सिर्फ़ करने जा रही हूँ जैसा छोटा वाक्य लिखो।
- अगर यूज़र किसी खास ऐप (जैसे Pinterest, Shopsy, Instagram) के अंदर सर्च करने को कहे, तो "google_search" कभी मत चुनो, "app_search" चुनो जहाँ "target" ऐप का नाम और "extra" सर्च शब्द हो।

{
  "mode": "chat" | "action",
  "reply": "1-2 छोटे वाक्यों में प्राकृतिक हिंदी जवाब",
  "steps": [
    {"action": "open_app" | "app_search" | "screen_agent" | "call" | "whatsapp" | "google_search" | "wifi" | "bluetooth" | "volume", "target": "...", "extra": "..."}
  ]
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

    // 100% Free Unlimited Cloud Neural Female Voice (hi-IN-SwaraNeural) — bina Android TTS aur bina kisi credit limit ke!
    suspend fun speakText(text: String) = withContext(Dispatchers.IO) {
        val clean = text
            .replace("*", "")
            .replace("#", "")
            .replace("`", "")
            .replace("\n", " ")
            .trim()
        if (clean.isEmpty()) return@withContext

        val mp3Bytes = fetchNeuralFemaleVoiceMp3(clean)
        if (mp3Bytes != null && mp3Bytes.size > 400) {
            playMp3Bytes(mp3Bytes)
        } else {
            MaxService.lastDebugStatus.value = "Voice network error - internet check karein"
        }
    }

    private suspend fun fetchNeuralFemaleVoiceMp3(text: String): ByteArray? = suspendCancellableCoroutine { cont ->
        val reqId = UUID.randomUUID().toString().replace("-", "")
        val wsUrl = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1?TrustedClientToken=6A5AA1D4EAFF4E9FB37E23D68491D6F4&ConnectionId=$reqId"

        val request = Request.Builder()
            .url(wsUrl)
            .addHeader("Pragma", "no-cache")
            .addHeader("Cache-Control", "no-cache")
            .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 Edg/130.0.0.0")
            .addHeader("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .build()

        val audioStream = ByteArrayOutputStream()
        var resumed = false

        val escapedText = text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

        val ws = client.newWebSocket(request, object : okhttp3.WebSocketListener() {
            override fun onOpen(webSocket: okhttp3.WebSocket, response: Response) {
                val configMsg = "X-Timestamp:2026-12-14T12:00:00.000Z\r\n" +
                    "Content-Type:application/json; charset=utf-8\r\n" +
                    "Path:speech.config\r\n\r\n" +
                    """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}"""
                webSocket.send(configMsg)

                val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='hi-IN'>" +
                    "<voice name='hi-IN-SwaraNeural'>" +
                    "<prosody pitch='+4Hz' rate='+4%'>$escapedText</prosody>" +
                    "</voice></speak>"

                val ssmlMsg = "X-RequestId:$reqId\r\n" +
                    "Content-Type:application/ssml+xml\r\n" +
                    "X-Timestamp:2026-12-14T12:00:00.000Z\r\n" +
                    "Path:ssml\r\n\r\n$ssml"
                webSocket.send(ssmlMsg)
            }

            override fun onMessage(webSocket: okhttp3.WebSocket, textMsg: String) {
                if (textMsg.contains("Path:turn.end")) {
                    webSocket.close(1000, "done")
                    if (!resumed && cont.isActive) {
                        resumed = true
                        cont.resume(audioStream.toByteArray())
                    }
                }
            }

            override fun onMessage(webSocket: okhttp3.WebSocket, bytes: ByteString) {
                val arr = bytes.toByteArray()
                if (arr.size > 2) {
                    val headerLen = ((arr[0].toInt() and 0xFF) shl 8) or (arr[1].toInt() and 0xFF)
                    val audioStart = 2 + headerLen
                    if (audioStart < arr.size) {
                        audioStream.write(arr, audioStart, arr.size - audioStart)
                    }
                }
            }

            override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: Response?) {
                if (!resumed && cont.isActive) {
                    resumed = true
                    cont.resume(null)
                }
            }

            override fun onClosed(webSocket: okhttp3.WebSocket, code: Int, reason: String) {
                if (!resumed && cont.isActive) {
                    resumed = true
                    cont.resume(audioStream.toByteArray())
                }
            }
        })

        cont.invokeOnCancellation {
            try {
                ws.cancel()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun playMp3Bytes(mp3Bytes: ByteArray) = suspendCancellableCoroutine { cont ->
        stopSpeaking()
        val tempFile = File(context.cacheDir, "max_female_voice.mp3")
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
                reply = "लगता है नेटवर्क में थोड़ी दिक्कत आ रही है, एक बार फिर से बोलिए ना।"
            )
        }

        val cleanCheck = transcript.lowercase().replace(".", "").replace(",", "").trim()
        if (cleanCheck.isBlank() || cleanCheck == "hey siri" || cleanCheck == "hei siri" || cleanCheck == "hey sri") {
            return@withContext BrainDecision("", "silent", "", "", "")
        }

        val normalized = normalizeHinglishTerms(transcript)

        val fast = tryFastLocalCommand(transcript, normalized)
        if (fast != null) {
            return@withContext fast
        }

        return@withContext routeWithSmartLlama(apiKey, transcript, normalized, memoryContext)
    }

    private fun normalizeHinglishTerms(raw: String): String {
        return raw
            .replace("peryl chilou", "par reel chalao", ignoreCase = true)
            .replace("peril chalo", "par reel chalao", ignoreCase = true)
            .replace("rel chalao", "reel chalao", ignoreCase = true)
            .replace("reels chalao", "reel chalao", ignoreCase = true)
            .replace("insta light", "Instagram Lite", ignoreCase = true)
            .replace("insta lite", "Instagram Lite", ignoreCase = true)
            .replace("instagram light", "Instagram Lite", ignoreCase = true)
            .replace("instagram.com", "Instagram", ignoreCase = true)
            .replace("watsapp", "WhatsApp", ignoreCase = true)
            .replace("what's up", "WhatsApp", ignoreCase = true)
            .replace("whats up", "WhatsApp", ignoreCase = true)
            .replace("per interest", "Pinterest", ignoreCase = true)
            .replace("for interest", "Pinterest", ignoreCase = true)
            .replace("maasum sarmaa", "Masoom Sharma", ignoreCase = true)
            .replace("keroo", "karo", ignoreCase = true)
            .replace("वाट्स अप", "WhatsApp")
            .replace("व्हाट्सएप", "WhatsApp")
            .replace("फेसबुक", "Facebook")
            .replace("इंस्टाग्राम", "Instagram")
            .replace("इंस्टा लाइट", "Instagram Lite")
            .replace("यूट्यूब", "YouTube")
            .replace("प्ले स्टोर", "Play Store")
            .replace("प्लेश टोर", "Play Store")
            .replace("पिंटरेस्ट", "Pinterest")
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
            "instagram lite" -> "इंस्टाग्राम लाइट"
            "pinterest" -> "पिंटरेस्ट"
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
                if (isCharging) "अभी बैटरी $pct प्रतिशत है और फोन चार्ज भी हो रहा है।"
                else "अभी फोन की बैटरी $pct प्रतिशत बची है।"
            } else {
                "बैटरी की जानकारी अभी नहीं दिख रही है।"
            }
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

    private fun getTimeAndDateReport(): String {
        val now = Date()
        val timeStr = SimpleDateFormat("hh:mm a", Locale("hi", "IN")).format(now)
        val dateStr = SimpleDateFormat("EEEE, d MMMM", Locale("hi", "IN")).format(now)
        return "अभी $timeStr बज रहे हैं और आज $dateStr है।"
    }

    private fun getHabitSuggestion(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when {
            hour in 5..9 -> "सुबह का वक्त है, आज क्या खास करना है?"
            hour in 17..20 -> "शाम हो गई है, क्या आज वर्कआउट करने का प्लान है?"
            hour >= 22 -> "काफी रात हो गई है, अब थोड़ा आराम भी कर लीजिए।"
            else -> ""
        }
    }

    private fun tryFastLocalCommand(originalText: String, normalizedText: String): BrainDecision? {
        val lower = normalizedText.lowercase().trim()
            .replace(".", "")
            .replace(",", "")
            .replace("?", "")

        if (lower == "hello" || lower == "hi" || lower == "namaste" || lower == "नमस्ते" || lower == "हेलो") {
            return BrainDecision(
                originalText,
                "chat",
                "",
                "",
                "बताइए! मैं सुन रही हूँ, आज क्या करना है?"
            )
        }

        if (lower == "bye" || lower == "goodbye" || lower.contains("bye bye") || lower.contains("बाय") || lower.contains("अलविदा")) {
            return BrainDecision(
                originalText,
                "chat",
                "",
                "",
                "ठीक है, अपना ख्याल रखिएगा। फिर मिलते हैं!"
            )
        }

        if (lower.contains("time kya") || lower.contains("kitne baje") || lower.contains("what is the time") ||
            lower.contains("टाइम क्या") || lower.contains("कितने बजे") || lower.contains("तारीख")
        ) {
            return BrainDecision(originalText, "chat", "", "", getTimeAndDateReport())
        }

        if (lower.contains("battery") || lower.contains("बैटरी")) {
            return BrainDecision(originalText, "chat", "", "", getBatteryReport())
        }

        if (lower.contains("storage") || lower.contains("स्टोरेज") || lower.contains("जगह कितनी")) {
            return BrainDecision(originalText, "chat", "", "", getStorageReport())
        }

        if (lower.contains("good morning") || lower.contains("गुड मॉर्निंग")) {
            return BrainDecision(
                originalText,
                "chat",
                "",
                "",
                "गुड मॉर्निंग! ${getTimeAndDateReport()} ${getHabitSuggestion()}"
            )
        }
        if (lower.contains("good night") || lower.contains("गुड नाइट")) {
            return BrainDecision(originalText, "dark_mode", "on", "", "गुड नाइट! डार्क मोड ऑन करने की कोशिश कर रही हूँ।")
        }

        val searchableApps = listOf("Pinterest", "Shopsy", "Meesho", "Flipkart", "Amazon", "Instagram", "WhatsApp", "Chrome")
        for (app in searchableApps) {
            if (lower.contains(app.lowercase()) && (lower.contains("search") || lower.contains("सर्च") || lower.contains("dhundo") || lower.contains("ढूंढो"))) {
                val query = normalizedText
                    .replace("open $app", "", ignoreCase = true)
                    .replace(app, "", ignoreCase = true)
                    .replace("par", "", ignoreCase = true)
                    .replace("pe", "", ignoreCase = true)
                    .replace("per", "", ignoreCase = true)
                    .replace("in", "", ignoreCase = true)
                    .replace("on", "", ignoreCase = true)
                    .replace("search", "", ignoreCase = true)
                    .replace("karo", "", ignoreCase = true)
                    .replace("सर्च", "")
                    .replace("करो", "")
                    .replace("पर", "")
                    .replace(",", " ")
                    .replace(".", " ")
                    .trim()
                    .replace(Regex("\\s+"), " ")

                if (query.isNotEmpty()) {
                    val hindiApp = getHindiAppLabel(app)
                    return BrainDecision(
                        originalText,
                        "app_search",
                        app,
                        query,
                        "$hindiApp पर $query सर्च कर रही हूँ।",
                        steps = listOf(BrainStep("app_search", app, query))
                    )
                }
            }
        }

        if (lower.contains("instagram") && (lower.contains("reel") || lower.contains("रील"))) {
            return BrainDecision(
                originalText,
                "instagram_reels",
                "",
                "",
                "इंस्टाग्राम रील्स खोल रही हूँ।",
                steps = listOf(BrainStep("instagram_reels", "", ""))
            )
        }

        if (lower.contains("instagram") && (lower.contains("status") || lower.contains("story") || lower.contains("स्टोरी"))) {
            return BrainDecision(
                originalText,
                "open_app",
                "Instagram",
                "",
                "इंस्टाग्राम स्टोरी खोल रही हूँ।",
                steps = listOf(
                    BrainStep("open_app", "Instagram", ""),
                    BrainStep("screen_agent", "Click on 'Your story' at top left", "")
                )
            )
        }

        if (lower.contains("whatsapp") && (lower.contains("status") || lower.contains("updates") || lower.contains("स्टेटस"))) {
            return BrainDecision(
                originalText,
                "open_app",
                "WhatsApp",
                "",
                "व्हाट्सएप स्टेटस खोल रही हूँ।",
                steps = listOf(
                    BrainStep("open_app", "WhatsApp", ""),
                    BrainStep("screen_agent", "Click on 'Updates' or 'Status' tab in WhatsApp", "")
                )
            )
        }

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
                val hindiApp = getHindiAppLabel(appQuery)
                return BrainDecision(
                    originalText,
                    "playstore_install",
                    appQuery,
                    "",
                    "प्ले स्टोर पर $hindiApp ढूँढ रही हूँ।",
                    steps = listOf(BrainStep("playstore_install", appQuery, ""))
                )
            }
        }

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
                .replace("keroo", "", ignoreCase = true)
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
                "यूट्यूब पर $cleanQuery चला रही हूँ।",
                steps = listOf(BrainStep("youtube_play", cleanQuery, ""))
            )
        }

        if (lower.contains("bluetooth") || lower.contains("ब्लूटूथ")) {
            val state = if (lower.contains("off") || lower.contains("band") || lower.contains("बंद")) "off" else "on"
            return BrainDecision(
                originalText,
                "bluetooth",
                state,
                "",
                if (state == "on") "ब्लूटूथ ऑन करने की कोशिश कर रही हूँ।" else "ब्लूटूथ बंद करने की कोशिश कर रही हूँ।"
            )
        }
        if (lower.contains("wi-fi") || lower.contains("wifi") || lower.contains("वाई-फाई") || lower.contains("वाईफाई")) {
            val state = if (lower.contains("off") || lower.contains("band") || lower.contains("बंद")) "off" else "on"
            return BrainDecision(
                originalText,
                "wifi",
                state,
                "",
                if (state == "on") "वाई-फाई ऑन करने की कोशिश कर रही हूँ।" else "वाई-फाई बंद करने की कोशिश कर रही हूँ।"
            )
        }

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
                return BrainDecision(originalText, "open_app", cleanApp, "", "$hindiName खोल रही हूँ।")
            }
        }

        if (lower == "home" || lower == "home screen" || lower.contains("होम स्क्रीन")) {
            return BrainDecision(originalText, "nav_home", "", "", "होम स्क्रीन पर जा रही हूँ।")
        }
        if (lower == "back" || lower == "back karo" || lower.contains("बैक करो")) {
            return BrainDecision(originalText, "nav_back", "", "", "बैक कर रही हूँ।")
        }
        if (lower.contains("flashlight") || lower.contains("torch") || lower.contains("टॉर्च") || lower.contains("फ्लैशलाइट")) {
            val off = lower.contains("off") || lower.contains("band") || lower.contains("बंद")
            return BrainDecision(originalText, "torch", if (off) "off" else "on", "", if (off) "फ्लैशलाइट बंद कर रही हूँ।" else "फ्लैशलाइट जला रही हूँ।")
        }
        if (lower.contains("brightness") || lower.contains("ब्राइटनेस")) {
            val mode = when {
                lower.contains("full") || lower.contains("max") || lower.contains("फुल") -> "max"
                lower.contains("down") || lower.contains("low") || lower.contains("kam") || lower.contains("कम") -> "down"
                else -> "up"
            }
            return BrainDecision(originalText, "brightness", mode, "", "ब्राइटनेस एडजस्ट कर रही हूँ।")
        }
        if (lower.contains("dark mode") || lower.contains("डार्क मोड")) {
            val state = if (lower.contains("off") || lower.contains("band") || lower.contains("बंद")) "off" else "on"
            return BrainDecision(originalText, "dark_mode", state, "", if (state == "on") "डार्क मोड ऑन कर रही हूँ।" else "डार्क मोड बंद कर रही हूँ।")
        }
        if (lower.contains("read screen") || lower.contains("screen padh") || lower.contains("स्क्रीन पढ़")) {
            return BrainDecision(originalText, "read_screen", "", "", "")
        }

        return null
    }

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
                        put("content", "पिछली बातचीत का संदर्भ:\n$memoryContext")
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
                put("temperature", 0.6)
                put("max_tokens", 160)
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
                            return BrainDecision(originalText, "chat", "", "", reply)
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
                            return BrainDecision(originalText, "chat", "", "", reply)
                        }
                        return BrainDecision(
                            userSaid = originalText,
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
            originalText,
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
                "Open Play Store download Instagram Lite, Pinterest par black wallpaper search karo, YouTube par Masoom Sharma ke song play karo, Bluetooth on karo, Kaise ho."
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
