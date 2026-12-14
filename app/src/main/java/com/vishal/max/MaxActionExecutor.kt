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

        if (baseSteps.size == 1 && baseSteps[0].action == "open_app") {
            val u = decision.userSaid.lowercase()
            val hasInnerTask = u.contains("search") || u.contains("download") || u.contains("install") ||
                u.contains("follow") || u.contains("message") || u.contains("messej") ||
                u.contains("bhejo") || u.contains("send") || u.contains("play") ||
                u.contains("chalao") || u.contains("set") || u.contains("bana") || u.contains("likh")
            if (hasInnerTask) {
                baseSteps.add(BrainStep("screen_agent", "Complete user request: ${decision.userSaid}", ""))
            }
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
                // App ko poori tarah load hone ke liye 2.4 second dena zaroori hai
                val waitMs = if (step.action == "open_app") 2400L else 1100L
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
                } else if (acc != null) {
                    val res = withContext(Dispatchers.IO) {
                        acc.executeSingle("Open app '${step.target}'", brain, 6)
                    }
                    ExecutionOutcome("${step.target} -> ${res.message}")
                } else {
                    ExecutionOutcome("${step.target} nahi mila")
                }
            }

            "screen_agent" -> {
                if (acc == null) {
                    return ExecutionOutcome("Accessibility band hai")
                }
                val res = withContext(Dispatchers.IO) {
                    acc.executeSingle(step.target, brain, 12)
                }
                ExecutionOutcome(res.message)
            }

            "quick_setting" -> {
                val settingName = step.target.trim()
                val wantOn = step.extra.lowercase().trim() != "off"
                if (acc == null) {
                    return ExecutionOutcome("Accessibility band hai")
                }
                when (settingName.lowercase()) {
                    "bluetooth" -> {
                        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                        delay(1100L)
                        withContext(Dispatchers.Main) { acc.toggleFirstSwitchOnScreen(wantOn) }
                        ExecutionOutcome("Bluetooth ${if (wantOn) "ON" else "OFF"}")
                    }
                    "wi-fi", "wifi" -> {
                        context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                        delay(1100L)
                        withContext(Dispatchers.Main) { acc.toggleFirstSwitchOnScreen(wantOn) }
                        ExecutionOutcome("Wi-Fi ${if (wantOn) "ON" else "OFF"}")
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
                val number = resolvePhoneNumber(step.target) ?: step.target.filter { it.isDigit() || it == '+' }
                if (number.isNotBlank()) {
                    try {
                        val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$number")).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(callIntent)
                        ExecutionOutcome("calling $number")
                    } catch (_: Exception) {
                        val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(dialIntent)
                        ExecutionOutcome("dialing $number")
                    }
                } else if (acc != null) {
                    val res = withContext(Dispatchers.IO) {
                        acc.executeSingle("Open Phone/Contacts app, search '${step.target}', and place a call", brain, 10)
                    }
                    ExecutionOutcome("call_agent: ${res.message}")
                } else {
                    ExecutionOutcome("contact_not_found: ${step.target}")
                }
            }

            "whatsapp" -> {
                val number = resolvePhoneNumber(step.target)?.replace("+", "")?.replace(" ", "")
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
                        delay(1800L)
                        withContext(Dispatchers.IO) {
                            acc.executeSingle("Click Send button in WhatsApp chat", brain, 5)
                        }
                    }
                    ExecutionOutcome("whatsapp_sent: ${step.target}")
                } else if (acc != null) {
                    openInstalledApp("WhatsApp")
                    delay(2400L)
                    val res = withContext(Dispatchers.IO) {
                        acc.executeSingle(
                            "In WhatsApp, tap Search, type '${step.target}', open their chat, type '${step.extra}', and tap Send",
                            brain,
                            12
                        )
                    }
                    ExecutionOutcome("whatsapp_agent: ${res.message}")
                } else {
                    ExecutionOutcome("whatsapp_contact_not_found")
                }
            }

            "read_screen" -> {
                if (acc == null) {
                    ExecutionOutcome("Accessibility band hai", "पहले होम स्क्रीन से एक्सेसिबिलिटी परमिशन ऑन कर दीजिए।")
                } else {
                    val rawText = acc.readVisibleScreenText()
                    if (rawText.isBlank()) {
                        ExecutionOutcome("screen_empty", "अभी स्क्रीन पर कोई टेक्स्ट नहीं दिख रहा है।")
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
                    delay(900L)
                    val goal = when (step.target) {
                        "max" -> "Find the Brightness slider in Quick Settings and tap or swipe on its far right end to set maximum brightness"
                        "down" -> "Find the Brightness slider in Quick Settings and tap on its left side to lower brightness"
                        else -> "Find the Brightness slider in Quick Settings and tap on its right side to increase brightness"
                    }
                    withContext(Dispatchers.IO) {
                        acc.executeSingle(goal, brain, 5)
                    }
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

            "nav_home" -> {
                acc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                ExecutionOutcome("nav_home")
            }

            "nav_back" -> {
                acc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                ExecutionOutcome("nav_back")
            }

            "google_search" -> {
                val searchIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/search?q=${Uri.encode(step.target)}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(searchIntent)
                ExecutionOutcome("google_search: ${step.target}")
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

    private fun resolvePhoneNumber(contactName: String): String? {
        if (contactName.isBlank()) return null
        return try {
            val uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(contactName)
            )
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.NUMBER),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
