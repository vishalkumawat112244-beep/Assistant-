package com.vishal.max

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun HeyShriHomeScreen(
    isListening: Boolean,
    isSpeaking: Boolean,
    isThinking: Boolean,
    statusText: String,
    onMicClick: () -> Unit,
    onSendText: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenChatHistory: () -> Unit
) {
    val context = LocalContext.current
    var inputText by remember { mutableStateOf("") }
    var mouthOpenFrame by remember { mutableStateOf(false) }

    // 2-Frame Lip-Sync toggle while speaking
    LaunchedEffect(isSpeaking) {
        if (isSpeaking) {
            while (true) {
                mouthOpenFrame = !mouthOpenFrame
                delay(145L)
            }
        } else {
            mouthOpenFrame = false
        }
    }

    val batteryPct = remember { getBatteryPercentage(context) }
    val greetingTitle = remember {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        when {
            hour < 12 -> "Good morning,"
            hour < 17 -> "Good afternoon,"
            else -> "Good evening,"
        }
    }
    val dayNum = remember { SimpleDateFormat("d", Locale.ENGLISH).format(Date()) }
    val dayMonth = remember { SimpleDateFormat("EEE, MMM", Locale.ENGLISH).format(Date()) }

    val liveSubStatus = when {
        isListening -> "Sun rahi hoon..."
        isSpeaking -> "Bol rahi hoon..."
        isThinking -> "Soch rahi hoon..."
        else -> statusText.ifBlank { "Ready hoon Boss..." }
    }

    // Smooth Breathing / Floating & Neon Ring Animations
    val infinite = rememberInfiniteTransition(label = "shri_anim")
    val floatOffsetY by infinite.animateFloat(
        initialValue = -5f,
        targetValue = 7f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isSpeaking || isListening) 1100 else 2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "float_y"
    )
    val ringRotation by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isSpeaking || isListening) 3200 else 9000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ring_rot"
    )
    val orbPulse by infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = if (isListening || isSpeaking) 1.14f else 1.04f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isListening || isSpeaking) 550 else 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_pulse"
    )

    val bgBrush = Brush.verticalGradient(
        colors = listOf(
            Color(0xFF0A0D1C),
            Color(0xFF101630),
            Color(0xFF0B0E1D)
        )
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
            .statusBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(10.dp))

            // 1. TOP BAR
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GlassCircleButton(icon = Icons.Default.Menu, onClick = onOpenSettings)
                    Spacer(modifier = Modifier.width(12.dp))
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFF00E5FF), Color(0xFF9C4DFF), Color(0xFFFF4DA6))
                                )
                            )
                            .border(1.dp, Color.White.copy(alpha = 0.4f), CircleShape)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Hey Shri",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                GlassCircleButton(icon = Icons.Default.Notifications, onClick = onOpenChatHistory)
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 2. GREETING ("Boss") + BATTERY ENERGY BADGE
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column {
                    Text(
                        text = greetingTitle,
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Boss",
                        color = Color.White,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = liveSubStatus,
                        color = Color(0xFF42E8FF),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                // Energy / Battery Card
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(
                            1.dp,
                            Brush.linearGradient(
                                listOf(Color(0xFF6B8BFF).copy(alpha = 0.5f), Color.White.copy(alpha = 0.1f))
                            ),
                            RoundedCornerShape(18.dp)
                        )
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "⚡", fontSize = 18.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "$batteryPct%",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Energy",
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 11.sp
                        )
                    }
                }
            }

            // 3. CENTER ANIMATED CHARACTER + GLOW RINGS (No Gaane/Padhai/Journal chips!)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                // Soft background glow
                Box(
                    modifier = Modifier
                        .size(260.dp)
                        .scale(orbPulse)
                        .blur(55.dp)
                        .background(
                            Brush.radialGradient(
                                listOf(
                                    Color(0xFF7B2FFF).copy(alpha = 0.45f),
                                    Color(0xFF00D4FF).copy(alpha = 0.25f),
                                    Color.Transparent
                                )
                            ),
                            CircleShape
                        )
                )

                // Rotating Neon Purple/Blue Orbit Rings
                Canvas(
                    modifier = Modifier
                        .size(290.dp)
                        .rotate(ringRotation)
                        .alpha(if (isListening || isSpeaking) 0.95f else 0.65f)
                ) {
                    drawCircle(
                        brush = Brush.sweepGradient(
                            listOf(
                                Color(0xFF00E5FF),
                                Color.Transparent,
                                Color(0xFFB44CFF),
                                Color.Transparent,
                                Color(0xFF00E5FF)
                            )
                        ),
                        radius = size.minDimension * 0.46f,
                        style = Stroke(width = 4.dp.toPx())
                    )
                    drawCircle(
                        color = Color(0xFF8C52FF).copy(alpha = 0.35f),
                        radius = size.minDimension * 0.38f,
                        style = Stroke(width = 2.dp.toPx())
                    )
                    drawCircle(
                        color = Color(0xFFFFD166),
                        radius = 4.dp.toPx(),
                        center = Offset(size.width * 0.85f, size.height * 0.22f)
                    )
                    drawCircle(
                        color = Color(0xFF42E8FF),
                        radius = 3.dp.toPx(),
                        center = Offset(size.width * 0.14f, size.height * 0.75f)
                    )
                }

                // 2-Frame Lip-Sync + Floating Breathing Character Image
                val idleRes = context.resources.getIdentifier("shri_idle", "drawable", context.packageName)
                val talkRes = context.resources.getIdentifier("shri_talk", "drawable", context.packageName)
                val activeRes = when {
                    isSpeaking && mouthOpenFrame && talkRes != 0 -> talkRes
                    idleRes != 0 -> idleRes
                    else -> 0
                }

                if (activeRes != 0) {
                    Image(
                        painter = painterResource(id = activeRes),
                        contentDescription = "Hey Shri Character",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize(0.96f)
                            .offset(y = floatOffsetY.dp)
                            .scale(if (isSpeaking && mouthOpenFrame) 1.02f else 1.0f)
                    )
                } else {
                    // Fallback glowing orb if PNGs aren't uploaded yet
                    Box(
                        modifier = Modifier
                            .size(190.dp)
                            .offset(y = floatOffsetY.dp)
                            .scale(orbPulse)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    listOf(Color(0xFFFFA3E0), Color(0xFF8C3DFF), Color(0xFF191038))
                                )
                            )
                            .border(2.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                    )
                }
            }

            // 4. THREE SMART CARDS (Mausam, Aaj, Mood)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SmartGlassCard(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.WbSunny,
                    label = "Mausam",
                    bigText = "23°",
                    subText = "Clear"
                )
                SmartGlassCard(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.DateRange,
                    label = "Aaj",
                    bigText = dayNum,
                    subText = dayMonth
                )
                SmartGlassCard(
                    modifier = Modifier.weight(1f),
                    icon = Icons.Default.Favorite,
                    label = "Mood",
                    bigText = "Pyaar...",
                    subText = "Sab badhiya"
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // 5. CHAT INPUT BAR ("Shri se kuch bhi poochho...")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(26.dp))
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Mic,
                    contentDescription = "Voice",
                    tint = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier
                        .size(22.dp)
                        .clickable { onMicClick() }
                )
                Spacer(modifier = Modifier.width(10.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (inputText.isEmpty()) {
                        Text(
                            text = "Shri se kuch bhi poochho...",
                            color = Color.White.copy(alpha = 0.5f),
                            fontSize = 14.sp
                        )
                    }
                    BasicTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                        cursorBrush = SolidColor(Color(0xFF42E8FF)),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF00D4FF), Color(0xFF8C3DFF))
                            )
                        )
                        .clickable {
                            if (inputText.isNotBlank()) {
                                val msg = inputText.trim()
                                inputText = ""
                                onSendText(msg)
                            } else {
                                onMicClick()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Send,
                        contentDescription = "Send",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 6. BOTTOM NAVIGATION BAR WITH GLOWING CENTER ORB
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(74.dp),
                contentAlignment = Alignment.BottomCenter
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp)
                        .clip(RoundedCornerShape(28.dp))
                        .background(Color(0xFF14182E).copy(alpha = 0.92f))
                        .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(28.dp))
                        .padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BottomNavItem(Icons.Default.Home, "Home", true) {}
                    BottomNavItem(Icons.Default.QrCodeScanner, "Scan", false) { onSendText("screen padho") }
                    Spacer(modifier = Modifier.width(64.dp))
                    BottomNavItem(Icons.Default.Psychology, "Yaadein", false) { onOpenChatHistory() }
                    BottomNavItem(Icons.Default.ChatBubbleOutline, "Chat", false) { onOpenChatHistory() }
                }

                // Glowing Center Voice Orb
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .size(66.dp)
                        .scale(orbPulse)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                listOf(
                                    Color.White,
                                    Color(0xFF00E5FF),
                                    Color(0xFFB44CFF),
                                    Color(0xFFFF4DA6)
                                )
                            )
                        )
                        .border(2.dp, Color.White.copy(alpha = 0.6f), CircleShape)
                        .clickable { onMicClick() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = "Speak",
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

@Composable
private fun GlassCircleButton(icon: ImageVector, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.08f))
            .border(1.dp, Color.White.copy(alpha = 0.15f), CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun SmartGlassCard(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    label: String,
    bigText: String,
    subText: String
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.size(13.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(text = label, color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = bigText,
            color = Color.White,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = subText,
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 11.sp
        )
    }
}

@Composable
private fun BottomNavItem(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val tint = if (selected) Color(0xFF42E8FF) else Color.White.copy(alpha = 0.55f)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable { onClick() }
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
        Text(text = label, color = tint, fontSize = 10.sp)
    }
}

private fun getBatteryPercentage(context: Context): Int {
    return try {
        val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = status?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = status?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (level >= 0 && scale > 0) (level * 100 / scale) else 85
    } catch (_: Exception) {
        85
    }
}
