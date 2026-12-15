package com.vishal.max

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

data class ExecutionOutcome(
    val actionLog: String,
    val spokenOverride: String? = null
)

class MaxActionExecutor(private val context: Context) {

    suspend fun executeDecision(decision: BrainDecision, brain: MaxBrain): ExecutionOutcome {
        val baseSteps = if (decision.steps.isNotEmpty()) {
            decision.steps.toMutableList()
        } else {
            mutableListOf(BrainStep(decision.action, decision.target, decision.extra))
        }

        val logs = mutableListOf<String>()
        var spokenOverride: String? = null

        for ((idx, step) in baseSteps.withIndex()) {
            if (step.action == "chat" || step.action == "silent") continue
            val out = executeSingleStep(step, brain)
            logs.add(out.actionLog)
            if (!out.spokenOverride.isNullOrBlank()) {
                spokenOverride = out.spokenOverride
            }
            if (idx < baseSteps.size - 1) {
                val waitMs = if (step.action == "open_app") 1550L else 650L
                delay(waitMs)
            }
        }

        val combinedLog = if (logs.isEmpty()) "chat" else logs.joinToString(" -> ")
        return ExecutionOutcome(combinedLog, spokenOverride)
    }

    private suspend fun executeSingleStep(step: BrainStep, brain: MaxBrain): ExecutionOutcome {
        val acc = MaxAccessibilityService.instance

        return when (step.action) {
            "open_app" -> {
                val opened = openInstalledApp(step.target)
                if (opened) {
                    ExecutionOutcome("${step.target} khola")
                } else {
                    ExecutionOutcome("${step.target} nahi mila")
                }
            }

            "screen_agent" -> {
                if (acc == null) {
                    return ExecutionOutcome("Accessibility band hai")
                }
                val res = withContext(Dispatchers.IO) {
                    acc.executeSingle(step.target, brain, 18)
                }
                val spoken = if (res.success && res.message.length > 12) res.message else null
                ExecutionOutcome(res.message, spoken)
            }

            "ringer_mode" -> {
                try {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    val mode = if (step.target.lowercase() == "vibrate") {
                        AudioManager.RINGER_MODE_VIBRATE
                    } else {
                        AudioManager.RINGER_MODE_NORMAL
                    }
                    am.ringerMode = mode
                    ExecutionOutcome("Ringer: ${step.target}")
                } catch (_: Exception) {
                    ExecutionOutcome("Ringer mode blocked")
                }
            }

            "battery_saver" -> {
                val wantOn = step.target.lowercase().trim() != "off"
                try {
                    context.startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                    if (acc != null) {
                        delay(950L)
                        withContext(Dispatchers.Main) { acc.toggleFirstSwitchOnScreen(wantOn) }
                        delay(350L)
                        acc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    }
                    ExecutionOutcome("Battery Saver ${if (wantOn) "ON" else "OFF"}")
                } catch (_: Exception) {
                    ExecutionOutcome("Battery Saver failed")
                }
            }

            "youtube_play" -> {
                val q = step.target.trim()
                val ytIntent = Intent(Intent.ACTION_SEARCH).apply {
                    setPackage("com.google.android.youtube")
                    putExtra("query", q)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(ytIntent)
                    if (acc != null) {
                        delay(1800L)
                        val res = withContext(Dispatchers.IO) {
                            acc.executeSingle("Tap on the first video result to play '$q'", brain, 6)
                        }
                        ExecutionOutcome("YouTube: ${res.message}")
                    } else {
                        ExecutionOutcome("YouTube search: $q")
                    }
                } catch (_: Exception) {
                    val webYt = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(q)}")
                    ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    context.startActivity(webYt)
                    ExecutionOutcome("YouTube web: $q")
                }
            }

            "playstore_install" -> {
                val appQuery = step.target.trim()
                val marketIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("market://search?q=${Uri.encode(appQuery)}&c=apps")
                ).apply {
                    setPackage("com.android.vending")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(marketIntent)
                    if (acc != null) {
                        delay(1700L)
                        val res = withContext(Dispatchers.IO) {
                            acc.executeSingle("Open '$appQuery' app and tap Install button", brain, 8)
                        }
                        ExecutionOutcome("Play Store: ${res.message}")
                    } else {
                        ExecutionOutcome("Play Store search: $appQuery")
                    }
                } catch (_: Exception) {
                    openInstalledApp("Play Store")
                    ExecutionOutcome("Play Store khola")
                }
            }

            "quick_setting" -> {
                val settingName = step.target.trim()
                val wantOn = step.extra.lowercase().trim() != "off"
                if (acc == null) {
                    return ExecutionOutcome("Accessibility band hai")
                }
                val lowerSet = settingName.lowercase()
                when {
                    lowerSet.contains("bluetooth") -> {
                        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                        delay(900L)
                        withContext(Dispatchers.Main) { acc.toggleFirstSwitchOnScreen(wantOn) }
                        delay(350L)
                        acc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                        ExecutionOutcome("Bluetooth ${if (wantOn) "ON" else "OFF"}")
                    }
                    lowerSet.contains("wi-fi") || lowerSet.contains("wifi") -> {
                        context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                        delay(900L)
                        withContext(Dispatchers.Main) { acc.toggleFirstSwitchOnScreen(wantOn) }
                        delay(350L)
                        acc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                        ExecutionOutcome("Wi-Fi ${if (wantOn) "ON" else "OFF"}")
                    }
                    lowerSet.contains("dark") -> {
                        context.startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                        delay(950L)
                        val res = withContext(Dispatchers.IO) {
                            acc.executeSingle(
                                "Turn Dark theme / Dark mode ${if (wantOn) "ON" else "OFF"}",
                                brain,
                                5
                            )
                        }
                        delay(350L)
                        acc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                        ExecutionOutcome("Dark Mode -> ${res.message}")
                    }
                    lowerSet.contains("flight") || lowerSet.contains("airplane") || lowerSet.contains("aeroplane") -> {
                        context.startActivity(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                        delay(1000L)
                        withContext(Dispatchers.Main) { acc.toggleFirstSwitchOnScreen(wantOn) }
                        ExecutionOutcome("Flight Mode ${if (wantOn) "ON" else "OFF"}")
                    }
                    else -> {
                        val res = withContext(Dispatchers.IO) {
                            acc.executeSingle(
                                "Open Quick Settings (or Settings) and turn '$settingName' ${if (wantOn) "ON" else "OFF"}",
                                brain,
                                8
                            )
                        }
                        ExecutionOutcome("$settingName -> ${res.message}")
                    }
                }
            }

            "call" -> {
                val number = resolvePhoneNumberFuzzy(step.target) ?: step.target.filter { it.isDigit() || it == '+' }
                if (number.isNotBlank()) {
                    try {
                        val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$number")).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(callIntent)
                        ExecutionOutcome("Calling ${step.target} ($number)")
                    } catch (_: Exception) {
                        val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(dialIntent)
                        ExecutionOutcome("Dialing ${step.target} ($number)")
                    }
                } else {
                    ExecutionOutcome("Contact nahi mila: ${step.target}", "${step.target} का नंबर कॉन्टैक्ट्स में नहीं मिला बॉस।")
                }
            }

            "whatsapp" -> {
                val number = resolvePhoneNumberFuzzy(step.target)?.replace("+", "")?.replace(" ", "")
                val msg = step.extra
                if (!number.isNullOrBlank()) {
                    val waIntent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://api.whatsapp.com/send?phone=$number&text=${Uri.encode(msg)}")
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(waIntent)
                    if (acc != null && msg.isNotBlank()) {
                        delay(1500L)
                        withContext(Dispatchers.IO) {
                            acc.executeSingle("Tap Send button in WhatsApp", brain, 5)
                        }
                    }
                    ExecutionOutcome("WhatsApp sent: ${step.target}")
                } else if (acc != null) {
                    openInstalledApp("WhatsApp")
                    delay(1600L)
                    val res = withContext(Dispatchers.IO) {
                        acc.executeSingle(
                            "In WhatsApp, search '${step.target}', open chat, type '${step.extra}', and tap Send",
                            brain,
                            12
                        )
                    }
                    ExecutionOutcome("whatsapp_agent: ${res.message}")
                } else {
                    ExecutionOutcome("WhatsApp contact nahi mila")
                }
            }

            "whatsapp_location" -> {
                val number = resolvePhoneNumberFuzzy(step.target)?.replace("+", "")?.replace(" ", "")
                if (!number.isNullOrBlank()) {
                    val waIntent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://api.whatsapp.com/send?phone=$number")
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(waIntent)
                } else {
                    openInstalledApp("WhatsApp")
                }
                if (acc != null) {
                    delay(1600L)
                    val goal = if (!number.isNullOrBlank()) {
                        "In this WhatsApp chat, tap the Attach/Paperclip icon, tap Location, and tap 'Send your current location'"
                    } else {
                        "In WhatsApp, search '${step.target}', open chat, tap Attach/Paperclip icon, tap Location, and tap 'Send your current location'"
                    }
                    val res = withContext(Dispatchers.IO) {
                        acc.executeSingle(goal, brain, 12)
                    }
                    ExecutionOutcome("WhatsApp Location: ${res.message}")
                } else {
                    ExecutionOutcome("Accessibility band hai")
                }
            }

            "read_screen" -> {
                if (acc == null) {
                    ExecutionOutcome("Accessibility band hai", "बॉस, पहले सेटिंग्स से एक्सेसिबिलिटी परमिशन ऑन कर दीजिए ना।")
                } else {
                    val rawText = acc.readVisibleScreenText()
                    if (rawText.isBlank()) {
                        ExecutionOutcome("screen_empty", "अभी स्क्रीन पर कोई टेक्स्ट नहीं दिख रहा है बॉस।")
                    } else {
                        val summary = withContext(Dispatchers.IO) {
                            brain.summarizeScreenTextInHindi(rawText)
                        }
                        ExecutionOutcome("screen_read", summary)
                    }
                }
            }

            "brightness" -> {
                if (acc != null) {
                    acc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                    delay(850L)
                    withContext(Dispatchers.Main) {
                        acc.adjustBrightnessBySwipe(step.target)
                    }
                    delay(450L)
                    acc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                }
                ExecutionOutcome("brightness_${step.target}")
            }

            "torch" -> {
                try {
                    val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                    val camId = cm.cameraIdList.firstOrNull()
                    if (camId != null) {
                        cm.setTorchMode(camId, step.target == "on")
                    }
                } catch (_: Exception) {
                }
                ExecutionOutcome("torch_${step.target}")
            }

            "volume" -> {
                try {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    val dir = if (step.target == "down") AudioManager.ADJUST_LOWER else AudioManager.ADJUST_RAISE
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
                } catch (_: Exception) {
                }
                ExecutionOutcome("volume_${step.target}")
            }

            else -> ExecutionOutcome("unknown: ${step.action}")
        }
    }

    private fun openInstalledApp(appName: String): Boolean {
        val query = appName.lowercase().replace("google ", "").replace(" ", "").trim()
        if (query.isEmpty()) return false

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)

        var bestPkg: String? = null
        var bestScore = 0

        for (ri in apps) {
            val label = ri.loadLabel(pm).toString().lowercase().replace("google ", "").replace(" ", "").trim()
            val pkg = ri.activityInfo.packageName
            if (label == query || label.contains(query) || query.contains(label)) {
                bestPkg = pkg
                break
            }
            val score = fuzzyMatchScore(query, label)
            if (score > bestScore && score >= 4) {
                bestScore = score
                bestPkg = pkg
            }
        }

        if (bestPkg != null) {
            val launch = pm.getLaunchIntentForPackage(bestPkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                return true
            }
        }
        return false
    }

    private fun fuzzyMatchScore(a: String, b: String): Int {
        var matches = 0
        val used = BooleanArray(b.length)
        for (ch in a) {
            for (j in b.indices) {
                if (!used[j] && b[j] == ch) {
                    used[j] = true
                    matches++
                    break
                }
            }
        }
        return if (matches * 100 / maxOf(a.length, b.length) >= 65) matches else 0
    }

    private fun resolvePhoneNumberFuzzy(contactName: String): String? {
        if (contactName.isBlank()) return null

        val aliases = mutableListOf(contactName.trim())
        val lower = contactName.lowercase().trim()
        if (lower.contains("mummy") || lower.contains("mammi") || lower.contains("mom") || lower.contains("maa")) {
            aliases.addAll(listOf("Mummy", "Mom", "Maa", "Mammi", "मम्मी"))
        }
        if (lower.contains("papa") || lower.contains("dad") || lower.contains("pitaji")) {
            aliases.addAll(listOf("Papa", "Papa ji", "Dad", "पापा"))
        }

        for (name in aliases) {
            try {
                val uri = Uri.withAppendedPath(
                    ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                    Uri.encode(name)
                )
                context.contentResolver.query(
                    uri,
                    arrayOf(ContactsContract.PhoneLookup.NUMBER),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) return cursor.getString(0)
                }
            } catch (_: Exception) {
            }
        }

        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val targetClean = lower.replace(" ji", "").replace(" ", "")
                while (cursor.moveToNext()) {
                    val dName = cursor.getString(0)?.lowercase()?.replace(" ji", "")?.replace(" ", "") ?: continue
                    val num = cursor.getString(1) ?: continue
                    if (dName.contains(targetClean) || targetClean.contains(dName) || fuzzyMatchScore(targetClean, dName) >= 4) {
                        return num
                    }
                }
            }
        } catch (_: Exception) {
        }

        return null
    }
}
