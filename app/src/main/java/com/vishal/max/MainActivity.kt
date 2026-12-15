package com.vishal.max

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFA855F7),
                    background = Color(0xFF06040D),
                    surface = Color(0xFF120D24)
                )
            ) {
                HeyAiVoicelyApp()
            }
        }
    }
}

@Composable
fun HeyAiVoicelyApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val brain = remember { MaxBrain(context) }
    val executor = remember { MaxActionExecutor(context) }
    val memoryStore = remember { MaxMemoryStore(context) }

    var screenPage by remember { mutableIntStateOf(0) } // 0 = Main Orb, 1 = Settings & History
    var isListeningManual by remember { mutableStateOf(false) }
    var isProcessing by remember { mutableStateOf(false) }
    var hasConversation by remember { mutableStateOf(false) }
    var aiReplyText by remember {
        mutableStateOf("नमस्ते बॉस! बताइए, आज मैं आपकी क्या मदद करूँ?")
    }
    var userTranscriptText by remember {
        mutableStateOf("")
    }
    var showKeyboardDialog by remember { mutableStateOf(false) }
    var typedCommand by remember { mutableStateOf("") }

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

    var historyList by remember { mutableStateOf(memoryStore.getAllEntries()) }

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

    val bgGradient = Brush.radialGradient(
        colors = listOf(
            Color(0xFF1F113B),
            Color(0xFF0A0614),
            Color(0xFF040308)
        ),
        radius = 1200f
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgGradient)
            .statusBarsPadding()
    ) {
        if (screenPage == 0) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Voicely / Aura Top Pill Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    // Quick Background Wake Pill Indicator
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0x18FFFFFF))
                            .border(1.dp, Color(0x28FFFFFF), CircleShape)
                            .clickable {
                                backgroundWakeEnabled = !backgroundWakeEnabled
                                prefs.edit().putBoolean(MaxBrain.KEY_BACKGROUND_WAKE, backgroundWakeEnabled).apply()
                                if (backgroundWakeEnabled) {
                                    startMaxBackgroundService(context)
                                } else {
                                    stopMaxBackgroundService(context)
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (backgroundWakeEnabled) Color(0xFF34D399) else Color(0xFF6B7280))
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (backgroundWakeEnabled) "Hey Siri ON" else "Hey Siri OFF",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    // Center Pill Title: "Hey AI"
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0x1CFFFFFF))
                            .border(1.dp, Color(0x2EFFFFFF), CircleShape)
                            .padding(horizontal = 18.dp, vertical = 8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (isProcessing) "Hey AI is Running" else "Hey AI",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0x33A855F7))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = if (useCartesia) "CARTESIA" else "CLOUD",
                                    color = Color(0xFFD8B4FE),
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    // Right Settings / History Button
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color(0x18FFFFFF))
                            .border(1.dp, Color(0x28FFFFFF), CircleShape)
                            .clickable {
                                historyList = memoryStore.getAllEntries()
                                screenPage = 1
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Settings",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Center Glossy 3D Cosmic Orb
                Box(
                    modifier = Modifier
                        .weight(if (hasConversation) 0.45f else 0.62f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    val orbMode = when {
                        isProcessing -> 2
                        isListeningManual -> 1
                        else -> 0
                    }
                    AndroidView(
                        factory = { ctx -> NeonOrbView(ctx) },
                        update = { view ->
                            view.stateMode = orbMode
                            view.invalidate()
                        },
                        modifier = Modifier.size(if (hasConversation) 195.dp else 255.dp)
                    )
                }

                if (!hasConversation) {
                    Text(
                        text = "How Can I Help\nYou Today ?",
                        color = Color.White,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        lineHeight = 34.sp
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = if (isListeningManual) "Listening..." else "Say Something",
                        color = Color(0xFF9CA3AF),
                        fontSize = 13.sp
                    )
                } else {
                    // Voicely Style Chat Conversation Area ("You" + "Hey AI" Glass Card)
                    Column(
                        modifier = Modifier
                            .weight(0.55f)
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (userTranscriptText.isNotBlank()) {
                            Text("You", color = Color(0xFF9CA3AF), fontSize = 12.sp)
                            Text(
                                text = userTranscriptText,
                                color = Color.White,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2
                            )
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color(0x16FFFFFF))
                                .border(1.dp, Color(0x26FFFFFF), RoundedCornerShape(20.dp))
                                .padding(16.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Star,
                                    contentDescription = null,
                                    tint = Color(0xFFC084FC),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Hey AI", color = Color(0xFFD8B4FE), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = aiReplyText,
                                color = Color(0xFFF3F4F6),
                                fontSize = 15.sp,
                                lineHeight = 22.sp
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // Bottom Controls: Keyboard | Glowing Mic | Cancel
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(Color(0x16FFFFFF))
                            .border(1.dp, Color(0x28FFFFFF), CircleShape)
                            .clickable { showKeyboardDialog = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "Keyboard",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    listOf(Color(0xFFA855F7), Color(0xFF4C1D95))
                                )
                            )
                            .border(2.5.dp, Color(0xFFE9D5FF), CircleShape)
                            .clickable {
                                if (!hasMicPerm(context)) {
                                    permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                                    return@clickable
                                }
                                if (isListeningManual || isProcessing) return@clickable
                                scope.launch {
                                    isListeningManual = true
                                    hasConversation = true
                                    userTranscriptText = "Listening..."
                                    val wav = withContext(Dispatchers.IO) {
                                        recordSingleUtteranceWav()
                                    }
                                    isListeningManual = false
                                    if (wav != null) {
                                        isProcessing = true
                                        val decision = brain.thinkWithGroqAudio(
                                            wav,
                                            memoryStore.buildRecentContext()
                                        )
                                        if (decision.userSaid.isNotBlank()) {
                                            userTranscriptText = decision.userSaid
                                        }
                                        if (decision.action != "silent") {
                                            aiReplyText = decision.reply
                                            val outcome = executor.executeDecision(decision, brain)
                                            val finalReply = outcome.spokenOverride ?: decision.reply
                                            aiReplyText = finalReply
                                            memoryStore.saveEntry(decision.userSaid, outcome.actionLog, finalReply)
                                            brain.speakText(finalReply)
                                        }
                                        isProcessing = false
                                    } else {
                                        userTranscriptText = "आवाज़ साफ़ नहीं मिली, फिर से दबाएं"
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (isListeningManual || isProcessing) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(
                                    modifier = Modifier
                                        .width(5.dp)
                                        .height(20.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(Color.White)
                                )
                                Box(
                                    modifier = Modifier
                                        .width(5.dp)
                                        .height(20.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(Color.White)
                                )
                            }
                        } else {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "Speak",
                                tint = Color.White,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(Color(0x16FFFFFF))
                            .border(1.dp, Color(0x28FFFFFF), CircleShape)
                            .clickable {
                                brain.stopSpeaking()
                                MaxAccessibilityService.instance?.activeAgent?.stopFlag = true
                                isListeningManual = false
                                isProcessing = false
                                hasConversation = false
                                userTranscriptText = ""
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Cancel",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        } else {
            SettingsAndHistoryScreen(
                useCartesia = useCartesia,
                useNormalCloud = useNormalCloud,
                backgroundWakeEnabled = backgroundWakeEnabled,
                onToggleCartesia = { checked ->
                    useCartesia = checked
                    if (checked) useNormalCloud = false
                    prefs.edit()
                        .putBoolean(MaxBrain.KEY_USE_CARTESIA, useCartesia)
                        .putBoolean(MaxBrain.KEY_USE_NORMAL_CLOUD, useNormalCloud)
                        .apply()
                },
                onToggleNormalCloud = { checked ->
                    useNormalCloud = checked
                    if (checked) useCartesia = false
                    prefs.edit()
                        .putBoolean(MaxBrain.KEY_USE_CARTESIA, useCartesia)
                        .putBoolean(MaxBrain.KEY_USE_NORMAL_CLOUD, useNormalCloud)
                        .apply()
                },
                onToggleBackgroundWake = { checked ->
                    backgroundWakeEnabled = checked
                    prefs.edit().putBoolean(MaxBrain.KEY_BACKGROUND_WAKE, checked).apply()
                    if (checked) {
                        startMaxBackgroundService(context)
                    } else {
                        stopMaxBackgroundService(context)
                    }
                },
                historyList = historyList,
                onClearHistory = {
                    memoryStore.clearAll()
                    historyList = emptyList()
                },
                onBack = { screenPage = 0 }
            )
        }

        if (showKeyboardDialog) {
            AlertDialog(
                onDismissRequest = { showKeyboardDialog = false },
                containerColor = Color(0xFF150F29),
                title = { Text("Command likhein", color = Color.White) },
                text = {
                    OutlinedTextField(
                        value = typedCommand,
                        onValueChange = { typedCommand = it },
                        placeholder = { Text("Jaise: Play Store se Insta Lite download karo", color = Color.Gray) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                confirmButton = {
                    IconButton(onClick = {
                        val cmd = typedCommand.trim()
                        typedCommand = ""
                        showKeyboardDialog = false
                        if (cmd.isNotEmpty()) {
                            scope.launch {
                                hasConversation = true
                                userTranscriptText = cmd
                                isProcessing = true
                                val decision = brain.thinkWithTextCommand(cmd, memoryStore.buildRecentContext())
                                aiReplyText = decision.reply
                                val outcome = executor.executeDecision(decision, brain)
                                val finalReply = outcome.spokenOverride ?: decision.reply
                                aiReplyText = finalReply
                                memoryStore.saveEntry(cmd, outcome.actionLog, finalReply)
                                brain.speakText(finalReply)
                                isProcessing = false
                            }
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = Color(0xFFC084FC))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showKeyboardDialog = false }) {
                        Text("Cancel", color = Color(0xFF9CA3AF))
                    }
                }
            )
        }
    }
}

@Composable
fun SettingsAndHistoryScreen(
    useCartesia: Boolean,
    useNormalCloud: Boolean,
    backgroundWakeEnabled: Boolean,
    onToggleCartesia: (Boolean) -> Unit,
    onToggleNormalCloud: (Boolean) -> Unit,
    onToggleBackgroundWake: (Boolean) -> Unit,
    historyList: List<MemoryEntry>,
    onClearHistory: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val debugStatus by MaxService.lastDebugStatus.collectAsState()
    var accEnabled by remember { mutableStateOf(isAccessibilityServiceEnabled(context)) }
    var overlayEnabled by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var batteryIgnored by remember { mutableStateOf(isBatteryOptimizationIgnored(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                accEnabled = isAccessibilityServiceEnabled(context)
                overlayEnabled = Settings.canDrawOverlays(context)
                batteryIgnored = isBatteryOptimizationIgnored(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Text("Settings & Voice Controls", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Toggle 1: Background "Hey Siri" Wake Word Listener
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x18FFFFFF))
                    .border(1.dp, Color(0x24FFFFFF), RoundedCornerShape(16.dp))
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Background 'Hey Siri' Listener", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text("Ise OFF karne par app background mein mic nahi sunega aur battery bachegi", color = Color(0xFFA7A2C6), fontSize = 12.sp)
                }
                Switch(
                    checked = backgroundWakeEnabled,
                    onCheckedChange = onToggleBackgroundWake,
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Color(0xFF10B981))
                )
            }
        }

        // Toggle 2: Cartesia Voice
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x18FFFFFF))
                    .border(1.dp, Color(0x24FFFFFF), RoundedCornerShape(16.dp))
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Cartesia Voice (Natural Female)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text("Ise ON karne par Cartesia ki natural awaaz aayegi aur Normal Voice OFF ho jayegi", color = Color(0xFFA7A2C6), fontSize = 12.sp)
                    Text("Status: $debugStatus", color = Color(0xFFD8B4FE), fontSize = 11.sp)
                }
                Switch(
                    checked = useCartesia,
                    onCheckedChange = onToggleCartesia,
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Color(0xFFA855F7))
                )
            }
        }

        // Toggle 3: Normal Cloud Voice
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x18FFFFFF))
                    .border(1.dp, Color(0x24FFFFFF), RoundedCornerShape(16.dp))
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Normal Cloud Voice (Free Hindi)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text("Ise ON karne par free cloud voice aayegi aur Cartesia Voice OFF ho jayegi", color = Color(0xFFA7A2C6), fontSize = 12.sp)
                }
                Switch(
                    checked = useNormalCloud,
                    onCheckedChange = onToggleNormalCloud,
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Color(0xFF38BDF8))
                )
            }
        }

        // Permissions Card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x18FFFFFF))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("System Permissions", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Button(
                    onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (accEnabled) Color(0xFF10B981) else Color(0xFFEF4444)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (accEnabled) "Accessibility: ON" else "1. Accessibility Permission ON Karein")
                }
                Button(
                    onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (overlayEnabled) Color(0xFF10B981) else Color(0xFFEF4444)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (overlayEnabled) "Overlay: ON" else "2. Display Over Apps ON Karein")
                }
                Button(
                    onClick = {
                        try {
                            context.startActivity(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                            )
                        } catch (_: Exception) {
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (batteryIgnored) Color(0xFF10B981) else Color(0xFFA855F7)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (batteryIgnored) "Background Battery: Unrestricted" else "3. Battery Optimization Band Karein")
                }
            }
        }

        // Chat History
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Chat History", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                TextButton(onClick = onClearHistory) {
                    Text("Saaf Karein", color = Color(0xFFF87171))
                }
            }
        }

        items(historyList) { entry ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x14FFFFFF))
                    .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(16.dp))
                    .padding(14.dp)
            ) {
                Text(entry.timestamp, color = Color(0xFF9CA3AF), fontSize = 11.sp)
                Spacer(modifier = Modifier.height(4.dp))
                Text("Boss: ${entry.userSaid}", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text("Action: ${entry.action}", color = Color(0xFF34D399), fontSize = 12.sp)
                Text("Hey AI: ${entry.maxReply}", color = Color(0xFFE5E7EB), fontSize = 13.sp)
            }
        }
    }
}

private fun hasMicPerm(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun isAccessibilityServiceEnabled(context: Context): Boolean {
    val expected = "${context.packageName}/${MaxAccessibilityService::class.java.canonicalName}"
    val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        ?: return false
    val splitter = TextUtils.SimpleStringSplitter(':')
    splitter.setString(enabled)
    while (splitter.hasNext()) {
        if (splitter.next().equals(expected, ignoreCase = true)) return true
    }
    return false
}

private fun isBatteryOptimizationIgnored(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

private fun startMaxBackgroundService(context: Context) {
    try {
        val intent = Intent(context, MaxService::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    } catch (_: Exception) {
    }
}

private fun stopMaxBackgroundService(context: Context) {
    try {
        context.stopService(Intent(context, MaxService::class.java))
    } catch (_: Exception) {
    }
}
