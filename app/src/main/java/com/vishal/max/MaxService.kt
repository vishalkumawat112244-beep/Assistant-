package com.vishal.max

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Recognizer
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class MaxService : Service() {

    companion object {
        const val CHANNEL_ID = "max_assistant_channel"
        const val NOTIF_ID = 1001
        const val ACTION_START_LISTENING = "com.vishal.max.START_LISTENING"
        const val ACTION_STOP_SERVICE = "com.vishal.max.STOP_SERVICE"
        const val ACTION_REFRESH_WAKE = "com.vishal.max.REFRESH_WAKE"

        val isServiceRunning = MutableStateFlow(false)
        val isListeningNow = MutableStateFlow(false)
        val lastDebugStatus = MutableStateFlow("Instant Active: 'Hey Max' sun raha hai")
        val lastUserTranscript = MutableStateFlow("")
        val lastAssistantReply = MutableStateFlow("")

        var instance: MaxService? = null

        private val OFFLINE_QUICK_GRAMMAR = JSONArray(
            listOf(
                "open youtube", "open whatsapp", "open instagram", "open play store",
                "open pinterest", "open camera", "open settings", "open chrome",
                "open maps", "open chatgpt", "open meesho", "open amazon",
                "good night", "good morning", "torch on", "torch off",
                "wifi on", "wifi off", "bluetooth on", "bluetooth off",
                "touch guard on", "touch guard off", "where are you",
                "[unk]"
            )
        ).toString()
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var brain: MaxBrain
    private lateinit var executor: MaxActionExecutor
    private var wakeEngine: WakeWordEngine? = null
    private var overlayController: MaxOverlayController? = null
    private var touchGuard: TouchGuardManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var speakingAnimJob: Job? = null
    private var lastAnnouncedCallTime = 0L

    @Volatile
    private var isProcessingCommand = false

    private val callStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
            val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
            if (state == TelephonyManager.EXTRA_STATE_RINGING) {
                val now = System.currentTimeMillis()
                if (now - lastAnnouncedCallTime < 6000L) return
                lastAnnouncedCallTime = now

                @Suppress("DEPRECATION")
                val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty()
                serviceScope.launch {
                    announceIncomingCall(incomingNumber)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        brain = MaxBrain(this)
        executor = MaxActionExecutor(this)
        createNotificationChannel()
        startForegroundSafe()
        isServiceRunning.value = true

        // Lock screen par CPU ko jagaye rakhne ke liye WakeLock
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HeyMax::WakeLock").apply {
                acquire()
            }
        } catch (_: Exception) {
        }

        // Initialize TouchGuard (Intruder Selfie + Full Volume + Motion Alert)
        touchGuard = TouchGuardManager(this) {
            serviceScope.launch {
                maximizeMediaVolume()
                CameraHelper.captureSilentPhoto(this@MaxService, useFrontCamera = true) { success, _ ->
                    serviceScope.launch(Dispatchers.Main) {
                        val alertMsg = if (success) {
                            "Boss, aapka phone kisi ne chhua hai! Maine uski photo le li hai."
                        } else {
                            "Boss, aapka phone kisi ne chhua hai!"
                        }
                        lastAssistantReply.value = alertMsg
                        brain.stopSpeaking()
                        startSpeakingLipSync(alertMsg)
                        brain.speakText(alertMsg)
                        speakingAnimJob?.cancel()
                        overlayController?.updateState(RobotMood.IDLE, "", 0f)
                    }
                }
            }
        }

        try {
            registerReceiver(callStateReceiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED))
        } catch (_: Exception) {
        }

        overlayController = MaxOverlayController(this) {
            serviceScope.launch {
                handleWakeTriggered(playBeep = true)
            }
        }.also {
            it.show()
            it.updateState(RobotMood.IDLE, "")
        }

        wakeEngine = WakeWordEngine(this) {
            serviceScope.launch {
                handleWakeTriggered(playBeep = true)
            }
        }
        syncWakeEngineWithPrefs()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundSafe()
        overlayController?.show()
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_LISTENING -> {
                serviceScope.launch {
                    handleWakeTriggered(playBeep = false)
                }
            }
            else -> {
                syncWakeEngineWithPrefs()
            }
        }
        return START_STICKY
    }

    private suspend fun announceIncomingCall(incomingNumber: String) {
        if (isProcessingCommand) return
        val callerName = if (incomingNumber.isNotBlank()) {
            executor.resolveContactNameByNumber(incomingNumber)
        } else {
            null
        }
        val announcement = when {
            !callerName.isNullOrBlank() -> "अरे सुनो ना बॉस, $callerName का कॉल आ रहा है!"
            incomingNumber.isNotBlank() -> "बॉस, किसी अनजान नंबर से कॉल आ रहा है!"
            else -> "बॉस, इनकमिंग कॉल आ रहा है!"
        }
        startSpeakingLipSync(announcement)
        brain.speakText(announcement)
        speakingAnimJob?.cancel()
        overlayController?.updateState(RobotMood.IDLE, "", 0f)
    }

    fun syncWakeEngineWithPrefs() {
        val prefs = getSharedPreferences(MaxBrain.PREFS_NAME, Context.MODE_PRIVATE)
        val wakeEnabled = prefs.getBoolean(MaxBrain.KEY_BACKGROUND_WAKE, true)
        if (wakeEnabled) {
            wakeEngine?.resume()
        } else {
            wakeEngine?.pause()
            lastDebugStatus.value = "Background 'Hey Max' OFF hai"
        }
    }

    private fun startForegroundSafe() {
        val notif = buildNotification("Hey Max • Listening for 'Hey Max'")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            startForeground(NOTIF_ID, notif)
        }
    }

    private suspend fun handleWakeTriggered(playBeep: Boolean = true) {
        if (isProcessingCommand) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            lastDebugStatus.value = "Mic permission required"
            return
        }

        isProcessingCommand = true
        wakeEngine?.pause()
        brain.stopSpeaking()
        speakingAnimJob?.cancel()

        try {
            isListeningNow.value = true
            overlayController?.show()
            overlayController?.updateState(RobotMood.LISTENING, "Boliye Boss...", 0.35f)
            updateNotification("Hey Max • Sun rahi hoon...")

            val (wavBytes, offlineHeard) = withContext(Dispatchers.IO) {
                if (playBeep) brain.playInstantWakeBeep()
                recordCommandFast()
            }
            isListeningNow.value = false

            if (wavBytes != null && wavBytes.size > 2000) {
                // 0. Check direct offline custom features first
                val lowerOffline = offlineHeard.lowercase()
                if (lowerOffline == "touch guard on") {
                    touchGuard?.startGuard()
                    speakAndFinish("TouchGuard on kar diya hai boss. Koi phone chhuega toh bata dungi!")
                    return
                } else if (lowerOffline == "touch guard off") {
                    touchGuard?.stopGuard()
                    speakAndFinish("TouchGuard band kar diya hai boss.")
                    return
                } else if (lowerOffline == "where are you") {
                    maximizeMediaVolume()
                    speakAndFinish("Boss, main yahan hoon! Mujhe yahan se utha lijiye!")
                    return
                }

                // 1. 0.3s OFFLINE LAUNCH (only if exact clean phrase matched without [unk])
                val instantDecision = if (offlineHeard.isNotBlank()) {
                    brain.tryInstantOfflineMatch(offlineHeard)
                } else {
                    null
                }

                // 2. Otherwise single fast Gemini Audio-to-Action call (~1.5s)
                val decision = if (instantDecision != null) {
                    instantDecision
                } else {
                    overlayController?.updateState(RobotMood.THINKING, "Samajh rahi hoon...", 0.25f)
                    val historySnippet = "${lastUserTranscript.value} -> ${lastAssistantReply.value}"
                    brain.thinkWithGroqAudio(wavBytes, historySnippet)
                }

                if (decision.action != "silent" && decision.userSaid.isNotBlank()) {
                    lastUserTranscript.value = decision.userSaid
                    val lowerSaid = decision.userSaid.lowercase()

                    // Handle Hindi/English custom voice features directly
                    when {
                        lowerSaid.contains("touch guard off") ||
                            lowerSaid.contains("guard band") ||
                            lowerSaid.contains("touchguard band") -> {
                            touchGuard?.stopGuard()
                            speakAndFinish("TouchGuard band kar diya hai boss.")
                            return
                        }
                        lowerSaid.contains("touch guard") ||
                            lowerSaid.contains("touchguard") ||
                            lowerSaid.contains("koi touch kare") ||
                            lowerSaid.contains("chhue to") -> {
                            touchGuard?.startGuard()
                            speakAndFinish("Theek hai boss, TouchGuard on kar diya hai. Koi phone chhuega toh turant bata dungi!")
                            return
                        }
                        lowerSaid.contains("kahan ho tum") ||
                            lowerSaid.contains("where are you") ||
                            lowerSaid.contains("kaha ho tum") -> {
                            maximizeMediaVolume()
                            speakAndFinish("Boss, main yahan hoon!")
                            return
                        }
                    }

                    overlayController?.updateState(RobotMood.THINKING, decision.userSaid, 0.25f)

                    overlayController?.setPassThrough(true)
                    val speakJob = serviceScope.launch {
                        startSpeakingLipSync(decision.reply)
                        brain.speakText(decision.reply)
                        speakingAnimJob?.cancel()
                        overlayController?.updateState(RobotMood.IDLE, "", 0f)
                    }

                    val outcome = try {
                        executor.executeDecision(decision, brain)
                    } finally {
                        overlayController?.setPassThrough(false)
                    }

                    val finalReply = outcome.spokenOverride ?: decision.reply
                    lastAssistantReply.value = finalReply

                    if (outcome.spokenOverride != null && outcome.spokenOverride != decision.reply) {
                        speakJob.cancel()
                        brain.stopSpeaking()
                        speakingAnimJob?.cancel()
                        startSpeakingLipSync(finalReply)
                        brain.speakText(finalReply)
                        speakingAnimJob?.cancel()
                        overlayController?.updateState(RobotMood.IDLE, "", 0f)
                    } else {
                        speakJob.join()
                    }
                }
            }
        } finally {
            speakingAnimJob?.cancel()
            isListeningNow.value = false
            isProcessingCommand = false
            overlayController?.setPassThrough(false)
            overlayController?.updateState(RobotMood.IDLE, "", 0f)
            updateNotification("Hey Max • Listening for 'Hey Max'")
            syncWakeEngineWithPrefs()
        }
    }

    private suspend fun speakAndFinish(message: String) {
        lastAssistantReply.value = message
        startSpeakingLipSync(message)
        brain.speakText(message)
        speakingAnimJob?.cancel()
        overlayController?.updateState(RobotMood.IDLE, "", 0f)
    }

    private fun maximizeMediaVolume() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, maxVol, 0)
        } catch (_: Exception) {
        }
    }

    private fun startSpeakingLipSync(replyText: String) {
        speakingAnimJob?.cancel()
        speakingAnimJob = serviceScope.launch {
            var step = 0
            while (isActive) {
                val amp = if (step % 2 == 0) 0.85f else 0.35f
                overlayController?.updateState(RobotMood.SPEAKING, replyText, amp)
                step++
                delay(110L)
            }
        }
    }

    private fun recordCommandFast(): Pair<ByteArray?, String> {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        } catch (_: Exception) {
            return Pair(null, "")
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return Pair(null, "")
        }

        val offlineRecognizer: Recognizer? = try {
            wakeEngine?.getSharedModel()?.let { Recognizer(it, sampleRate.toFloat(), OFFLINE_QUICK_GRAMMAR) }
        } catch (_: Exception) {
            null
        }

        val pcmOut = ByteArrayOutputStream()
        val buf = ShortArray(minBuf / 2)
        var heardSpeech = false
        var silenceMs = 0L
        var rawOfflineText = ""
        val startTime = System.currentTimeMillis()

        try {
            recorder.startRecording()
            while (System.currentTimeMillis() - startTime < 5500L) {
                val read = recorder.read(buf, 0, buf.size)
                if (read > 0) {
                    var maxAmp = 0
                    val byteBuf = ByteBuffer.allocate(read * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until read) {
                        val s = buf[i]
                        byteBuf.putShort(s)
                        val a = abs(s.toInt())
                        if (a > maxAmp) maxAmp = a
                    }
                    pcmOut.write(byteBuf.array())

                    if (offlineRecognizer != null) {
                        try {
                            val isFinal = offlineRecognizer.acceptWaveForm(buf, read)
                            val jsonStr = if (isFinal) offlineRecognizer.result else offlineRecognizer.partialResult
                            val obj = JSONObject(jsonStr)
                            val txt = (obj.optString("text", "").ifEmpty { obj.optString("partial", "") }).trim()
                            if (txt.isNotBlank()) rawOfflineText = txt
                        } catch (_: Exception) {
                        }
                    }

                    val normAmp = (maxAmp / 11000f).coerceIn(0.18f, 1f)
                    overlayController?.updateState(
                        RobotMood.LISTENING,
                        if (heardSpeech) "Sun rahi hoon..." else "Boliye Boss...",
                        normAmp
                    )

                    val chunkMs = (read * 1000L) / sampleRate
                    if (maxAmp > 950) {
                        heardSpeech = true
                        silenceMs = 0L
                    } else if (heardSpeech) {
                        silenceMs += chunkMs
                        if (silenceMs >= 340L) break
                    } else if (System.currentTimeMillis() - startTime > 2800L) {
                        break
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                recorder.stop()
                recorder.release()
            } catch (_: Exception) {
            }
            try {
                offlineRecognizer?.close()
            } catch (_: Exception) {
            }
        }

        if (!heardSpeech) return Pair(null, "")

        val cleanOffline = if (rawOfflineText.contains("[unk]")) "" else rawOfflineText
        return Pair(pcmToWav(pcmOut.toByteArray(), sampleRate), cleanOffline)
    }

    private fun pcmToWav(pcmData: ByteArray, sampleRate: Int): ByteArray {
        val totalDataLen = pcmData.size + 36
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(totalDataLen)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(pcmData.size)
        }.array()

        return ByteArrayOutputStream().apply {
            write(header)
            write(pcmData)
        }.toByteArray()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Hey Max Background Listener", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Hey Max")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(callStateReceiver)
        } catch (_: Exception) {
        }
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        touchGuard?.stopGuard()
        speakingAnimJob?.cancel()
        wakeEngine?.stop()
        brain.stopSpeaking()
        overlayController?.hide()
        isServiceRunning.value = false
        isListeningNow.value = false
        instance = null
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
