package com.vishal.max

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.Settings
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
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
                val waitMs = if (step.action == "open_app") 1650L else 650L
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
                    ExecutionOutcome("${step.target} nahi mila", "बॉस, आपके फोन में ${step.target} ऐप नहीं मिली।")
                }
            }

            "screen_agent" -> {
                if (acc == null) {
                    return ExecutionOutcome("Accessibility band hai", "बॉस, पहले सेटिंग्स से एक्सेसिबिलिटी परमिशन ऑन कर दीजिए ना।")
                }
                val res = withContext(Dispatchers.IO) {
                    acc.executeSingle(step.target, brain, 14)
                }
                val doneReply = if (res.success) {
                    "लीजिए बॉस, मैंने आपका काम पूरा कर दिया है!"
                } else {
                    res.message
                }
                ExecutionOutcome(res.message, doneReply)
            }

            "answer_call" -> {
                var answered = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
                ) {
                    try {
                        val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                        @Suppress("DEPRECATION")
                        tm.acceptRingingCall()
                        answered = true
                    } catch (_: Exception) {
                    }
                }
                if (!answered && acc != null) {
                    val res = withContext(Dispatchers.IO) {
                        acc.executeSingle("Tap Answer or Accept button to pick up the incoming call", brain, 4)
                    }
                    answered = res.success
                }
                if (step.target == "speaker") {
                    delay(1200L)
                    enableSpeakerphone(acc, brain)
                }
                ExecutionOutcome("Call answered (speaker=${step.target})")
            }

            "speaker_toggle" -> {
                enableSpeakerphone(acc, brain)
                ExecutionOutcome("Speaker ON")
            }

            "read_notification" -> {
                val notif = MaxNotificationListener.latestNotification
                if (notif == null) {
                    ExecutionOutcome(
                        "No notification",
                        "बॉस, अभी कोई नया नोटिफ़िकेशन नहीं आया है—और अगर परमिशन बंद है तो ऐप से नोटिफ़िकेशन एक्सेस ऑन कर दीजिए ना!"
                    )
                } else {
                    val spoken = "बॉस, ${notif.appLabel} पर ${notif.sender} का मैसेज आया है — ${notif.message}"
                    ExecutionOutcome("Read notif from ${notif.sender}", spoken)
                }
            }

            "reply_notification" -> {
                val notif = MaxNotificationListener.latestNotification
                if (notif == null) {
                    ExecutionOutcome("No notif to reply", "बॉस, अभी कोई पिछला मैसेज नहीं दिख रहा जिस पर रिप्लाई करूँ।")
                } else {
                    val sentDirect = sendDirectNotificationReply(context, notif, step.target)
                    if (sentDirect) {
                        ExecutionOutcome(
                            "Replied to ${notif.sender}",
                            "लीजिए बॉस, मैंने ${notif.sender} को रिप्लाई भेज दिया है!"
                        )
                    } else if (notif.packageName.contains("whatsapp")) {
                        return executeSingleStep(BrainStep("whatsapp", notif.sender, step.target), brain)
                    } else {
                        ExecutionOutcome("Reply unsupported", "बॉस, इस ऐप पर डायरेक्ट रिप्लाई का बटन नहीं है।")
                    }
                }
            }

            "ringer_mode" -> {
                try {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.ringerMode = if (step.target.lowercase() == "vibrate") {
                        AudioManager.RINGER_MODE_VIBRATE
                    } else {
                        AudioManager.RINGER_MODE_NORMAL
                    }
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
                        ExecutionOutcome("YouTube: ${res.message}", "लीजिए बॉस, यूट्यूब पर $q चला दिया है!")
                    } else {
                        ExecutionOutcome("YouTube search: $q")
                    }
                } catch (_: Exception) {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(q)}")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                    ExecutionOutcome("YouTube web: $q")
                }
            }

            "quick_setting" -> {
                val settingName = step.target.trim()
                val wantOn = step.extra.lowercase().trim() != "off"
                if (acc == null) return ExecutionOutcome("Accessibility band hai")
                val lowerSet = settingName.lowercase()
                when {
                    lowerSet.contains("bluetooth") -> {
                        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                        delay(900L)
                        withContext(Dispatchers.Main) { acc.toggleFirstSwitchOnScreen(wantOn) }
                        delay(350L)
                        acc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                        ExecutionOutcome("Bluetooth ${if (wantOn) "ON" else "OFF"}")
                    }
                    lowerSet.contains("wi-fi") || lowerSet.contains("wifi") -> {
                        context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                        delay(900L)
                        withContext(Dispatchers.Main) { acc.toggleFirstSwitchOnScreen(wantOn) }
                        delay(350L)
                        acc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                        ExecutionOutcome("Wi-Fi ${if (wantOn) "ON" else "OFF"}")
                    }
                    lowerSet.contains("dark") -> {
                        context.startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                        delay(950L)
                        val res = withContext(Dispatchers.IO) {
                            acc.executeSingle("Turn Dark theme / Dark mode ${if (wantOn) "ON" else "OFF"}", brain, 5)
                        }
                        delay(350L)
                        acc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                        ExecutionOutcome("Dark Mode -> ${res.message}")
                    }
                    lowerSet.contains("flight") || lowerSet.contains("airplane") || lowerSet.contains("aeroplane") -> {
                        context.startActivity(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                        delay(1000L)
                        withContext(Dispatchers.Main) { acc.toggleFirstSwitchOnScreen(wantOn) }
                        ExecutionOutcome("Flight Mode ${if (wantOn) "ON" else "OFF"}")
                    }
                    else -> {
                        val res = withContext(Dispatchers.IO) {
                            acc.executeSingle("Open Quick Settings and turn '$settingName' ${if (wantOn) "ON" else "OFF"}", brain, 7)
                        }
                        ExecutionOutcome("$settingName -> ${res.message}")
                    }
                }
            }

            "call" -> {
                val number = resolvePhoneNumberFuzzy(step.target) ?: step.target.filter { it.isDigit() || it == '+' }
                if (number.isNotBlank()) {
                    try {
                        context.startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:$number")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                    } catch (_: Exception) {
                        context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                    }
                    if (step.extra == "speaker") {
                        delay(2000L)
                        enableSpeakerphone(acc, brain)
                    }
                    ExecutionOutcome("Calling ${step.target}")
                } else {
                    ExecutionOutcome("Contact nahi mila", "${step.target} का नंबर कॉन्टैक्ट्स में नहीं मिला बॉस।")
                }
            }

            "whatsapp" -> {
                val number = resolvePhoneNumberFuzzy(step.target)?.replace("+", "")?.replace(" ", "")
                val msg = step.extra
                if (!number.isNullOrBlank()) {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=$number&text=${Uri.encode(msg)}")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                    if (acc != null && msg.isNotBlank()) {
                        delay(1500L)
                        withContext(Dispatchers.IO) { acc.executeSingle("Tap Send button in WhatsApp", brain, 5) }
                    }
                    ExecutionOutcome("WhatsApp sent: ${step.target}", "लीजिए बॉस, ${step.target} को व्हाट्सऐप पर मैसेज भेज दिया है!")
                } else if (acc != null) {
                    openInstalledApp("WhatsApp")
                    delay(1600L)
                    val res = withContext(Dispatchers.IO) {
                        acc.executeSingle("In WhatsApp, search '${step.target}', open chat, type '${step.extra}', and tap Send", brain, 12)
                    }
                    ExecutionOutcome("whatsapp_agent: ${res.message}", "लीजिए बॉस, ${step.target} को व्हाट्सऐप मैसेज भेज दिया है!")
                } else {
                    ExecutionOutcome("WhatsApp contact nahi mila")
                }
            }

            "whatsapp_location" -> {
                val number = resolvePhoneNumberFuzzy(step.target)?.replace("+", "")?.replace(" ", "")
                if (!number.isNullOrBlank()) {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=$number")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                } else {
                    openInstalledApp("WhatsApp")
                }
                if (acc != null) {
                    delay(1600L)
                    val goal = if (!number.isNullOrBlank()) {
                        "In this WhatsApp chat, tap Attach icon, tap Location, tap 'Send your current location' (or if you tap 'Share live location', you MUST also tap the green Send arrow button at the bottom right to actually send it)"
                    } else {
                        "In WhatsApp, search '${step.target}', open chat, tap Attach icon, tap Location, tap 'Send your current location' (or if 'Share live location' opens, MUST tap the green Send button at bottom right)"
                    }
                    val res = withContext(Dispatchers.IO) { acc.executeSingle(goal, brain, 12) }
                    ExecutionOutcome("WhatsApp Location: ${res.message}", "लीजिए बॉस, ${step.target} को लाइव लोकेशन भेज दी है!")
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
                        val summary = withContext(Dispatchers.IO) { brain.summarizeScreenTextInHindi(rawText) }
                        ExecutionOutcome("screen_read", summary)
                    }
                }
            }

            "brightness" -> {
                var setViaSystem = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && Settings.System.canWrite(context)) {
                    try {
                        val cr = context.contentResolver
                        Settings.System.putInt(
                            cr,
                            Settings.System.SCREEN_BRIGHTNESS_MODE,
                            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                        )
                        val targetVal = when (step.target.lowercase()) {
                            "max", "full" -> 255
                            "up" -> 200
                            else -> 25
                        }
                        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, targetVal)
                        setViaSystem = true
                    } catch (_: Exception) {
                    }
                }
                if (!setViaSystem && acc != null) {
                    acc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                    delay(850L)
                    withContext(Dispatchers.Main) { acc.adjustBrightnessBySwipe(step.target) }
                    delay(450L)
                    acc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                }
                val replyMsg = when (step.target.lowercase()) {
                    "max", "full" -> "अरे सुनो ना बॉस, ब्राइटनेस पूरी फुल कर दी है!"
                    "up" -> "लीजिए बॉस, ब्राइटनेस बढ़ा दी है!"
                    else -> "अच्छा बाबा, ब्राइटनेस कम कर दी है!"
                }
                ExecutionOutcome("brightness_${step.target}", replyMsg)
            }

            "torch" -> {
                try {
                    val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                    cm.cameraIdList.firstOrNull()?.let { cm.setTorchMode(it, step.target == "on") }
                } catch (_: Exception) {
                }
                ExecutionOutcome("torch_${step.target}")
            }

            else -> ExecutionOutcome("unknown: ${step.action}")
        }
    }

    private suspend fun enableSpeakerphone(acc: MaxAccessibilityService?, brain: MaxBrain) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.mode = AudioManager.MODE_IN_CALL
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = true
        } catch (_: Exception) {
        }

        if (acc != null) {
            withContext(Dispatchers.IO) {
                acc.executeSingle("Tap Speaker button on the call screen if it is not already highlighted", brain, 3)
            }
        }
    }

    private fun openInstalledApp(appName: String): Boolean {
        val query = appName.lowercase().replace("google ", "").replace(" ", "").trim()
        if (query.isEmpty()) return false

        val pm = context.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)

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
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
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

    fun resolvePhoneNumberFuzzy(contactName: String): String? {
        if (contactName.isBlank()) return null

        val aliases = mutableListOf(contactName.trim())
        val lower = contactName.lowercase().trim()
        if (lower.contains("mummy") || lower.contains("mammi") || lower.contains("mom") || lower.contains("maa") || lower.contains("मम्मी")) {
            aliases.addAll(listOf("Mummy", "Mom", "Maa", "Mammi", "मम्मी"))
        }
        if (lower.contains("papa") || lower.contains("dad") || lower.contains("pitaji") || lower.contains("पिताजी") || lower.contains("पापा")) {
            aliases.addAll(listOf("Papa", "Papa ji", "Pitaji", "Dad", "पापा", "पिताजी"))
        }

        for (name in aliases) {
            try {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(name))
                context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.NUMBER), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) return cursor.getString(0)
                }
            } catch (_: Exception) {
            }
        }

        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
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

    fun resolveContactNameByNumber(incomingNumber: String): String? {
        val cleanNum = incomingNumber.filter { it.isDigit() || it == '+' }
        if (cleanNum.isBlank()) return null
        try {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(cleanNum))
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) return cursor.getString(0)
            }
        } catch (_: Exception) {
        }
        return null
    }
}
