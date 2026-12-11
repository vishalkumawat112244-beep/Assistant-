package com.vishal.max

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings

class MaxActionExecutor(private val context: Context) {

    fun execute(action: String, target: String, extra: String): String {
        val cleanAction = action.lowercase().trim()
        val cleanTarget = target.trim()
        val cleanExtra = extra.trim()

        return when (cleanAction) {
            "open_app" -> openApp(cleanTarget)
            "youtube_search" -> searchYouTube(cleanTarget.ifEmpty { cleanExtra })
            "google_search" -> searchGoogle(cleanTarget.ifEmpty { cleanExtra })
            "call" -> dialNumber(cleanTarget)
            "whatsapp" -> openWhatsApp(cleanTarget, cleanExtra)
            "torch" -> toggleTorch(cleanTarget)
            "settings" -> openSettings(cleanTarget)
            else -> "Baatcheet"
        }
    }

    private fun openApp(appName: String): String {
        val lower = appName.lowercase().trim()

        // Special system apps
        if (lower.contains("camera") || lower.contains("कैमरा")) {
            return try {
                val i = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(i)
                "Camera khola"
            } catch (_: Exception) {
                "Camera nahi khul paya"
            }
        }

        if (lower.contains("setting") || lower.contains("सेटिंग")) {
            return openSettings("")
        }

        // Common apps package mapping
        val knownPackages = mapOf(
            "youtube" to "com.google.android.youtube",
            "यूट्यूब" to "com.google.android.youtube",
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
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launch)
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
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(launch)
                        return "${pm.getApplicationLabel(appInfo)} khola"
                    }
                }
            }
        } catch (_: Exception) {
        }

        // Agar YouTube browser se kholna pade
        if (lower.contains("youtube") || lower.contains("यूट्यूब")) {
            val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(web)
            return "YouTube khola"
        }

        return "$appName app nahi mila"
    }

    private fun searchYouTube(query: String): String {
        if (query.isBlank()) return openApp("youtube")
        val encoded = Uri.encode(query)
        return try {
            val appIntent = Intent(Intent.ACTION_SEARCH).apply {
                setPackage("com.google.android.youtube")
                putExtra("query", query)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(appIntent)
            "YouTube par '$query' search kiya"
        } catch (_: Exception) {
            val webIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=$encoded")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(webIntent)
            "YouTube par '$query' khola"
        }
    }

    private fun searchGoogle(query: String): String {
        if (query.isBlank()) return "Search query khali thi"
        val encoded = Uri.encode(query)
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=$encoded")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return "Google par '$query' search kiya"
    }

    private fun dialNumber(phone: String): String {
        val digits = phone.filter { it.isDigit() || it == '+' }
        if (digits.isBlank()) return "Number nahi mila"
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$digits")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return "$digits par dial pad khola"
    }

    private fun openWhatsApp(phone: String, message: String): String {
        val digits = phone.filter { it.isDigit() }
        return try {
            val uri = if (digits.isNotEmpty()) {
                Uri.parse("https://api.whatsapp.com/send?phone=$digits&text=${Uri.encode(message)}")
            } else {
                Uri.parse("https://api.whatsapp.com/send?text=${Uri.encode(message)}")
            }
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "WhatsApp khola"
        } catch (_: Exception) {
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
        val intent = Intent(actionStr).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return "Settings kholi"
    }
}
