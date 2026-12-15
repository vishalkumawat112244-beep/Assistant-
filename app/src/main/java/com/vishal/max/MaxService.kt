package com.vishal.max

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MaxService : Service() {

    companion object {
        const val CHANNEL_ID = "max_ai_channel"
        const val NOTIF_ID = 1001
        val lastDebugStatus = MutableStateFlow("Ready")
        var isRunning = false
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var brain: MaxBrain
    private lateinit var executor: MaxActionExecutor
    private lateinit var memoryStore: MaxMemoryStore
    private var wakeEngine: WakeWordEngine? = null
    private var isHandlingCommand = false

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        brain = MaxBrain(this)
        executor = MaxActionExecutor(this)
        memoryStore = MaxMemoryStore(this)
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification("Hey AI • Listening for 'Hey Siri'"))

        try {
            wakeEngine = WakeWordEngine(this) {
                if (!isHandlingCommand) {
                    handleWakeTriggered()
                }
            }
            wakeEngine?.start()
        } catch (e: Exception) {
            lastDebugStatus.value = "Wake error: ${e.message}"
        }
    }

    private fun handleWakeTriggered() {
        isHandlingCommand = true
        serviceScope.launch {
            val acc = MaxAccessibilityService.instance
            try {
                acc?.showTrustedOverlay(thinking = false)
                brain.playInstantWakeBeep()

                try {
                    wakeEngine?.stop()
                } catch (_: Exception) {
                }

                val wavBytes = withContext(Dispatchers.IO) {
                    recordSingleUtteranceWav()
                }

                if (wavBytes != null) {
                    acc?.showTrustedOverlay(thinking = true)
                    val decision = brain.thinkWithGroqAudio(wavBytes, memoryStore.buildRecentContext())
                    if (decision.action != "silent" && decision.reply.isNotBlank()) {
                        val outcome = executor.executeDecision(decision, brain)
                        val finalReply = outcome.spokenOverride ?: decision.reply
                        memoryStore.saveEntry(decision.userSaid, outcome.actionLog, finalReply)
                        brain.speakText(finalReply)
                    }
                }
            } finally {
                acc?.hideTrustedOverlay()
                isHandlingCommand = false
                try {
                    wakeEngine?.start()
                } catch (_: Exception) {
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        try {
            wakeEngine?.stop()
        } catch (_: Exception) {
        }
        brain.stopSpeaking()
        MaxAccessibilityService.instance?.hideTrustedOverlay()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Hey AI Background Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(content: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingOpen = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Hey AI")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pendingOpen)
            .setOngoing(true)
            .build()
    }
}
