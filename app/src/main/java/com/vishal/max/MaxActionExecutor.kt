package com.vishal.max

import android.Manifest
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder

data class ExecutionOutcome(
    val actionLog: String,
    val spokenOverride: String? = null
)

class MaxActionExecutor(private val context: Context) {

    suspend fun executeDecision(decision: BrainDecision, brain: MaxBrain): ExecutionOutcome {
        val steps = decision.steps
        if (steps.isEmpty()) {
            return executeSingle(decision.action, decision.target, decision.extra, brain)
        }
        val logs = mutableListOf<String>()
        var overrideReply: String? = null
        for (step in steps) {
            val out = executeSingle(step.action, step.target, step.extra, brain)
            logs.add(out.actionLog)
            if (!out.spokenOverride.isNullOrBlank()) {
                overrideReply = out.spokenOverride
            }
        }
        return ExecutionOutcome(logs.joinToString(" -> "), overrideReply)
    }

    private suspend fun executeSingle(action: String, target: String, extra: String, brain: MaxBrain): ExecutionOutcome {
        val act = action.lowercase().trim()
        val tgt = target.trim()

        return when (act) {
            "nav_home" -> runAgentGoal("Home screen par jao (global home)", brain, 2)
            "nav_back" -> runAgentGoal("Back button dabao (global back)", brain, 2)
            "nav_recents" -> runAgentGoal("Recent apps kholo (global recents)", brain, 2)
            "scroll" -> {
                val dir = if (tgt.lowercase() == "up" || tgt.lowercase() == "upar") "scroll_up" else "scroll_down"
                runAgentGoal("Screen par ek baar $dir karo aur done kar do", brain, 2)
            }
            "wifi" -> toggleSettingWithAgent(
                panelAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS,
                settingName = "Wi-Fi",
                wantOn = tgt.lowercase() != "off",
                brain = brain
            )
            "bluetooth" -> toggleSettingWithAgent(
                panelAction = Settings.ACTION_BLUETOOTH_SETTINGS,
                settingName = "Bluetooth",
                wantOn = tgt.lowercase() != "off",
                brain = brain
            )
            "mobile_data" -> toggleSettingWithAgent(
                panelAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIRELESS_SETTINGS,
                settingName = "Mobile data",
                wantOn = tgt.lowercase() != "off",
                brain = brain
            )
            "volume" -> ExecutionOutcome(adjustVolume(tgt.lowercase() != "down"))
            "open_app" -> ExecutionOutcome(openApp(tgt))
            "split_screen" -> {
                val parts = tgt.split("|", ",", " and ", " aur ").map { it.trim() }.filter { it.isNotEmpty() }
                val a1 = parts.getOrElse(0) { "Instagram" }
                val a2 = parts.getOrElse(1) { "WhatsApp" }
                runAgentGoal("$a1 open karo, phir split screen on karke $a2 open karo", brain, 10)
            }
            "youtube_play", "youtube_search" -> playOnYouTubeWithAgent(tgt, brain)
            "screen_agent" -> runAgentGoal(tgt, brain, 15)
            "google_search" -> ExecutionOutcome(searchOnGoogle(tgt))
            "call" -> ExecutionOutcome(callContactOrNumber(tgt))
            "whatsapp" -> {
                if (extra.isNotBlank()) {
                    ExecutionOutcome(sendWhatsAppDirect(tgt, extra))
                } else {
                    runAgentGoal("WhatsApp open karke $tgt ki chat kholo", brain, 8)
                }
            }
            "torch" -> ExecutionOutcome(setTorch(tgt.lowercase() != "off"))
            "read_screen" -> readScreenAndSummarize(brain)
            "settings" -> ExecutionOutcome(openSettings())
            else -> ExecutionOutcome("Baatcheet")
        }
    }

    private suspend fun toggleSettingWithAgent(
        panelAction: String,
        settingName: String,
        wantOn: Boolean,
        brain: MaxBrain
    ): ExecutionOutcome {
        try {
            val i = Intent(panelAction).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(i)
        } catch (_: Exception) {
            openSettings()
        }
        val stateStr = if (wantOn) "on" else "off"
        return runAgentGoal("Abhi khuli setting screen par $settingName ko $stateStr karo aur done karo", brain, 4)
    }

    private suspend fun playOnYouTubeWithAgent(query: String, brain: MaxBrain): ExecutionOutcome {
        if (query.isBlank()) return ExecutionOutcome(openApp("youtube"))
        val intent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage("com.google.android.youtube")
            putExtra(SearchManager.QUERY, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            openApp("youtube")
        }
        return runAgentGoal("YouTube search results mein Sponsored ad ko chhod kar '$query' ka pehla asli video play karo aur done karo", brain, 6)
    }

    private suspend fun runAgentGoal(goal: String, brain: MaxBrain, maxSteps: Int): ExecutionOutcome {
        val svc = MaxAccessibilityService.instance
            ?: return ExecutionOutcome(
                "Accessibility band hai",
                "बॉस, स्क्रीन कंट्रोल के लिए एक बार एक्सेसिबिलिटी परमिशन ऑन कर दीजिए।"
            )

        val result = withContext(Dispatchers.IO) {
            Thread.sleep(600L)
            svc.runGoalWithAgent(goal, brain, maxSteps)
        }

        val stepSummary = result.logs.joinToString(" | ") {
            "S${it.step}:${it.action}(${it.target})->${it.method}[${it.note}]"
        }
        val fullLog = "${result.message} || $stepSummary"

        if (result.message.startsWith("confirm:")) {
            val askUser = result.message.removePrefix("confirm:").trim()
                .ifEmpty { "बॉस, क्या मैं इस एक्शन को कन्फर्म कर दूँ?" }
            return ExecutionOutcome(fullLog, askUser)
        }
        return ExecutionOutcome(fullLog)
    }

    private suspend fun readScreenAndSummarize(brain: MaxBrain): ExecutionOutcome {
        val svc = MaxAccessibilityService.instance
            ?: return ExecutionOutcome(
                "Accessibility permission band hai",
                "बॉस, स्क्रीन पढ़ने के लिए एक बार एक्सेसिबिलिटी परमिशन ऑन कर दीजिए।"
            )
        val rawText = withContext(Dispatchers.Main) {
            svc.readCurrentScreenText()
        }
        if (rawText.isBlank()) {
            return ExecutionOutcome(
                "Screen par koi text nahi mila",
                "बॉस, अभी इस स्क्रीन पर कोई पढ़ने लायक टेक्स्ट नहीं दिख रहा है।"
            )
        }
        val hindiSummary = withContext(Dispatchers.IO) {
            brain.summarizeScreenTextInHindi(rawText)
        }
        return ExecutionOutcome("Screen text: $rawText", hindiSummary)
    }

    private fun adjustVolume(up: Boolean): String {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val dir = if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
            if (up) "Volume badhaya" else "Volume kam kiya"
        } catch (_: Exception) {
            "Volume error"
        }
    }

    private fun openApp(name: String): String {
        val n = name.lowercase().trim()
        if (n.contains("camera")) {
            val i = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(i)
            return "Camera khola"
        }
        if (n.contains("gallery") || n.contains("galery") || n.contains("photos")) {
            val galleryPkgs = listOf(
                "com.coloros.gallery3d",
                "com.oneplus.gallery",
                "com.google.android.apps.photos",
                "com.miui.gallery",
                "com.sec.android.gallery3d"
            )
            for (gp in galleryPkgs) {
                val launch = context.packageManager.getLaunchIntentForPackage(gp)
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launch)
                    return "Gallery kholi"
                }
            }
        }
        if (n.contains("setting")) return openSettings()

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)
        for (info in apps) {
            val label = info.loadLabel(pm).toString().lowercase().trim()
            if (label == n || label.contains(n) || n.contains(label)) {
                val launch = pm.getLaunchIntentForPackage(info.activityInfo.packageName)
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launch)
                    return "$name khola"
                }
            }
        }
        return "$name nahi mila"
    }

    private fun searchOnGoogle(query: String): String {
        if (query.isBlank()) return "Kya search karna hai Boss?"
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=" + URLEncoder.encode(query, "UTF-8"))
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return "Google par '$query' search kiya"
    }

    private fun normalizePhoneticName(raw: String): String {
        var s = raw.lowercase()
            .replace(Regex("[^a-z0-9\\u0900-\\u097F\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        s = s.replace("mammy", "mummy")
            .replace("mami", "mummy")
            .replace("मम्मी", "mummy")
            .replace("पापा", "papa")
            .replace("भैया", "bhaiya")
            .replace("kareem", "karim")
            .replace("करीम", "karim")
        return s
    }

    private fun lookupPhoneNumber(nameOrNumber: String): String? {
        val digits = nameOrNumber.filter { it.isDigit() || it == '+' }
        if (digits.length >= 7) return digits

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }

        val targetClean = normalizePhoneticName(nameOrNumber)
        if (targetClean.isEmpty()) return null

        val cursor = context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            null,
            null,
            null
        )

        var bestMatchNumber: String? = null
        cursor?.use { c ->
            val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (c.moveToNext()) {
                val rawName = c.getString(nameIdx).orEmpty()
                val num = c.getString(numIdx).orEmpty().trim()
                val cleanContact = normalizePhoneticName(rawName)

                if (cleanContact == targetClean) {
                    return num
                }
                if (cleanContact.isNotEmpty() && (cleanContact.contains(targetClean) || targetClean.contains(cleanContact))) {
                    bestMatchNumber = num
                }
            }
        }
        return bestMatchNumber
    }

    private fun callContactOrNumber(target: String): String {
        val number = lookupPhoneNumber(target)
        if (number.isNullOrBlank()) {
            val dial = Intent(Intent.ACTION_DIAL).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(dial)
            return "Contact '$target' nahi mila, Dialer khola"
        }

        val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:" + Uri.encode(number))).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return "$target ($number) ko call lagaya"
    }

    private fun sendWhatsAppDirect(target: String, message: String): String {
        val rawNumber = lookupPhoneNumber(target)
        if (!rawNumber.isNullOrBlank()) {
            var digits = rawNumber.filter { it.isDigit() }
            if (digits.length == 10) digits = "91$digits"
            val url = "https://api.whatsapp.com/send?phone=$digits&text=" + URLEncoder.encode(message, "UTF-8")
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return try {
                context.startActivity(intent)
                "$target ko WhatsApp chat kholi"
            } catch (_: Exception) {
                openApp("whatsapp")
            }
        }
        return openApp("whatsapp")
    }

    private fun setTorch(on: Boolean): String {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull() ?: return "Flashlight nahi mili"
            cm.setTorchMode(id, on)
            if (on) "Flashlight chalu ki" else "Flashlight band ki"
        } catch (_: Exception) {
            "Flashlight error"
        }
    }

    private fun openSettings(): String {
        val i = Intent(Settings.ACTION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        context.startActivity(i)
        return "Settings kholi"
    }
}
