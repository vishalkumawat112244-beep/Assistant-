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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.URLEncoder

class MaxActionExecutor(private val context: Context) {

    suspend fun executeDecision(decision: BrainDecision, brain: MaxBrain): String {
        val steps = decision.steps
        if (steps.isEmpty()) {
            return executeSingle(decision.action, decision.target, decision.extra, brain)
        }
        val results = mutableListOf<String>()
        for (i in steps.indices) {
            val step = steps[i]
            val res = executeSingle(step.action, step.target, step.extra, brain)
            results.add(res)
            if (i < steps.size - 1) {
                delay(1200L)
            }
        }
        return results.joinToString(" -> ")
    }

    private suspend fun executeSingle(action: String, target: String, extra: String, brain: MaxBrain): String {
        val act = action.lowercase().trim()
        val tgt = target.trim()

        return when (act) {
            "nav_home" -> {
                val svc = MaxAccessibilityService.instance
                if (svc != null && svc.goHome()) {
                    "Home screen par gaye"
                } else {
                    val home = Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_HOME)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(home)
                    "Home screen kholi"
                }
            }
            "nav_back" -> {
                val svc = MaxAccessibilityService.instance
                if (svc != null && svc.goBack()) "Back kiya" else "Accessibility on karein Boss"
            }
            "nav_recents" -> {
                val svc = MaxAccessibilityService.instance
                if (svc != null && svc.openRecents()) "Recent apps khole" else "Accessibility on karein Boss"
            }
            "scroll" -> {
                val svc = MaxAccessibilityService.instance
                if (svc != null && svc.performSwipeDirection(tgt.ifBlank { "down" })) {
                    "Screen $tgt scroll ki"
                } else {
                    "Accessibility on karein Boss"
                }
            }
            "wifi" -> autoToggleConnectivity(
                panelAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS,
                featureName = "Wi-Fi",
                desiredState = tgt.lowercase(),
                brain = brain
            )
            "bluetooth" -> autoToggleConnectivity(
                panelAction = Settings.ACTION_BLUETOOTH_SETTINGS,
                featureName = "Bluetooth",
                desiredState = tgt.lowercase(),
                brain = brain
            )
            "mobile_data" -> autoToggleConnectivity(
                panelAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIRELESS_SETTINGS,
                featureName = "Mobile Data",
                desiredState = tgt.lowercase().ifBlank { "on" },
                brain = brain
            )
            "volume" -> adjustVolume(tgt.lowercase() != "down")
            "open_app" -> openApp(tgt)
            "split_screen" -> openSplitScreen(tgt, brain)
            "youtube_play", "youtube_search" -> playOnYouTube(tgt)
            "screen_agent" -> runSpatialVisionAgent(tgt, brain)
            "google_search" -> searchOnGoogle(tgt)
            "call" -> callContactOrNumber(tgt)
            "whatsapp" -> sendWhatsApp(tgt, extra)
            "torch" -> setTorch(tgt.lowercase() != "off")
            "read_screen" -> readScreen()
            "settings" -> openSettings()
            else -> "Baatcheet"
        }
    }

    /**
     * Wi-Fi / Bluetooth setting khol kar Vision Agent se switch ko automatically ON ya OFF karwata hai
     */
    private suspend fun autoToggleConnectivity(
        panelAction: String,
        featureName: String,
        desiredState: String,
        brain: MaxBrain
    ): String {
        val wantOn = desiredState != "off"
        try {
            val i = Intent(panelAction).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(i)
        } catch (_: Exception) {
            openSettings()
        }

        val svc = MaxAccessibilityService.instance ?: return "$featureName panel khola"
        delay(1100L)
        val goal = if (wantOn) {
            "$featureName ka toggle switch ON karo (agar pehle se checked=true ho toh kuchh mat karo aur done=true kar do)"
        } else {
            "$featureName ka toggle switch OFF karo (agar pehle se checked=false ho toh kuchh mat karo aur done=true kar do)"
        }
        runSpatialVisionAgent(goal, brain, maxSteps = 2)
        return "$featureName ${if (wantOn) "ON" else "OFF"} kiya"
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
        val n = name.lowercase()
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
            val viewGallery = Intent(Intent.ACTION_VIEW).apply {
                type = "image/*"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return try {
                context.startActivity(viewGallery)
                "Gallery kholi"
            } catch (_: Exception) {
                "Gallery nahi mili"
            }
        }
        if (n.contains("setting")) return openSettings()

        val pkg = when {
            n.contains("youtube studio") || n.contains("yt studio") -> "com.google.android.apps.youtube.creator"
            n.contains("youtube") -> "com.google.android.youtube"
            n.contains("whatsapp") -> "com.whatsapp"
            n.contains("instagram") -> "com.instagram.android"
            n.contains("chrome") -> "com.android.chrome"
            n.contains("facebook") -> "com.facebook.katana"
            n.contains("telegram") -> "org.telegram.messenger"
            n.contains("spotify") -> "com.spotify.music"
            n.contains("maps") -> "com.google.android.apps.maps"
            n.contains("play store") -> "com.android.vending"
            else -> findPackageByLabel(n)
        }

        if (pkg != null) {
            val launch = context.packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                return "$name khola"
            }
        }
        return "$name nahi mila"
    }

    /**
     * Realme UI / Android 14+ par Recents + Split Screen button ke zariye 2 apps ek saath kholta hai
     */
    private suspend fun openSplitScreen(targetPair: String, brain: MaxBrain): String {
        val parts = targetPair.split("|", ",", " and ", " aur ").map { it.trim() }.filter { it.isNotEmpty() }
        val app1 = parts.getOrElse(0) { "instagram" }
        val app2 = parts.getOrElse(1) { "whatsapp" }

        val svc = MaxAccessibilityService.instance
        if (svc == null) {
            openApp(app1)
            delay(800L)
            openApp(app2)
            return "Accessibility service active nahi hai Boss"
        }

        // 1. Pehle dono apps ko recent history mein lao
        openApp(app2)
        delay(1100L)
        openApp(app1)
        delay(1200L)

        // 2. Recents khol kar Vision Agent se Split Screen / Floating Window par click karwao
        svc.openRecents()
        delay(1100L)
        runSpatialVisionAgent(
            goal = "Current app ke upar 3-dots menu ya 'Split screen' button par click karke split screen chalu karo",
            brain = brain,
            maxSteps = 3
        )
        delay(900L)
        openApp(app2)
        return "$app1 aur $app2 Split Screen mein khole"
    }

    private suspend fun runSpatialVisionAgent(goal: String, brain: MaxBrain, maxSteps: Int = 7): String {
        val svc = MaxAccessibilityService.instance
            ?: return "Accessibility service active nahi hai Boss"

        val history = mutableListOf<String>()
        for (step in 1..maxSteps) {
            val map = withContext(Dispatchers.Main) {
                svc.captureSpatialScreenMap()
            }
            if (map.isBlank()) break

            val decision = withContext(Dispatchers.IO) {
                brain.decideNextVisionStep(goal, map, history.joinToString("; "), step)
            } ?: break

            val op = decision.optString("op", "done")
            val nodeId = decision.optInt("node_id", -1)
            val x = decision.optDouble("x", 0.0).toFloat()
            val y = decision.optDouble("y", 0.0).toFloat()
            val swipeDir = decision.optString("swipe_dir", "down")
            val text = decision.optString("text", "")
            val thought = decision.optString("thought", op)
            val done = decision.optBoolean("done", false)

            history.add("Step $step: $thought ($op)")

            if (op == "done" || done) {
                return "Screen task poora: $thought"
            }

            withContext(Dispatchers.Main) {
                svc.executeVisionStep(op, nodeId, text, x, y, swipeDir)
            }
            delay(1300L)
        }
        return "Screen par '$goal' execute kiya"
    }

    private fun findPackageByLabel(query: String): String? {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)
        for (info in apps) {
            val label = info.loadLabel(pm).toString().lowercase()
            if (label.contains(query)) {
                return info.activityInfo.packageName
            }
        }
        return null
    }

    private fun playOnYouTube(query: String): String {
        if (query.isBlank()) return openApp("youtube")
        MaxAccessibilityService.scheduleYouTubeAutoPlay()
        val intent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage("com.google.android.youtube")
            putExtra(SearchManager.QUERY, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            "YouTube par '$query' play kiya"
        } catch (_: Exception) {
            val web = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=" + URLEncoder.encode(query, "UTF-8"))
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(web)
            "YouTube search khola"
        }
    }

    private fun searchOnGoogle(query: String): String {
        if (query.isBlank()) {
            return "Kya search karna hai Boss?"
        }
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
            val dial = Intent(Intent.ACTION_DIAL).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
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

    private fun sendWhatsApp(target: String, message: String): String {
        val rawNumber = lookupPhoneNumber(target)
        if (!rawNumber.isNullOrBlank()) {
            var digits = rawNumber.filter { it.isDigit() }
            if (digits.length == 10) digits = "91$digits"

            if (message.isNotBlank()) {
                MaxAccessibilityService.scheduleWhatsAppSend(message)
            }
            val url = "https://api.whatsapp.com/send?phone=$digits&text=" + URLEncoder.encode(message, "UTF-8")
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return try {
                context.startActivity(intent)
                "$target ko WhatsApp par '$message' bheja"
            } catch (_: Exception) {
                openApp("whatsapp")
            }
        }
        return openApp("whatsapp")
    }

    private fun readScreen(): String {
        val svc = MaxAccessibilityService.instance
            ?: return "Accessibility permission chalu nahi hai Boss"
        val text = svc.readCurrentScreenText()
        return if (text.isBlank()) "Screen par koi text nahi mila" else "Screen text: $text"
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
        val i = Intent(Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(i)
        return "Settings kholi"
    }
}
