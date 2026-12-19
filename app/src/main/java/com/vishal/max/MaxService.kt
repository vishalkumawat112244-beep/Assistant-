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
import android.media.AudioManager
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
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var brain: MaxBrain
    private lateinit var executor: MaxActionExecutor
    private var wakeEngine: WakeWordEngine? = null
    private var overlayController: MaxOverlayController? = null
    private var touchGuard: TouchGuardManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var speakingAnimJob: Job? = null
    private var liveManager: GeminiLiveManager? = null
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

        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HeyMax::WakeLock").apply {
                acquire()
            }
        } catch (_: Exception) {
        }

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
                        brain.speakText(alertMsg, "angry")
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
        if (ForceUpdateChecker.isUpdateBlocked) {
            stopSelf()
            return START_NOT_STICKY
        }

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
            !callerName.isNullOrBlank() -> "बॉस, $callerName का कॉल आ रहा है।"
            incomingNumber.isNotBlank() -> "बॉस, किसी अनजान नंबर से कॉल आ रहा है।"
            else -> "बॉस, इनकमिंग कॉल आ रहा है।"
        }
        startSpeakingLipSync(announcement)
        brain.speakText(announcement, "caring")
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

    private fun handleWakeTriggered(playBeep: Boolean = true) {
        if (isProcessingCommand) {
            liveManager?.stopLiveSession()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            lastDebugStatus.value = "Mic permission required"
            return
        }

        isProcessingCommand = true
        isListeningNow.value = true
        wakeEngine?.pause()
        brain.stopSpeaking()
        speakingAnimJob?.cancel()

        if (playBeep) {
            brain.playInstantWakeBeep()
        }

        overlayController?.show()
        overlayController?.updateState(RobotMood.THINKING, "Connecting live...", 0.35f)
        updateNotification("Hey Max • Live Voice Active")

        liveManager = GeminiLiveManager(
            context = this,
            executor = executor,
            brain = brain,
            onStateChanged = { mood, text, amp ->
                serviceScope.launch(Dispatchers.Main) {
                    overlayController?.updateState(mood, text, amp)
                }
            },
            onSessionClosed = {
                serviceScope.launch(Dispatchers.Main) {
                    isListeningNow.value = false
                    isProcessingCommand = false
                    overlayController?.setPassThrough(false)
                    overlayController?.updateState(RobotMood.IDLE, "", 0f)
                    updateNotification("Hey Max • Listening for 'Hey Max'")
                    syncWakeEngineWithPrefs()
                }
            }
        )
        liveManager?.startLiveSession()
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
        liveManager?.stopLiveSession()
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
