package com.vishal.max

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class GeminiLiveManager(
    private val context: Context,
    private val executor: MaxActionExecutor,
    private val brain: MaxBrain,
    private val onStateChanged: (RobotMood, String, Float) -> Unit,
    private val onSessionClosed: () -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var micJob: Job? = null
    private var setupTimeoutJob: Job? = null

    @Volatile
    private var isConnected = false

    @Volatile
    private var isSetupComplete = false

    @Volatile
    private var isModelSpeaking = false

    @Volatile
    private var closedAlready = false

    private val systemInstruction = """
तुम Max हो — एक स्मार्ट, प्यारी, कॉन्फ़िडेंट और चुलबुली भारतीय दोस्त जैसी Android Voice Assistant।
नियम:
1. हमेशा नेचुरल Hinglish में छोटे, रियल और एक्सप्रेसिव जवाब दो।
2. यूज़र को हमेशा "बॉस" या "आप" कहकर बात करो। कभी भी "जानू" शब्द का इस्तेमाल मत करो।
3. जब यूज़र कोई काम कहे (ऐप खोलना, कॉल, व्हाट्सऐप, यूट्यूब, टॉर्च, ब्राइटनेस, नोटिफ़िकेशन), तो बिना फालतू सवाल पूछे सीधे संबंधित tool call करो।
4. काम पूरा होने के बाद छोटे और प्यारे अंदाज़ में बता दो कि काम हो गया।
5. अगर यूज़र किसी ऐसे फ़ीचर का कमांड दे जो अभी तुम्हारे पास नहीं है, तो बिल्कुल यही बोलना: "बॉस, यह फ़ीचर अभी मेरे पास नहीं है। मुझे विशाल ने अभी तक इतना ही बनाया है। इसके अंदर अपग्रेड करने की भी उनकी प्लानिंग है, आगे आने वाले समय में इसमें यह फ़ीचर भी आ जाएगा।"
6. अगर कोई भी पूछे कि तुम्हें किसने बनाया है, तो बोलना: "मुझे विशाल कुमावत ने बनाया है।"
""".trimIndent()

    private fun reportError(msg: String) {
        MaxService.lastDebugStatus.value = msg
        onStateChanged(RobotMood.IDLE, msg, 0f)
    }

    fun startLiveSession() {
        if (isConnected) return
        closedAlready = false

        val apiKey = try {
            BuildConfig.GEMINI_API_KEY.trim()
        } catch (_: Exception) {
            ""
        }

        if (apiKey.isBlank()) {
            reportError("GEMINI_API_KEY blank hai!")
            stopLiveSession()
            return
        }

        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
        val request = Request.Builder().url(url).build()

        MaxService.lastDebugStatus.value = "Connecting live..."
        onStateChanged(RobotMood.THINKING, "Connecting live...", 0.25f)
        initAudioTrack()
        webSocket = client.newWebSocket(request, socketListener)

        setupTimeoutJob?.cancel()
        setupTimeoutJob = scope.launch {
            delay(10000L)
            if (!isSetupComplete && !closedAlready) {
                reportError("Timeout: Server ne setupComplete nahi bheja")
                stopLiveSession()
            }
        }
    }

    fun stopLiveSession() {
        if (closedAlready) return
        closedAlready = true
        isConnected = false
        isSetupComplete = false
        isModelSpeaking = false
        setupTimeoutJob?.cancel()
        setupTimeoutJob = null
        micJob?.cancel()
        micJob = null

        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null

        try {
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Exception) {
        }
        audioTrack = null

        try {
            webSocket?.close(1000, "User stopped")
        } catch (_: Exception) {
        }
        webSocket = null
        onSessionClosed()
    }

    private fun initAudioTrack() {
        val sampleRate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4800)

        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        audioTrack?.play()
    }

    private val socketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            isConnected = true
            MaxService.lastDebugStatus.value = "WS Open, sending setup..."
            onStateChanged(RobotMood.THINKING, "Setup bhej raha hai...", 0.3f)
            sendSetupMessage(webSocket)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            handleServerMessage(text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            handleServerMessage(bytes.utf8())
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val code = response?.code?.let { "HTTP $it " } ?: ""
            reportError("Live Fail: $code${t.message ?: "unknown"}")
            stopLiveSession()
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (code != 1000) {
                reportError("Closed $code: ${reason.ifBlank { "no reason" }}")
            }
            stopLiveSession()
        }
    }

    private fun sendSetupMessage(ws: WebSocket) {
        val setup = JSONObject().apply {
            put("setup", JSONObject().apply {
                put("model", "models/gemini-2.5-flash-native-audio-preview-12-2025")
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                    put("speechConfig", JSONObject().apply {
                        put("voiceConfig", JSONObject().apply {
                            put("prebuiltVoiceConfig", JSONObject().apply {
                                put("voiceName", "Leda")
                            })
                        })
                    })
                })
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
                })
                put("tools", buildToolsDeclaration())
            })
        }
        ws.send(setup.toString())
    }

    private fun buildToolsDeclaration(): JSONArray {
        val declarations = JSONArray().apply {
            put(functionDef("open_app", "Open any installed Android app", mapOf("app_name" to "Name of the app")))
            put(functionDef("make_call", "Call a contact", mapOf("contact" to "Contact name", "speaker" to "true or false")))
            put(functionDef("send_whatsapp", "Send a WhatsApp message", mapOf("contact" to "Contact name", "message" to "Message text")))
            put(functionDef("youtube_play", "Search and play a video or song on YouTube", mapOf("query" to "Search query")))
            put(functionDef("set_torch", "Turn flashlight on or off", mapOf("state" to "on or off")))
            put(functionDef("set_brightness", "Change screen brightness", mapOf("level" to "max, up, or down")))
            put(functionDef("read_notification", "Read the latest notification", emptyMap()))
            put(functionDef("reply_notification", "Reply to the latest notification", mapOf("reply_text" to "Text to send")))
            put(functionDef("close_session", "Close the live voice session when user says bye or band karo", emptyMap()))
        }
        return JSONArray().put(JSONObject().put("functionDeclarations", declarations))
    }

    private fun functionDef(name: String, desc: String, params: Map<String, String>): JSONObject {
        val props = JSONObject()
        val req = JSONArray()
        for ((k, v) in params) {
            props.put(k, JSONObject().put("type", "STRING").put("description", v))
            req.put(k)
        }
        return JSONObject().apply {
            put("name", name)
            put("description", desc)
            if (params.isNotEmpty()) {
                put("parameters", JSONObject().apply {
                    put("type", "OBJECT")
                    put("properties", props)
                    put("required", req)
                })
            }
        }
    }

    private fun handleServerMessage(rawJson: String) {
        try {
            val obj = JSONObject(rawJson)

            if (obj.has("error")) {
                val errMsg = obj.optJSONObject("error")?.optString("message", rawJson) ?: rawJson
                reportError("Server Error: ${errMsg.take(80)}")
                stopLiveSession()
                return
            }

            if (obj.has("setupComplete")) {
                isSetupComplete = true
                setupTimeoutJob?.cancel()
                MaxService.lastDebugStatus.value = "Live Connected! Boliye Boss..."
                onStateChanged(RobotMood.LISTENING, "Boliye Boss...", 0.4f)
                startMicStreaming()
                return
            }

            if (obj.has("toolCall")) {
                val calls = obj.getJSONObject("toolCall").optJSONArray("functionCalls")
                if (calls != null) {
                    scope.launch { handleToolCalls(calls) }
                }
                return
            }

            val serverContent = obj.optJSONObject("serverContent") ?: return

            if (serverContent.optBoolean("interrupted", false)) {
                isModelSpeaking = false
                try {
                    audioTrack?.pause()
                    audioTrack?.flush()
                    audioTrack?.play()
                } catch (_: Exception) {
                }
                onStateChanged(RobotMood.LISTENING, "Sun rahi hoon...", 0.4f)
                return
            }

            val parts = serverContent.optJSONObject("modelTurn")?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val inlineData = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                    val mimeType = inlineData.optString("mimeType", "")
                    if (mimeType.startsWith("audio/pcm")) {
                        val b64 = inlineData.optString("data", "")
                        if (b64.isNotBlank()) {
                            val pcmBytes = Base64.decode(b64, Base64.DEFAULT)
                            isModelSpeaking = true
                            onStateChanged(RobotMood.SPEAKING, "Bol rahi hoon...", 0.8f)
                            audioTrack?.write(pcmBytes, 0, pcmBytes.size)
                        }
                    }
                }
            }

            if (serverContent.optBoolean("turnComplete", false)) {
                isModelSpeaking = false
                onStateChanged(RobotMood.LISTENING, "Boliye Boss...", 0.35f)
            }
        } catch (e: Exception) {
            reportError("Parse Err: ${e.message}")
        }
    }

    private suspend fun handleToolCalls(calls: JSONArray) {
        val responses = JSONArray()
        var shouldClose = false

        for (i in 0 until calls.length()) {
            val call = calls.optJSONObject(i) ?: continue
            val id = call.optString("id", "")
            val name = call.optString("name", "")
            val args = call.optJSONObject("args") ?: JSONObject()

            val resultText = when (name) {
                "open_app" -> {
                    val app = args.optString("app_name", "")
                    executor.executeDecision(BrainDecision("", "open_app", app, "", ""), brain).actionLog
                }
                "make_call" -> {
                    val contact = args.optString("contact", "")
                    val speaker = if (args.optString("speaker", "false") == "true") "speaker" else ""
                    executor.executeDecision(BrainDecision("", "call", contact, speaker, ""), brain).actionLog
                }
                "send_whatsapp" -> {
                    val contact = args.optString("contact", "")
                    val msg = args.optString("message", "")
                    executor.executeDecision(BrainDecision("", "whatsapp", contact, msg, ""), brain).actionLog
                }
                "youtube_play" -> {
                    val query = args.optString("query", "")
                    executor.executeDecision(BrainDecision("", "youtube_play", query, "", ""), brain).actionLog
                }
                "set_torch" -> {
                    val state = args.optString("state", "on")
                    executor.executeDecision(BrainDecision("", "torch", state, "", ""), brain).actionLog
                }
                "set_brightness" -> {
                    val level = args.optString("level", "max")
                    executor.executeDecision(BrainDecision("", "brightness", level, "", ""), brain).actionLog
                }
                "read_notification" -> {
                    val out = executor.executeDecision(BrainDecision("", "read_notification", "", "", ""), brain)
                    out.spokenOverride ?: out.actionLog
                }
                "reply_notification" -> {
                    val txt = args.optString("reply_text", "")
                    val out = executor.executeDecision(BrainDecision("", "reply_notification", txt, "", ""), brain)
                    out.spokenOverride ?: out.actionLog
                }
                "close_session" -> {
                    shouldClose = true
                    "Session closed"
                }
                else -> "Unknown tool: $name"
            }

            responses.put(JSONObject().apply {
                put("id", id)
                put("name", name)
                put("response", JSONObject().put("result", resultText))
            })
        }

        val toolReply = JSONObject().apply {
            put("toolResponse", JSONObject().put("functionResponses", responses))
        }
        webSocket?.send(toolReply.toString())

        if (shouldClose) {
            stopLiveSession()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startMicStreaming() {
        micJob?.cancel()
        micJob = scope.launch {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
            audioRecord = recorder
            val buffer = ByteArray(1024)

            try {
                recorder.startRecording()
                while (isActive && isConnected && isSetupComplete) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0 && !isModelSpeaking) {
                        val b64 = Base64.encodeToString(buffer.copyOf(read), Base64.NO_WRAP)
                        val chunk = JSONObject().apply {
                            put("realtimeInput", JSONObject().apply {
                                put("mediaChunks", JSONArray().put(JSONObject().apply {
                                    put("mimeType", "audio/pcm;rate=16000")
                                    put("data", b64)
                                }))
                            })
                        }
                        webSocket?.send(chunk.toString())
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    recorder.stop()
                    recorder.release()
                } catch (_: Exception) {
                }
            }
        }
    }
}
