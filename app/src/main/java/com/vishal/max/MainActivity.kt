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
import android.widget.Toast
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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Stop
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
                    primary = Color(0xFF8B5CF6),
                    background = Color(0xFF070612),
                    surface = Color(0xFF121026)
                )
            ) {
                HeyAiCosmicApp()
            }
        }
    }
}

@Composable
fun HeyAiCosmicApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val brain = remember { MaxBrain(context) }
    val executor = remember { MaxActionExecutor(context) }
    val memoryStore = remember { MaxMemoryStore(context) }

    var screenPage by remember { mutableIntStateOf(0) } // 0 = Main Orb, 1 = Settings & History
    var isListeningManual by remember { mutableStateOf(false) }
    var isProcessing by remember { mutableStateOf(false) }
    var aiReplyText by remember {
        mutableStateOf("नमस्ते बॉस! बताइए, आज मैं आपकी क्या मदद करूँ?")
    }
    var userTranscriptText by remember {
        mutableStateOf("बोलने के लिए नीचे माइक दबाएं या 'Hey Siri' कहें")
    }
    var showKeyboardDialog by remember { mutableStateOf(false) }
    var typedCommand by remember { mutableStateOf("") }

    // Voice Toggles State (Exclusive: ek ON to doosra OFF)
    val prefs = remember {
        context.getSharedPreferences(MaxBrain.PREFS_NAME, Context.MODE_PRIVATE)
    }
    var useCartesia by remember {
        mutableStateOf(prefs.getBoolean(MaxBrain.KEY_USE_CARTESIA, true))
    }
    var useNormalCloud by remember {
        mutableStateOf(prefs.getBoolean(MaxBrain.KEY_USE_NORMAL_CLOUD, false))
    }

    var historyList by remember { mutableStateOf(memoryStore.getAllEntries()) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasMicPerm(context) && Settings.canDrawOverlays(context)) {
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
        } else if (Settings.canDrawOverlays(context)) {
            startMaxBackgroundService(context)
        }
    }

    val bgGradient = Brush.verticalGradient(
        colors = listOf(
            Color(0xFF0A071A),
            Color(0xFF140D33),
            Color(0xFF070610)
        )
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
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Top Header: "Hey AI" + "Always here to help you" + Menu (•••)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Spacer(modifier = Modifier.size(42.dp))

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Hey AI",
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Always here to help you",
                            color = Color(0xFFA7A2C6),
                            fontSize = 12.sp
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Color(0x1FFFFFFF))
                            .border(1.dp, Color(0x33FFFFFF), CircleShape)
                            .clickable {
                                historyList = memoryStore.getAllEntries()
                                screenPage = 1
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreHoriz,
                            contentDescription = "Settings",
                            tint = Color.White
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // AI Reply Translucent Glass Card
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0x1CFFFFFF))
                        .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(20.dp))
                        .padding(16.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = Color(0xFFA78BFA),
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = aiReplyText,
                        color = Color(0xFFF3F4F6),
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Center 3D Glowing Siri Orb
                Box(
                    modifier = Modifier
                        .weight(1f)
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
                        modifier = Modifier.size(270.dp)
                    )
                }

                // Listening Status + Live Transcript
                Text(
                    text = when {
                        isProcessing -> "••••  Thinking & Acting...  ••••"
                        isListeningManual -> "••••  Listening...  ••••"
                        else -> "••••  Ready  ••••"
                    },
                    color = Color(0xFFA78BFA),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = userTranscriptText,
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )

                Spacer(modifier = Modifier.height(24.dp))

                // Bottom Controls: Keyboard | Big Mic Orb Button | Cancel (X)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Keyboard Button
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(Color(0x1CFFFFFF))
                                .border(1.dp, Color(0x33FFFFFF), CircleShape)
                                .clickable { showKeyboardDialog = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Keyboard,
                                contentDescription = "Keyboard",
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("Keyboard", color = Color(0xFFA7A2C6), fontSize = 12.sp)
                    }

                    // Center Mic Button
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(78.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.radialGradient(
                                        listOf(Color(0xFF7C3AED), Color(0xFF3B1D8C))
                                    )
                                )
                                .border(2.5.dp, Color(0xFFC4B5FD), CircleShape)
                                .clickable {
                                    if (!hasMicPerm(context)) {
                                        permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                                        return@clickable
                                    }
                                    if (isListeningManual || isProcessing) return@clickable
                                    scope.launch {
                                        isListeningManual = true
                                        userTranscriptText = "बोलिए, मैं सुन रही हूँ..."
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
                                            userTranscriptText = "आवाज़ साफ़ नहीं मिली, फिर से दबाकर बोलें"
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isListeningManual) Icons.Default.Stop else Icons.Default.Mic,
                                contentDescription = "Speak",
                                tint = Color.White,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("Tap to speak", color = Color(0xFFC4B5FD), fontSize = 12.sp)
                    }

                    // Cancel / Stop Button
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(Color(0x1CFFFFFF))
                                .border(1.dp, Color(0x33FFFFFF), CircleShape)
                                .clickable {
                                    brain.stopSpeaking()
                                    MaxAccessibilityService.instance?.activeAgent?.stopFlag = true
                                    isListeningManual = false
                                    isProcessing = false
                                    userTranscriptText = "रोक दिया गया"
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Cancel",
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("Cancel", color = Color(0xFFA7A2C6), fontSize = 12.sp)
                    }
                }
            }
        } else {
            // Settings & History Page
            SettingsAndHistoryScreen(
                useCartesia = useCartesia,
                useNormalCloud = useNormalCloud,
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
                containerColor = Color(0xFF17142E),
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
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = Color(0xFFA78BFA))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showKeyboardDialog = false }) {
                        Text("Cancel", color = Color(0xFFA7A2C6))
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
    onToggleCartesia: (Boolean) -> Unit,
    onToggleNormalCloud: (Boolean) -> Unit,
    historyList: List<MemoryEntry>,
    onClearHistory: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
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

        // Toggle 1: Cartesia Voice
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x1CFFFFFF))
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Cartesia Voice (Natural Female)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text("Ise ON karne par Cartesia ki natural awaaz aayegi aur Normal Voice OFF ho jayegi", color = Color(0xFFA7A2C6), fontSize = 12.sp)
                }
                Switch(
                    checked = useCartesia,
                    onCheckedChange = onToggleCartesia,
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Color(0xFF8B5CF6))
                )
            }
        }

        // Toggle 2: Normal Cloud Voice
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x1CFFFFFF))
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
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Color(0xFF00E5FF))
                )
            }
        }

        // Permissions Card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x1CFFFFFF))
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
                        containerColor = if (batteryIgnored) Color(0xFF10B981) else Color(0xFF8B5CF6)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (batteryIgnored) "Background Battery: Unrestricted" else "3. Battery Optimization Band Karein")
                }
            }
        }

        // History Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Recent History", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                TextButton(onClick = onClearHistory) {
                    Text("Saaf Karein", color = Color(0xFFF87171))
                }
            }
        }

        items(historyList) { entry ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0x16FFFFFF))
                    .padding(12.dp)
            ) {
                Text(entry.timestamp, color = Color(0xFFA7A2C6), fontSize = 11.sp)
                Text("Boss: ${entry.userSaid}", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text("Action: ${entry.action}", color = Color(0xFF34D399), fontSize = 12.sp)
                Text("AI: ${entry.maxReply}", color = Color(0xFFE5E7EB), fontSize = 13.sp)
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
