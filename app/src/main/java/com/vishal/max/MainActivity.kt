package com.vishal.max

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Lock screen par screen ON karke app upar dikhane ke liye
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        checkMandatoryUpdate()

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF8C3DFF),
                    background = Color(0xFF0A0D1C),
                    surface = Color(0xFF14182E)
                )
            ) {
                HeyAiVoicelyApp()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        checkMandatoryUpdate()
    }

    private fun checkMandatoryUpdate() {
        lifecycleScope.launch {
            val update = ForceUpdateChecker.checkForMandatoryUpdate(this@MainActivity)
            if (update != null && !isFinishing) {
                ForceUpdateChecker.showNonCancelableUpdateDialog(this@MainActivity, update)
            }
        }
    }
}

private fun hasMicPerm(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED
}

private fun startMaxBackgroundService(context: Context) {
    if (ForceUpdateChecker.isUpdateBlocked) return
    val intent = Intent(context, MaxService::class.java)
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    } catch (_: Exception) {
    }
}

private fun stopMaxBackgroundService(context: Context) {
    val intent = Intent(context, MaxService::class.java).apply {
        action = MaxService.ACTION_STOP_SERVICE
    }
    try {
        context.startService(intent)
    } catch (_: Exception) {
    }
}

@Composable
fun HeyAiVoicelyApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val brain = remember { MaxBrain(context) }
    val executor = remember { MaxActionExecutor(context) }

    var screenPage by remember { mutableIntStateOf(0) } // 0 = Home, 1 = Settings & History
    var isListeningManual by remember { mutableStateOf(false) }
    var isProcessing by remember { mutableStateOf(false) }
    var isSpeaking by remember { mutableStateOf(false) }
    var aiReplyText by remember { mutableStateOf("Ready hoon Boss...") }

    val prefs = remember {
        context.getSharedPreferences(MaxBrain.PREFS_NAME, Context.MODE_PRIVATE)
    }
    var useCartesia by remember {
        mutableStateOf(prefs.getBoolean(MaxBrain.KEY_USE_CARTESIA, true))
    }
    var useNormalCloud by remember {
        mutableStateOf(prefs.getBoolean(MaxBrain.KEY_USE_NORMAL_CLOUD, false))
    }
    var backgroundWakeEnabled by remember {
        mutableStateOf(prefs.getBoolean(MaxBrain.KEY_BACKGROUND_WAKE, true))
    }

    val isServiceListening by MaxService.isListeningNow.collectAsState()
    val debugStatus by MaxService.lastDebugStatus.collectAsState()
    val lastUserText by MaxService.lastUserTranscript.collectAsState()
    val lastAssistantText by MaxService.lastAssistantReply.collectAsState()

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (backgroundWakeEnabled && hasMicPerm(context) && Settings.canDrawOverlays(context)) {
            startMaxBackgroundService(context)
        }
    }

    LaunchedEffect(Unit) {
        val needed = mutableListOf<String>()
        if (!hasMicPerm(context)) needed.add(Manifest.permission.RECORD_AUDIO)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CALL_PHONE)
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.READ_CONTACTS)
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECEIVE_SMS)
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.SEND_SMS)
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            permLauncher.launch(needed.toTypedArray())
        } else if (backgroundWakeEnabled && Settings.canDrawOverlays(context)) {
            startMaxBackgroundService(context)
        } else if (!backgroundWakeEnabled) {
            stopMaxBackgroundService(context)
        }
    }

    if (screenPage == 0) {
        HeyShriHomeScreen(
            isListening = isListeningManual || isServiceListening,
            isSpeaking = isSpeaking,
            isThinking = isProcessing,
            statusText = aiReplyText,
            onMicClick = {
                if (ForceUpdateChecker.isUpdateBlocked) return@HeyShriHomeScreen
                val intent = Intent(context, MaxService::class.java).apply {
                    action = MaxService.ACTION_START_LISTENING
                }
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(intent)
                    } else {
                        context.startService(intent)
                    }
                } catch (_: Exception) {
                }
            },
            onSendText = { typedText ->
                if (ForceUpdateChecker.isUpdateBlocked) return@HeyShriHomeScreen
                scope.launch {
                    isProcessing = true
                    aiReplyText = "Soch rahi hoon..."
                    try {
                        val decision = brain.thinkWithTextCommand(typedText, "$lastUserText -> $lastAssistantText")
                        aiReplyText = decision.reply
                        isSpeaking = true
                        val speakJob = launch {
                            brain.speakText(decision.reply)
                            isSpeaking = false
                        }
                        val outcome = executor.executeDecision(decision, brain)
                        if (outcome.spokenOverride != null && outcome.spokenOverride != decision.reply) {
                            speakJob.cancel()
                            brain.stopSpeaking()
                            aiReplyText = outcome.spokenOverride
                            isSpeaking = true
                            brain.speakText(outcome.spokenOverride)
                            isSpeaking = false
                        } else {
                            speakJob.join()
                        }
                    } finally {
                        isProcessing = false
                        isSpeaking = false
                    }
                }
            },
            onOpenSettings = { screenPage = 1 },
            onOpenChatHistory = { screenPage = 1 }
        )
    } else {
        SettingsAndHistoryScreen(
            useCartesia = useCartesia,
            useNormalCloud = useNormalCloud,
            backgroundWakeEnabled = backgroundWakeEnabled,
            debugStatus = debugStatus,
            lastUserText = lastUserText,
            lastAssistantText = lastAssistantText,
            onBack = { screenPage = 0 },
            onToggleWake = { enabled ->
                backgroundWakeEnabled = enabled
                prefs.edit().putBoolean(MaxBrain.KEY_BACKGROUND_WAKE, enabled).apply()
                if (enabled) startMaxBackgroundService(context) else stopMaxBackgroundService(context)
            },
            onToggleCartesia = { enabled ->
                useCartesia = enabled
                if (enabled) useNormalCloud = false
                prefs.edit()
                    .putBoolean(MaxBrain.KEY_USE_CARTESIA, useCartesia)
                    .putBoolean(MaxBrain.KEY_USE_NORMAL_CLOUD, useNormalCloud)
                    .apply()
            },
            onToggleNormal = { enabled ->
                useNormalCloud = enabled
                if (enabled) useCartesia = false
                prefs.edit()
                    .putBoolean(MaxBrain.KEY_USE_NORMAL_CLOUD, useNormalCloud)
                    .putBoolean(MaxBrain.KEY_USE_CARTESIA, useCartesia)
                    .apply()
            },
            onOpenAccessibility = {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            onOpenOverlay = {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                )
            },
            onOpenWriteSettings = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                }
            }
        )
    }
}

@Composable
private fun SettingsAndHistoryScreen(
    useCartesia: Boolean,
    useNormalCloud: Boolean,
    backgroundWakeEnabled: Boolean,
    debugStatus: String,
    lastUserText: String,
    lastAssistantText: String,
    onBack: () -> Unit,
    onToggleWake: (Boolean) -> Unit,
    onToggleCartesia: (Boolean) -> Unit,
    onToggleNormal: (Boolean) -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenWriteSettings: () -> Unit
) {
    val bgBrush = Brush.verticalGradient(
        colors = listOf(Color(0xFF0A0D1C), Color(0xFF101630), Color(0xFF0B0E1D))
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(18.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = Icons.Default.ArrowBack,
                contentDescription = "Back",
                tint = Color.White,
                modifier = Modifier
                    .size(28.dp)
                    .clickable { onBack() }
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = "Settings & Voice Controls",
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.height(18.dp))

        ToggleSettingCard(
            title = "Background 'Hey Max' Listener",
            subtitle = "Ise OFF karne par app background mein mic nahi sunega aur battery bachegi",
            checked = backgroundWakeEnabled,
            onCheckedChange = onToggleWake
        )

        Spacer(modifier = Modifier.height(12.dp))

        ToggleSettingCard(
            title = "Cartesia Voice (Natural Female)",
            subtitle = "Ise ON karne par Cartesia ki natural awaaz aayegi aur Normal Voice OFF ho jayegi\nStatus: $debugStatus",
            checked = useCartesia,
            onCheckedChange = onToggleCartesia
        )

        Spacer(modifier = Modifier.height(12.dp))

        ToggleSettingCard(
            title = "Normal Cloud Voice (Free Hindi)",
            subtitle = "Ise ON karne par free cloud voice aayegi aur Cartesia Voice OFF ho jayegi",
            checked = useNormalCloud,
            onCheckedChange = onToggleNormal
        )

        Spacer(modifier = Modifier.height(18.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color.White.copy(alpha = 0.06f))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                .padding(16.dp)
        ) {
            Text(
                text = "System Permissions",
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(12.dp))
            PermissionActionButton("Accessibility Settings", onOpenAccessibility)
            Spacer(modifier = Modifier.height(8.dp))
            PermissionActionButton("Overlay Permission", onOpenOverlay)
            Spacer(modifier = Modifier.height(8.dp))
            PermissionActionButton("Brightness (Modify System Settings)", onOpenWriteSettings)
        }

        Spacer(modifier = Modifier.height(18.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color.White.copy(alpha = 0.06f))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                .padding(16.dp)
        ) {
            Text(
                text = "Recent Chat",
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (lastUserText.isBlank()) "Abhi koi baat nahi hui hai Boss." else "Boss: $lastUserText",
                color = Color(0xFF42E8FF),
                fontSize = 13.sp
            )
            if (lastAssistantText.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Max: $lastAssistantText",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 13.sp
                )
            }
        }
    }
}

@Composable
private fun ToggleSettingCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = subtitle, color = Color.White.copy(alpha = 0.68f), fontSize = 12.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Color(0xFF8C3DFF)
            )
        )
    }
}

@Composable
private fun PermissionActionButton(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00B87C))
    ) {
        Text(text = label, color = Color.White, fontWeight = FontWeight.SemiBold)
    }
}
