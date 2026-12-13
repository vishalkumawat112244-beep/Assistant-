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
            lower.contains("search")

        if (!isMulti) {
            if (lower == "home" || lower == "home screen" || lower.contains("home par") || lower.contains("home pe") || lower.contains("home jao")) {
                return BrainDecision(spokenText, "nav_home", "", "", "लो बॉस, होम स्क्रीन आ गई!")
            }
            if (lower == "back" || lower == "back karo" || lower.contains("peeche") || lower.contains("wapas")) {
                return BrainDecision(spokenText, "nav_back", "", "", "बैक कर दिया बॉस!")
            }
            if (lower.contains("recent")) {
                return BrainDecision(spokenText, "nav_recents", "", "", "रीसेंट ऐप्स खोल दिए बॉस!")
            }
            if (lower.contains("scroll") || lower.contains("swipe")) {
                val dir = when {
                    lower.contains("up") || lower.contains("upar") -> "up"
                    lower.contains("left") || lower.contains("baaye") -> "left"
                    lower.contains("right") || lower.contains("daaye") -> "right"
                    else -> "down"
                }
                return BrainDecision(spokenText, "scroll", dir, "", "स्क्रॉल कर दिया बॉस!")
            }
            if (lower.contains("wi-fi") || lower.contains("wifi")) {
                val state = if (lower.contains("off") || lower.contains("band")) "off" else "on"
                return BrainDecision(
                    spokenText,
                    "wifi",
                    state,
                    "",
                    if (state == "on") "लो बॉस, वाई-फाई ऑन कर दिया!" else "लो बॉस, वाई-फाई बंद कर दिया!"
                )
            }
            if (lower.contains("bluetooth")) {
                val state = if (lower.contains("off") || lower.contains("band")) "off" else "on"
                return BrainDecision(
                    spokenText,
                    "bluetooth",
                    state,
                    "",
                    if (state == "on") "लो बॉस, ब्लूटूथ ऑन कर दिया!" else "लो बॉस, ब्लूटूथ बंद कर दिया!"
                )
            }
            if (lower.contains("mobile data") || lower.contains("internet on") || lower.contains("data on") || lower.contains("data off")) {
                val state = if (lower.contains("off") || lower.contains("band")) "off" else "on"
                return BrainDecision(spokenText, "mobile_data", state, "", "लो बॉस, मोबाइल डेटा सेट कर दिया!")
            }
            if (lower.contains("volume")) {
                val dir = if (lower.contains("kam") || lower.contains("down") || lower.contains("low") || lower.contains("mute")) "down" else "up"
                return BrainDecision(spokenText, "volume", dir, "", "आवाज़ एडजस्ट कर दी बॉस!")
            }
            if (lower.contains("flashlight") || lower.contains("torch")) {
                val off = lower.contains("off") || lower.contains("band")
                return if (off) {
                    BrainDecision(spokenText, "torch", "off", "", "लो बॉस, फ्लैशलाइट बंद कर दी!")
                } else {
                    BrainDecision(spokenText, "torch", "on", "", "लो बॉस, फ्लैशलाइट जला दी!")
                }
            }
            if (lower.contains("read screen") || lower.contains("screen padh") || lower.contains("screen par kya") || lower.contains("screen dekho") || lower.contains("kya likha")) {
                return BrainDecision(spokenText, "read_screen", "", "", "")
            }

            val hasOpenWord = lower.contains("open") || lower.contains("kholo") || lower.contains("khol") || lower.contains("chalu")
            if (hasOpenWord && (lower.contains("gallery") || lower.contains("galery") || lower.contains("photos"))) {
                return BrainDecision(spokenText, "open_app", "gallery", "", "लो बॉस, गैलरी खोल दी!")
            }
            if (hasOpenWord && lower.contains("youtube") && !lower.contains("studio")) {
                return BrainDecision(spokenText, "open_app", "youtube", "", "लो बॉस, झटपट यूट्यूब खोल दिया!")
            }
            if (hasOpenWord && lower.contains("whatsapp")) {
                return BrainDecision(spokenText, "open_app", "whatsapp", "", "लो बॉस, व्हाट्सएप हाज़िर है!")
            }
            if (hasOpenWord && lower.contains("instagram")) {
                return BrainDecision(spokenText, "open_app", "instagram", "", "लो बॉस, इंस्टाग्राम खोल दिया!")
            }
            if (hasOpenWord && lower.contains("camera")) {
                return BrainDecision(spokenText, "open_app", "camera", "", "लो बॉस, कैमरा तैयार है, स्माइल प्लीज़!")
            }
        }
        return null
    }

    /**
     * Screen par likhe text ko samajh kar chhoti Hindi line mein sunane layak banata hai
     */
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
            .addFormDataPart(
                "prompt",
                "Indian user speaking Hindi and English (Hinglish). Common phrases: Screen par kya likha hai padh kar batao, Bluetooth on karo, Wi-Fi on karo, Is photo ko WhatsApp par status laga do, Instagram aur WhatsApp ko same time open karo, Instagram open karo Vishal Kumawat ko follow karo, Play Store par Snapchat search karke download karo, YouTube par Arijit Singh ya Masoom Sharma ke song play karo, Karim ko call karo, Mummy ko call karo."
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

Tum Max ho, ek smart, energetic aur chulbula Indian AI phone assistant jo Hindi aur English (Hinglish) dono samajhta hai.
Tum single action YA multi-step actions (steps array) chala sakte ho!
Available actions:
- "open_app": target = app name (youtube, instagram, whatsapp, gallery, camera, play store, settings, ya koi bhi app naam)
- "split_screen": target = "app1|app2" (jaise "instagram|whatsapp" - dono apps ek saath split screen mein kholne ke liye)
- "youtube_play": target = song/video search query
- "screen_agent": target = poora goal, extra = expected_app_package (jaise "com.instagram.android", "com.android.vending", ya "" agar current screen par hi kaam karna ho)
- "whatsapp": target = contact name/number, extra = message text
- "call": target = contact name/number
- "read_screen": target = "" (jab user screen padh kar batane ko kahe)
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

Examples:
- "Screen par kya likha hai padh kar batao" -> {"user_said":"$spokenText","action":"read_screen","target":"","extra":"","steps":[{"action":"read_screen","target":"","extra":""}],"reply":""}
- "Is photo ko WhatsApp par status laga do" -> {"user_said":"$spokenText","action":"screen_agent","target":"Current screen par jo photo dikh rahi hai use WhatsApp par My Status laga kar send karo","extra":"","steps":[{"action":"screen_agent","target":"Current screen par jo photo dikh rahi hai use WhatsApp par My Status laga kar send karo","extra":""}],"reply":"अभी इसे आपके व्हाट्सएप स्टेटस पर लगा देता हूँ बॉस!"}
- "Instagram aur WhatsApp ko same time open karo" -> {"user_said":"$spokenText","action":"split_screen","target":"instagram|whatsapp","extra":"","steps":[{"action":"split_screen","target":"instagram|whatsapp","extra":""}],"reply":"लो बॉस, इंस्टाग्राम और व्हाट्सएप दोनों को एक साथ खोल रहा हूँ!"}
- "Instagram open karo Vishal Kumawat ko follow karo" -> {"user_said":"$spokenText","action":"open_app","target":"instagram","extra":"","steps":[{"action":"open_app","target":"instagram","extra":""},{"action":"screen_agent","target":"Bottom search icon par click karke search box mein Vishal Kumawat type karo aur pehli profile khol kar Follow dabao","extra":"com.instagram.android"}],"reply":"ठीक है बॉस, इंस्टाग्राम खोल कर विशाल कुमावत को सर्च करके फॉलो कर रहा हूँ!"}
- "Play Store par Snapchat search karo download karo" -> {"user_said":"$spokenText","action":"open_app","target":"play store","extra":"","steps":[{"action":"open_app","target":"play store","extra":""},{"action":"screen_agent","target":"Search bar par tap karke Snapchat type karo aur Install button par click karo","extra":"com.android.vending"}],"reply":"लो बॉस, प्ले स्टोर खोल कर स्नैपचैट सर्च करके इंस्टॉल कर रहा हूँ!"}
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
            reply = "बॉस, ग्रोक मॉडल एरर $lastCode आया है।"
        )
    }

    /**
     * Autonomous Screen Observer-Thinker: Screen ka layout + switch states + X,Y coordinates dekh kar khud action leta hai
     */
    fun decideNextVisionStep(goal: String, spatialScreenMap: String, historyLog: String, stepNum: Int): JSONObject? {
        val apiKey = getGroqKey()
        if (apiKey.isBlank()) return null

        val chatUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.groq.com")
            .addPathSegment("openai")
            .addPathSegment("v1")
            .addPathSegment("chat")
            .addPathSegment("completions")
            .build()

        val prompt = """
Tum ek Autonomous Android Screen Agent ho. Tum pehle screen ko dekhte ho (Observe), phir sochte ho (Think), aur phir sahi coordinate par finger tap ya type karte ho (Act).

USER GOAL: "$goal"
STEP NUMBER: $stepNum
PREVIOUS STEPS TAKEN: $historyLog

CURRENT SCREEN LAYOUT:
$spatialScreenMap

Screen ko dhyan se dekho aur samjho ki abhi kya khula hai aur goal poora karne ke liye agla exact step kya hona chahiye.
SIRF valid JSON return karo (bina markdown ke):
{
  "thought": "chhota reasoning ki screen par kya dikh raha hai aur abhi kya karna hai",
  "op": "click | tap_xy | type | swipe | back | home | done",
  "node_id": -1,
  "x": 0,
  "y": 0,
  "swipe_dir": "down | up | left | right",
  "text": "",
  "done": false
}

Important Rules:
1. Settings/Bluetooth/Wi-Fi toggle switches ke liye: agar switch_checked pehle se desired state mein hai toh op="done", done=true kar do. Warna Switch node ya uski row ke center (x, y) par op="tap_xy" do (finger tap se Realme UI switch 100% toggle hota hai).
2. Share Sheet par WhatsApp Status lagane ke liye:
   - Step A: Agar Gallery mein photo khuli hai toh "Share" button par tap karo.
   - Step B: Agar Share Sheet khuli hai aur "WhatsApp" abhi nahi dikh raha (sirf Quick Share, Gmail dikh rahe hain), toh neeche wali apps row ke y coordinate par op="swipe", swipe_dir="left" karo.
   - Step C: Jab "WhatsApp" icon dikhe toh us par tap karo.
   - Step D: Jab WhatsApp mein "My status" dikhe toh us par tap karo, aur phir green "Send" button par tap karo.
3. Instagram Follow / Play Store Download ke liye:
   - Bottom Search icon ya top Search bar ke exact center (x, y) par op="tap_xy" karo.
   - Jab EditText box dikhe toh op="type" aur text mein search query do.
   - Jab target user ya Install button dikhe toh uske center (x, y) par op="tap_xy" karo.
4. Agar goal poora ho chuka hai toh op="done", done=true do.
        """.trimIndent()

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "user")
                put("content", prompt)
            })
        }
        val payload = JSONObject().apply {
            put("model", "llama-3.3-70b-versatile")
            put("messages", messages)
            put("temperature", 0.1)
        }
        val req = Request.Builder()
            .url(chatUrl)
            .addHeader("Authorization", "Bearer $apiKey")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string().orEmpty()
                val content = JSONObject(raw).optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "")
                    .orEmpty()
                    .trim()
                val start = content.indexOf('{')
                val end = content.lastIndexOf('}')
                if (start >= 0 && end > start) {
                    JSONObject(content.substring(start, end + 1))
                } else null
            }
        } catch (_: Exception) {
            null
        }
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
