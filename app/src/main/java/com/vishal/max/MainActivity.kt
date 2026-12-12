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
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class MainActivity : ComponentActivity() {

    private val tick = mutableStateOf(0)

    private val micLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        tick.value = tick.value + 1
    }

    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        tick.value = tick.value + 1
    }

    private val contactsCallLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        tick.value = tick.value + 1
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaxApp()
        }
    }

    override fun onResume() {
        super.onResume()
        tick.value = tick.value + 1
    }

    private fun hasMic(t: Int): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasNotif(t: Int): Boolean {
        if (Build.VERSION.SDK_INT >= 33) {
            return ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    private fun hasOverlay(t: Int): Boolean {
        return Settings.canDrawOverlays(this)
    }

    private fun hasBattery(t: Int): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun hasContactsAndCall(t: Int): Boolean {
        val c = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val p = ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        return c && p
    }

    private fun hasAccessibility(t: Int): Boolean {
        return MaxAccessibilityService.instance != null
    }

    private fun askOverlay() {
        val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + packageName))
        startActivity(i)
    }

    private fun askBattery() {
        val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + packageName))
        startActivity(i)
    }

    private fun askAccessibility() {
        val i = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        startActivity(i)
    }

    private fun togglePower() {
        if (MaxService.running.value) {
            stopService(Intent(this, MaxService::class.java))
            return
        }
        val t = tick.value
        if (!hasMic(t) || !hasNotif(t) || !hasOverlay(t)) {
            Toast.makeText(this, "Pehle upar wali teeno permission do, Boss", Toast.LENGTH_LONG).show()
            return
        }
        ContextCompat.startForegroundService(this, Intent(this, MaxService::class.java))
    }

    @Composable
    private fun MaxApp() {
        val refresh = tick.value
        val tab = remember { mutableStateOf(0) }
        val on = MaxService.running.value

        Column(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(0xFF0B1F4A), Color(0xFF050B1F))))
                .systemBarsPadding()
        ) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (tab.value == 0) {
                    HomeTab(
                        on,
                        hasMic(refresh),
                        hasNotif(refresh),
                        hasOverlay(refresh),
                        hasBattery(refresh),
                        hasContactsAndCall(refresh),
                        hasAccessibility(refresh)
                    )
                } else if (tab.value == 1) {
                    HistoryTab(refresh)
                } else if (tab.value == 2) {
                    SettingsTab()
                } else {
                    FeaturesTab()
                }
            }
            BottomBar(tab.value) { tab.value = it }
        }
    }

    @Composable
    private fun HomeTab(
        on: Boolean,
        mic: Boolean,
        notif: Boolean,
        overlay: Boolean,
        battery: Boolean,
        contactsCall: Boolean,
        accessibility: Boolean
    ) {
        val ring = if (on) Color(0xFF2EE6A6) else Color(0xFF2EC4FF)

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            Arrangement.Top,
            Alignment.CenterHorizontally
        ) {
            Label("Namaste, Boss", Color(0xFFB0C4FF), 14, false)
            Label("MAX", Color.White, 32, true)
            Spacer(Modifier.height(22.dp))

            Box(
                Modifier
                    .size(160.dp)
                    .clip(CircleShape)
                    .background(Brush.radialGradient(listOf(Color(0xFF123A7A), Color(0xFF071533))))
                    .border(3.dp, ring, CircleShape)
                    .clickable { togglePower() },
                Alignment.Center
            ) {
                Label("\u23FB", ring, 64, false)
            }

            Spacer(Modifier.height(14.dp))
            Label("MAX Voice Assistant", Color.White, 18, true)
            Label(
                if (on) "Chalu hai - 'Hey Siri' bolo ya bubble dabao" else "Band hai - chalane ke liye power dabao",
                Color(0xFF8FA8E8),
                13,
                false
            )
            Spacer(Modifier.height(20.dp))

            PermRow("Mic permission", mic) {
                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
            Spacer(Modifier.height(10.dp))
            PermRow("Notification permission", notif) {
                if (Build.VERSION.SDK_INT >= 33) {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            Spacer(Modifier.height(10.dp))
            PermRow("Dusre apps ke upar dikhana (bubble)", overlay) {
                askOverlay()
            }
            Spacer(Modifier.height(10.dp))
            PermRow("Contacts & Direct Call permission", contactsCall) {
                contactsCallLauncher.launch(
                    arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
                )
            }
            Spacer(Modifier.height(10.dp))
            PermRow("Accessibility (Screen Read & Auto-Click)", accessibility) {
                askAccessibility()
            }
            Spacer(Modifier.height(10.dp))
            PermRow("Battery: Unrestricted (zaroori)", battery) {
                askBattery()
            }
        }
    }

    @Composable
    private fun HistoryTab(refreshTick: Int) {
        val mem = remember(refreshTick) { MaxMemory(this) }
        val items = remember(refreshTick) { mem.getAllItems().reversed() }

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            Label("Max Memory & History", Color.White, 20, true)
            if (items.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF1A3366))
                        .clickable {
                            mem.clear()
                            tick.value = tick.value + 1
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Label("Memory Saaf Karein", Color(0xFFFFB74D), 12, true)
                }
            }
            Spacer(Modifier.height(16.dp))

            if (items.isEmpty()) {
                Label("Abhi tak koi baatcheet save nahi hui hai, Boss.", Color(0xFF8FA8E8), 14, false)
            } else {
                for (item in items) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF12254D))
                            .padding(14.dp)
                    ) {
                        Label(item.time, Color(0xFF7F90B8), 11, false)
                        Spacer(Modifier.height(4.dp))
                        Label("Boss: ${item.userSaid}", Color.White, 14, true)
                        Spacer(Modifier.height(4.dp))
                        Label("Action: ${item.actionDone}", Color(0xFF2EE6A6), 12, false)
                        Spacer(Modifier.height(4.dp))
                        Label("Max: ${item.maxReplied}", Color(0xFFB0C4FF), 13, false)
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
        }
    }

    @Composable
    private fun SettingsTab() {
        val groqOk = BuildConfig.GROQ_API_KEY.trim().isNotEmpty()
        val cartesiaOk = BuildConfig.CARTESIA_API_KEY.trim().isNotEmpty()
        val accOk = MaxAccessibilityService.instance != null
        val lastStatus = MaxService.lastDebugStatus.value

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            Label("Max Diagnostic & Settings", Color.White, 20, true)
            Spacer(Modifier.height(16.dp))

            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF12254D))
                    .padding(14.dp)
            ) {
                Label(
                    "Groq Whisper + Llama: ${if (groqOk) "Connected" else "MISSING!"}",
                    if (groqOk) Color(0xFF2EE6A6) else Color(0xFFFF8A80),
                    14,
                    true
                )
                Spacer(Modifier.height(6.dp))
                Label(
                    "Cartesia Voice (4459a9a5...): ${if (cartesiaOk) "Connected" else "MISSING!"}",
                    if (cartesiaOk) Color(0xFF2EE6A6) else Color(0xFFFF8A80),
                    14,
                    true
                )
                Spacer(Modifier.height(6.dp))
                Label(
                    "Accessibility Screen Control: ${if (accOk) "Active" else "Band hai (Home se on karein)"}",
                    if (accOk) Color(0xFF2EE6A6) else Color(0xFFFFB74D),
                    14,
                    true
                )
                Spacer(Modifier.height(10.dp))
                Label("Last Activity: $lastStatus", Color(0xFFB0C4FF), 13, false)
            }
        }
    }

    @Composable
    private fun FeaturesTab() {
        val commands = listOf(
            "\"Hey Siri\" -> Chulbule andaaz mein Max jagana",
            "\"YouTube aur Instagram split screen mein open karo\" -> Ek saath 2 apps",
            "\"YouTube par Arijit Singh ke song play karo\" -> Search karke auto-play",
            "\"Instagram par Vishal Kumawat search karke follow karo\" -> Auto search & follow",
            "\"Ise mere WhatsApp par status laga do\" -> Gallery photo/video ko status lagana",
            "\"Is app mein search karke download karo\" -> Kisi bhi nayi app ko screen dekh kar chalana",
            "\"Mummy ko call lagao\" -> Emoji wale contacts ko bhi direct call",
            "\"WhatsApp par Vishal Kumawat ko Hi bhejo\" -> Type karke auto-send"
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            Label("Max Super Features", Color.White, 20, true)
            Spacer(Modifier.height(16.dp))
            for (cmd in commands) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF12254D))
                        .padding(14.dp)
                ) {
                    Label(cmd, Color.White, 14, false)
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }

    @Composable
    private fun PermRow(title: String, ok: Boolean, onClick: () -> Unit) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF12254D))
                .clickable { onClick() }
                .padding(14.dp),
            Arrangement.SpaceBetween,
            Alignment.CenterVertically
        ) {
            Label(title, Color.White, 14, false)
            Label(
                if (ok) "\u2714 Mil gayi" else "Dabao",
                if (ok) Color(0xFF4CAF50) else Color(0xFFFFB74D),
                13,
                true
            )
        }
    }

    @Composable
    private fun BottomBar(selected: Int, onSelect: (Int) -> Unit) {
        val names = listOf("Home", "History", "Settings", "Features")
        val icons = listOf("\uD83C\uDFE0", "\uD83D\uDD58", "\u2699", "\u2728")

        Row(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF0A1633))
                .padding(6.dp)
        ) {
            for (i in names.indices) {
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelect(i) }
                        .padding(8.dp),
                    Arrangement.Center,
                    Alignment.CenterHorizontally
                ) {
                    Label(icons[i], Color.White, 18, false)
                    Label(
                        names[i],
                        if (i == selected) Color(0xFF2EC4FF) else Color(0xFF7F90B8),
                        11,
                        i == selected
                    )
                }
            }
        }
    }

    @Composable
    private fun Label(text: String, color: Color, size: Int, bold: Boolean) {
        Text(
            text,
            Modifier,
            color,
            size.sp,
            FontStyle.Normal,
            if (bold) FontWeight.Bold else FontWeight.Normal
        )
    }
}

// =====================================================================
//  Foreground Service + Dynamic Island Plasma UI + Multi-Step Executor
// =====================================================================

class MaxService : Service() {

    companion object {
        val running = mutableStateOf(false)
        val lastDebugStatus = mutableStateOf("Abhi tak koi command nahi aayi")
        private const val CHANNEL_ID = "max_service"
        private const val NOTIF_ID = 101
        private const val ACTION_STOP = "com.vishal.max.STOP"
    }

    private val crashGuard = CoroutineExceptionHandler { _, throwable ->
        try {
            hideEdgeGlow()
            bubble?.background = circle(0xFF1565C0.toInt())
            val msg = "Error: ${throwable.message ?: "unknown"}"
            lastDebugStatus.value = msg
            updateNotif(msg)
            wakeEngine.resumeWakeWord()
        } catch (_: Exception) {
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + crashGuard)
    private lateinit var brain: MaxBrain
    private lateinit var memory: MaxMemory
    private lateinit var executor: MaxActionExecutor
    private lateinit var wakeEngine: WakeWordEngine

    private var windowManager: WindowManager? = null
    private var bubble: TextView? = null
    private var glowView: EdgeGlowView? = null
    private var activeJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        brain = MaxBrain(this)
        memory = MaxMemory(this)
        executor = MaxActionExecutor(this)
        wakeEngine = WakeWordEngine(this) {
            scope.launch {
                triggerAssistant()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null && ACTION_STOP == intent.action) {
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForeground()
        showBubble()
        wakeEngine.start()
        running.value = true
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val n = buildNotification("'Hey Siri' bolo ya bubble dabao")
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun buildNotification(text: String): Notification {
        val builder: Notification.Builder
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(CHANNEL_ID, "Max Service", NotificationManager.IMPORTANCE_LOW)
            ch.setSound(null, null)
            nm.createNotificationChannel(ch)
            builder = Notification.Builder(this, CHANNEL_ID)
        } else {
            builder = Notification.Builder(this)
        }

        val stopIntent = Intent(this, MaxService::class.java)
        stopIntent.action = ACTION_STOP
        val pi = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val icon = Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel)
        val action = Notification.Action.Builder(icon, "Band karo", pi).build()

        builder.setContentTitle("Max AI")
        builder.setContentText(text)
        builder.setSmallIcon(android.R.drawable.ic_btn_speak_now)
        builder.setOngoing(true)
        builder.addAction(action)
        return builder.build()
    }

    private fun updateNotif(text: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(text))
        } catch (_: Exception) {
        }
    }

    private fun circle(color: Int): GradientDrawable {
        val g = GradientDrawable()
        g.shape = GradientDrawable.OVAL
        g.setColor(color)
        g.setStroke(4, 0xFF2EC4FF.toInt())
        return g
    }

    private fun showEdgeGlow() {
        if (glowView != null) return
        val wm = windowManager ?: (getSystemService(Context.WINDOW_SERVICE) as WindowManager)
        windowManager = wm

        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START

        val gv = EdgeGlowView(this)
        gv.isThinking = false
        try {
            wm.addView(gv, lp)
            glowView = gv
        } catch (_: Exception) {
        }
    }

    private fun hideEdgeGlow() {
        val gv = glowView ?: return
        val wm = windowManager
        try {
            wm?.removeView(gv)
        } catch (_: Exception) {
        }
        glowView = null
    }

    private fun showBubble() {
        if (bubble != null) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val density = resources.displayMetrics.density
        val size = (64 * density).toInt()

        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val lp = WindowManager.LayoutParams(
            size,
            size,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = (16 * density).toInt()
        lp.y = (180 * density).toInt()

        val tv = TextView(this)
        tv.text = "M"
        tv.gravity = Gravity.CENTER
        tv.textSize = 24f
        tv.setTextColor(0xFFFFFFFF.toInt())
        tv.isSoundEffectsEnabled = false
        tv.elevation = 14f * density
        tv.background = circle(0xFF1565C0.toInt())

        tv.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var downX = 0f
            private var downY = 0f
            private var moved = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                if (event.action == MotionEvent.ACTION_DOWN) {
                    startX = lp.x
                    startY = lp.y
                    downX = event.rawX
                    downY = event.rawY
                    moved = false
                    return true
                }
                if (event.action == MotionEvent.ACTION_MOVE) {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > 30 || abs(dy) > 30) {
                        moved = true
                    }
                    if (moved) {
                        lp.x = startX + dx
                        lp.y = startY + dy
                        wm.updateViewLayout(v, lp)
                    }
                    return true
                }
                if (event.action == MotionEvent.ACTION_UP) {
                    if (!moved) {
                        triggerAssistant()
                    }
                    return true
                }
                return false
            }
        })

        wm.addView(tv, lp)
        bubble = tv
    }

    private fun triggerAssistant() {
        if (activeJob?.isActive == true) {
            activeJob?.cancel()
            brain.stopSpeaking()
            hideEdgeGlow()
            bubble?.background = circle(0xFF1565C0.toInt())
            updateNotif("'Hey Siri' bolo ya bubble dabao")
            wakeEngine.resumeWakeWord()
            return
        }

        wakeEngine.muteWhileSpeaking()

        activeJob = scope.launch {
            try {
                // 1. Dynamic Island Plasma Capsule ON (Listening mode) + Bubble Green
                showEdgeGlow()
                glowView?.isThinking = false
                bubble?.background = circle(0xFF2E7D32.toInt())
                updateNotif("Max sunne ke liye taiyar hai...")

                // 2. Har baar naya chulbula greeting bole
                brain.speakGreeting()

                // 3. Silent audio recording (Hindi + English mix)
                updateNotif("Max sun raha hai... boliye Boss")
                val wavBytes = wakeEngine.recordCommandAudio(8000L)

                if (wavBytes == null) {
                    lastDebugStatus.value = "Kuchh sunai nahi diya (Silence)"
                    updateNotif("Kuchh sunai nahi diya Boss")
                    return@launch
                }

                // 4. Thinking spinner mode + Groq Whisper & Llama se multi-step decision le
                glowView?.isThinking = true
                bubble?.background = circle(0xFF6A1B9A.toInt())
                lastDebugStatus.value = "Groq soch raha hai..."
                updateNotif("Max soch raha hai...")

                val pastContext = memory.buildPromptContext()
                val decision = brain.thinkWithGroqAudio(wavBytes, pastContext)

                if (decision.action == "silent" || decision.reply.isBlank()) {
                    return@launch
                }

                // 5. Multi-Step / Split-Screen / Universal Screen Agent Execution
                glowView?.isThinking = false
                val actionResult = withContext(Dispatchers.Main) {
                    try {
                        executor.executeDecision(decision, brain)
                    } catch (e: Exception) {
                        "Error: ${e.message ?: "failed"}"
                    }
                }

                // 6. Memory mein save kare
                try {
                    memory.saveTurn(decision.userSaid, actionResult, decision.reply)
                } catch (_: Exception) {
                }

                lastDebugStatus.value = "Suna: ${decision.userSaid} | Action: $actionResult"
                updateNotif("Max: ${decision.reply}")

                // 7. Cartesia ki nayi chulbuli awaaz mein jawab bole
                brain.speakText(decision.reply)
            } catch (e: Exception) {
                val err = "Error: ${e.message ?: "unknown"}"
                lastDebugStatus.value = err
                updateNotif(err)
            } finally {
                withContext(Dispatchers.Main) {
                    hideEdgeGlow()
                    bubble?.background = circle(0xFF1565C0.toInt())
                    updateNotif("'Hey Siri' bolo ya bubble dabao")
                    wakeEngine.resumeWakeWord()
                }
            }
        }
    }

    override fun onDestroy() {
        activeJob?.cancel()
        wakeEngine.stop()
        brain.stopSpeaking()
        hideEdgeGlow()
        val tv = bubble
        val wm = windowManager
        if (tv != null && wm != null) {
            try {
                wm.removeView(tv)
            } catch (_: Exception) {
            }
        }
        bubble = null
        running.value = false
        scope.cancel()
        super.onDestroy()
    }
}
