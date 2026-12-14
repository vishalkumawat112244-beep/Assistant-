package com.vishal.max

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.Settings
import android.telecom.TelecomManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

data class ExecutionOutcome(
    val actionLog: String,
    val spokenOverride: String? = null
)

class MaxActionExecutor(private val context: Context) {

    suspend fun executeDecision(decision: BrainDecision, brain: MaxBrain): ExecutionOutcome {
        val steps = if (decision.steps.isNotEmpty()) {
            decision.steps
        } else {
            listOf(BrainStep(decision.action, decision.target, decision.extra))
        }

        val logs = mutableListOf<String>()
        var spokenOverride: String? = null

        for ((idx, step) in steps.withIndex()) {
            if (step.action == "chat" || step.action == "silent") continue
            val out = executeSingleStep(step, brain)
            logs.add(out.actionLog)
            if (!out.spokenOverride.isNullOrBlank()) {
                spokenOverride = out.spokenOverride
            }
            if (idx < steps.size - 1) {
                delay(750L)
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
                        acc.executeSingle("Open app '${step.target}'", brain, 4)
                    }
                    ExecutionOutcome("${step.target} -> ${res.message}")
                } else {
                    ExecutionOutcome("${step.target} nahi mila")
                }
            }

            // Pinterest, Shopsy, Instagram aadi kisi bhi app ke andar search icon dabakar text likhta aur search karta hai
            "app_search" -> {
                val appName = step.target.trim()
                val query = step.extra.trim()
                openInstalledApp(appName)
                if (acc != null && query.isNotEmpty()) {
                    delay(1300L)
                    val ok = withContext(Dispatchers.Main) {
                        acc.searchInsideActiveApp(query)
                    }
                    if (!ok) {
                        val res = withContext(Dispatchers.IO) {
                            acc.executeSingle(
                                "Tap search bar, type '$query', and press search button",
                                brain,
                                5
                            )
                        }
                        ExecutionOutcome("app_search($appName: $query) -> ${res.message}")
                    } else {
                        ExecutionOutcome("app_search($appName: $query)")
                    }
                } else {
                    ExecutionOutcome("app_opened($appName)")
                }
            }

            "instagram_reels" -> {
                openInstalledApp("Instagram")
                if (acc != null) {
                    delay(1200L)
                    withContext(Dispatchers.Main) {
                        acc.clickInstagramReelsTab()
                    }
                }
                ExecutionOutcome("instagram_reels_opened")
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
                } catch (_: Exception) {
                    val webIntent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/search?q=${Uri.encode(appQuery)}&c=apps")
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(webIntent)
                }
                if (acc != null) {
                    delay(1200L)
                    val clickedDirect = withContext(Dispatchers.Main) {
                        acc.clickPlayStoreInstallButton()
                    }
                    if (!clickedDirect) {
                        val res = withContext(Dispatchers.IO) {
                            acc.executeSingle(
                                "Click on '$appQuery' app card and click Install",
                                brain,
                                4
                            )
                        }
                        ExecutionOutcome("playstore_install($appQuery): ${res.message}")
                    } else {
                        ExecutionOutcome("playstore_install_clicked($appQuery)")
                    }
                } else {
                    ExecutionOutcome("playstore_opened($appQuery)")
                }
            }

            "split_screen" -> {
                val parts = step.target.split("|").map { it.trim() }.filter { it.isNotEmpty() }
                if (parts.size >= 2 && acc != null) {
                    openInstalledApp(parts[0])
                    delay(600L)
                    val res = withContext(Dispatchers.IO) {
                        acc.executeSingle(
                            "Enable split screen and open '${parts[1]}' alongside '${parts[0]}'",
                            brain,
                            5
                        )
                    }
                    ExecutionOutcome("split_screen: ${res.message}")
                } else {
                    ExecutionOutcome("split_screen_failed")
                }
            }

            "screen_agent" -> {
                if (acc == null) {
                    return ExecutionOutcome("Accessibility band hai")
                }
                val res = withContext(Dispatchers.IO) {
                    acc.executeSingle(step.target, brain, 6)
                }
                ExecutionOutcome(res.message)
            }

            "youtube_play" -> {
                val query = step.target
                    .replace("around", "", ignoreCase = true)
                    .replace("search", "", ignoreCase = true)
                    .trim()
                val ytIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")
                ).apply {
                    setPackage("com.google.android.youtube")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(ytIntent)
                } catch (_: Exception) {
                    val webIntent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(webIntent)
                }
                if (acc != null) {
                    delay(1200L)
                    withContext(Dispatchers.Main) {
                        acc.clickFirstYouTubeVideo()
                    }
                }
                ExecutionOutcome("youtube_play: $query")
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
                        delay(700L)
                        withContext(Dispatchers.IO) {
                            acc.executeSingle("Click Send button in WhatsApp chat", brain, 3)
                        }
                    }
                    ExecutionOutcome("whatsapp_sent: ${step.target}")
                } else if (acc != null) {
                    val res = withContext(Dispatchers.IO) {
                        acc.executeSingle(
                            "Open WhatsApp, search '${step.target}', type '${step.extra}' and click Send",
                            brain,
                            6
                        )
                    }
                    ExecutionOutcome("whatsapp_agent: ${res.message}")
                } else {
                    ExecutionOutcome("whatsapp_contact_not_found")
                }
            }

            "read_screen" -> {
                if (acc == null) {
                    ExecutionOutcome("Accessibility band hai", "बॉस, पहले होम स्क्रीन से एक्सेसिबिलिटी परमिशन ऑन कर दीजिए।")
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
                    val goal = when (step.target) {
                        "max" -> "Open Quick Settings or Display Settings and set Brightness to maximum"
                        "down" -> "Open Quick Settings or Display Settings and decrease Brightness"
                        else -> "Open Quick Settings or Display Settings and increase Brightness"
                    }
                    withContext(Dispatchers.IO) {
                        acc.executeSingle(goal, brain, 4)
                    }
                }
                ExecutionOutcome("brightness_${step.target}")
            }

            "dark_mode" -> {
                if (acc != null) {
                    val goal = if (step.target == "on") {
                        "Open Quick Settings or Display Settings and turn Dark Mode ON"
                    } else {
                        "Open Quick Settings or Display Settings and turn Dark Mode OFF"
                    }
                    withContext(Dispatchers.IO) {
                        acc.executeSingle(goal, brain, 4)
                    }
                }
                ExecutionOutcome("dark_mode_${step.target}")
            }

            "answer_call" -> {
                try {
                    val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                    if (Build.VERSION.SDK_INT >= 26) {
                        @Suppress("MissingPermission")
                        tm.acceptRingingCall()
                    }
                    ExecutionOutcome("call_answered")
                } catch (_: Exception) {
                    if (acc != null) {
                        withContext(Dispatchers.IO) {
                            acc.executeSingle("Click Answer or Accept button on incoming call screen", brain, 3)
                        }
                    }
                    ExecutionOutcome("call_answer_ui")
                }
            }

            "reject_call" -> {
                try {
                    val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                    if (Build.VERSION.SDK_INT >= 28) {
                        @Suppress("MissingPermission")
                        tm.endCall()
                    }
                    ExecutionOutcome("call_rejected")
                } catch (_: Exception) {
                    if (acc != null) {
                        withContext(Dispatchers.IO) {
                            acc.executeSingle("Click Decline or Reject button on call screen", brain, 3)
                        }
                    }
                    ExecutionOutcome("call_reject_ui")
                }
            }

            "wifi" -> {
                val wantOn = step.target == "on"
                val panelIntent = Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(panelIntent)
                if (acc != null) {
                    delay(900L)
                    withContext(Dispatchers.Main) {
                        acc.toggleFirstSwitchOnScreen(wantOn)
                    }
                }
                ExecutionOutcome("wifi_${step.target}")
            }

            "bluetooth" -> {
                val wantOn = step.target == "on"
                val btIntent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(btIntent)
                if (acc != null) {
                    delay(900L)
                    withContext(Dispatchers.Main) {
                        acc.toggleFirstSwitchOnScreen(wantOn)
                    }
                }
                ExecutionOutcome("bluetooth_${step.target}")
            }

            "mobile_data" -> {
                if (acc != null) {
                    val wantOn = step.target == "on"
                    withContext(Dispatchers.IO) {
                        acc.executeSingle(
                            if (wantOn) "Open Quick Settings and turn Mobile Data ON"
                            else "Open Quick Settings and turn Mobile Data OFF",
                            brain,
                            4
                        )
                    }
                } else {
                    val dataIntent = Intent(Settings.ACTION_DATA_ROAMING_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(dataIntent)
                }
                ExecutionOutcome("mobile_data_${step.target}")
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

            "nav_recents" -> {
                acc?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                ExecutionOutcome("nav_recents")
            }

            "scroll" -> {
                if (acc != null) {
                    val goal = if (step.target == "up") "Scroll up once and stop" else "Scroll down once and stop"
                    withContext(Dispatchers.IO) {
                        acc.executeSingle(goal, brain, 2)
                    }
                }
                ExecutionOutcome("scroll_${step.target}")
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
        val query = appName.lowercase().replace(" ", "").trim()
        if (query.isEmpty()) return false

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)

        var bestPkg: String? = null
        var bestScore = 0

        for (ri in apps) {
            val label = ri.loadLabel(pm).toString().lowercase().replace(" ", "").trim()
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
