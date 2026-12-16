package com.vishal.max

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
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
        val lastDebugStatus = MutableStateFlow("Instant Active: 'Hey Siri' sun raha hai")
        val lastUserTranscript = MutableStateFlow("")
        val lastAssistantReply = MutableStateFlow("")

        var instance: MaxService? = null
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var brain: MaxBrain
    private lateinit var executor: MaxActionExecutor
    private var wakeEngine: WakeWordEngine? = null
    private var overlayController: MaxOverlayController? = null
    private var speakingAnimJob: Job? = null

    @Volatile
    private var isProcessingCommand = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        brain = MaxBrain(this)
        executor = MaxActionExecutor(this)
        createNotificationChannel()
        startForegroundSafe()
        isServiceRunning.value = true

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

    fun syncWakeEngineWithPrefs() {
        val prefs = getSharedPreferences(MaxBrain.PREFS_NAME, Context.MODE_PRIVATE)
        val wakeEnabled = prefs.getBoolean(MaxBrain.KEY_BACKGROUND_WAKE, true)
        if (wakeEnabled) {
            wakeEngine?.resume()
        } else {
            wakeEngine?.pause()
            lastDebugStatus.value = "Background 'Hey Siri' OFF hai"
        }
    }

    private fun startForegroundSafe() {
        val notif = buildNotification("Hey AI • Listening for 'Hey Siri'")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            startForeground(NOTIF_ID, notif)
        }
    }

    private suspend fun handleWakeTriggered(playBeep: Boolean = true) {
        if (isProcessingCommand) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            lastDebugStatus.value = "Mic permission required"
            return
        }

        isProcessingCommand = true
        wakeEngine?.pause()
        brain.stopSpeaking()
        speakingAnimJob?.cancel()

        try {
            // 1. Show overlay immediately on Main thread (0ms lag!)
            isListeningNow.value = true
            overlayController?.show()
            overlayController?.updateState(RobotMood.LISTENING, "Boliye Boss...", 0.35f)
            updateNotification("Hey AI • Sun rahi hoon...")

            // 2. Play beep & record on IO thread so UI/animations stay 60fps smooth!
            val (wavBytes, liveVoskText) = withContext(Dispatchers.IO) {
                if (playBeep) {
                    brain.playInstantWakeBeep()
                }
                recordCommandWithLiveText()
            }
            isListeningNow.value = false

            if (wavBytes != null && wavBytes.size > 3200) {
                val previewText = liveVoskText.ifBlank { "Soch rahi hoon..." }
                updateNotification("Hey AI • $previewText")
                overlayController?.updateState(RobotMood.THINKING, previewText, 0.25f)

                val historySnippet = "${lastUserTranscript.value} -> ${lastAssistantReply.value}"
                val decision = brain.thinkWithGroqAudio(wavBytes, historySnippet)

                if (decision.action != "silent" && decision.userSaid.isNotBlank()) {
                    lastUserTranscript.value = decision.userSaid
                    overlayController?.updateState(RobotMood.THINKING, decision.userSaid, 0.25f)

                    overlayController?.setPassThrough(true)
                    val outcome = try {
                        executor.executeDecision(decision, brain)
                    } finally {
                        overlayController?.setPassThrough(false)
                    }

                    val finalReply = outcome.spokenOverride ?: decision.reply
                    lastAssistantReply.value = finalReply

                    startSpeakingLipSync(finalReply)
                    brain.speakText(finalReply)
                    speakingAnimJob?.cancel()
                    overlayController?.updateState(RobotMood.IDLE, finalReply, 0f)
                    delay(1400L)
                }
            }
        } finally {
            speakingAnimJob?.cancel()
            isListeningNow.value = false
            isProcessingCommand = false
            overlayController?.updateState(RobotMood.IDLE, "", 0f)
            updateNotification("Hey AI • Listening for 'Hey Siri'")
            syncWakeEngineWithPrefs()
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
                delay(115L)
            }
        }
    }

    private fun recordCommandWithLiveText(): Pair<ByteArray?, String> {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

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

        // Reuse loaded offline Vosk model for real-time live captions (zero system beep!)
        val liveRecognizer: Recognizer? = try {
            wakeEngine?.getSharedModel()?.let { Recognizer(it, sampleRate.toFloat()) }
        } catch (_: Exception) {
            null
        }

        val pcmOut = ByteArrayOutputStream()
        val buf = ShortArray(minBuf / 2)
        var heardSpeech = false
        var silenceMs = 0L
        var latestCaption = ""
        val startTime = System.currentTimeMillis()

        try {
            recorder.startRecording()
            while (System.currentTimeMillis() - startTime < 6500L) {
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

                    // Extract live words as user speaks!
                    if (liveRecognizer != null) {
                        try {
                            val isFinal = liveRecognizer.acceptWaveForm(buf, read)
                            val jsonStr = if (isFinal) liveRecognizer.result else liveRecognizer.partialResult
                            val obj = JSONObject(jsonStr)
                            val spokenSoFar = (obj.optString("text", "").ifEmpty { obj.optString("partial", "") }).trim()
                            if (spokenSoFar.isNotBlank()) {
                                latestCaption = spokenSoFar
                            }
                        } catch (_: Exception) {
                        }
                    }

                    val normAmp = (maxAmp / 11000f).coerceIn(0.18f, 1f)
                    val bubbleMsg = when {
                        latestCaption.isNotBlank() -> latestCaption
                        heardSpeech -> "Sun rahi hoon..."
                        else -> "Boliye Boss..."
                    }
                    overlayController?.updateState(RobotMood.LISTENING, bubbleMsg, normAmp)

                    val chunkMs = (read * 1000L) / sampleRate
                    if (maxAmp > 950) {
                        heardSpeech = true
                        silenceMs = 0L
                    } else if (heardSpeech) {
                        silenceMs += chunkMs
                        if (silenceMs >= 950L) break
                    } else if (System.currentTimeMillis() - startTime > 3600L) {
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
                liveRecognizer?.close()
            } catch (_: Exception) {
            }
        }

        if (!heardSpeech) return Pair(null, "")
        return Pair(pcmToWav(pcmOut.toByteArray(), sampleRate), latestCaption)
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
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Hey AI Background Listener",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Hey AI")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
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
