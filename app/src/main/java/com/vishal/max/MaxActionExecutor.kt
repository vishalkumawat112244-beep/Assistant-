package com.vishal.max

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings

class MaxActionExecutor(private val context: Context) {

    fun execute(action: String, target: String, extra: String): String {
        return try {
            val cleanAction = action.lowercase().trim()
            val cleanTarget = target.trim()
            val cleanExtra = extra.trim()

            when (cleanAction) {
                "open_app" -> openApp(cleanTarget)
                "youtube_search" -> searchYouTube(cleanTarget.ifEmpty { cleanExtra })
                "google_search" -> searchGoogle(cleanTarget.ifEmpty { cleanExtra })
                "call" -> dialNumber(cleanTarget)
                "whatsapp" -> openWhatsApp(cleanTarget, cleanExtra)
                "torch" -> toggleTorch(cleanTarget)
                "settings" -> openSettings(cleanTarget)
                else -> "Baatcheet"
            }
        } catch (e: Exception) {
            "Action error: ${e.message ?: "unknown"}"
        }
    }

    private fun safeStartActivity(intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun openApp(appName: String): String {
        val lower = appName.lowercase().trim()
        if (lower.isEmpty()) return "App ka naam nahi mila"

        // Special system apps
        if (lower.contains("camera") || lower.contains("कैमरा")) {
            val i = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            return if (safeStartActivity(i)) "Camera khola" else "Camera nahi khul paya"
        }

        if (lower.contains("setting") || lower.contains("सेटिंग")) {
            return openSettings("")
        }

        // YouTube special handling (3-layer fallback)
        if (lower.contains("youtube") || lower.contains("यूट्यूब")) {
            val pm = context.packageManager
            val ytLaunch = pm.getLaunchIntentForPackage("com.google.android.youtube")
            if (ytLaunch != null && safeStartActivity(ytLaunch)) {
                return "YouTube khola"
            }
            val ytDeepLink = Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube://"))
            if (safeStartActivity(ytDeepLink)) {
                return "YouTube khola"
            }
            val ytWeb = Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com"))
            if (safeStartActivity(ytWeb)) {
                return "YouTube browser mein khola"
            }
            return "YouTube nahi khul paya"
        }

        // Common apps package mapping
        val knownPackages = mapOf(
            "whatsapp" to "com.whatsapp",
            "व्हाट्सएप" to "com.whatsapp",
            "instagram" to "com.instagram.android",
            "इंस्टाग्राम" to "com.instagram.android",
            "facebook" to "com.facebook.katana",
            "फेसबुक" to "com.facebook.katana",
            "chrome" to "com.android.chrome",
            "क्रोम" to "com.android.chrome",
            "play store" to "com.android.vending",
            "प्ले स्टोर" to "com.android.vending",
            "maps" to "com.google.android.apps.maps",
            "मैप्स" to "com.google.android.apps.maps",
            "gmail" to "com.google.android.gm",
            "spotify" to "com.spotify.music",
            "telegram" to "org.telegram.messenger",
            "snapchat" to "com.snapchat.android",
            "free fire" to "com.dts.freefiremax"
        )

        val pm = context.packageManager

        for ((key, pkg) in knownPackages) {
            if (lower.contains(key)) {
                val launch = pm.getLaunchIntentForPackage(pkg)
                if (launch != null && safeStartActivity(launch)) {
                    return "$appName khola"
                }
            }
        }

        // Installed apps mein naam se search karo
        try {
            val installed = pm.getInstalledApplications(0)
            for (appInfo in installed) {
                val label = pm.getApplicationLabel(appInfo).toString().lowercase()
                if (label.contains(lower) || lower.contains(label)) {
                    val launch = pm.getLaunchIntentForPackage(appInfo.packageName)
                    if (launch != null && safeStartActivity(launch)) {
                        return "${pm.getApplicationLabel(appInfo)} khola"
                    }
                }
            }
        } catch (_: Exception) {
        }

        return "$appName app nahi mila"
    }

    private fun searchYouTube(query: String): String {
        if (query.isBlank()) return openApp("youtube")
        val encoded = Uri.encode(query)

        val appIntent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage("com.google.android.youtube")
            putExtra("query", query)
        }
        if (safeStartActivity(appIntent)) {
            return "YouTube par '$query' search kiya"
        }

        val webIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.youtube.com/results?search_query=$encoded")
        )
        if (safeStartActivity(webIntent)) {
            return "YouTube par '$query' khola"
        }
        return "YouTube search nahi ho paya"
    }

    private fun searchGoogle(query: String): String {
        if (query.isBlank()) return "Search query khali thi"
        val encoded = Uri.encode(query)
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=$encoded")
        )
        return if (safeStartActivity(intent)) {
            "Google par '$query' search kiya"
        } else {
            "Google search nahi khul paya"
        }
    }

    private fun dialNumber(phone: String): String {
        val digits = phone.filter { it.isDigit() || it == '+' }
        if (digits.isBlank()) return "Number nahi mila"
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$digits"))
        return if (safeStartActivity(intent)) {
            "$digits par dial pad khola"
        } else {
            "Dialer nahi khul paya"
        }
    }

    private fun openWhatsApp(phone: String, message: String): String {
        val digits = phone.filter { it.isDigit() }
        val uri = if (digits.isNotEmpty()) {
            Uri.parse("https://api.whatsapp.com/send?phone=$digits&text=${Uri.encode(message)}")
        } else {
            Uri.parse("https://api.whatsapp.com/send?text=${Uri.encode(message)}")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri)
        return if (safeStartActivity(intent)) {
            "WhatsApp khola"
        } else {
            openApp("whatsapp")
        }
    }

    private fun toggleTorch(state: String): String {
        val turnOn = state.lowercase().contains("on") || state.contains("चालू") || state.contains("जला")
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cm.cameraIdList.firstOrNull() ?: return "Flashlight nahi mili"
            cm.setTorchMode(cameraId, turnOn)
            if (turnOn) "Flashlight on ki" else "Flashlight off ki"
        } catch (_: Exception) {
            "Flashlight control nahi ho paya"
        }
    }

    private fun openSettings(section: String): String {
        val lower = section.lowercase()
        val actionStr = when {
            lower.contains("wifi") || lower.contains("वाईफाई") -> Settings.ACTION_WIFI_SETTINGS
            lower.contains("bluetooth") || lower.contains("ब्लूटूथ") -> Settings.ACTION_BLUETOOTH_SETTINGS
            lower.contains("display") || lower.contains("brightness") -> Settings.ACTION_DISPLAY_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(actionStr)
        return if (safeStartActivity(intent)) "Settings kholi" else "Settings nahi khul payi"
    }
}
