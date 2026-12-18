package com.vishal.max

import android.Manifest
import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat

data class CapturedNotification(
    val packageName: String,
    val appLabel: String,
    val sender: String,
    val message: String,
    val timestamp: Long,
    val replyAction: Notification.Action?
)

class MaxNotificationListener : NotificationListenerService() {

    companion object {
        @Volatile
        var latestNotification: CapturedNotification? = null
        private var lastAutoReplyTime = 0L
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notif = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return

        if (pkg == packageName || pkg == "android" || pkg == "com.android.systemui") return
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()

        if (title.isBlank() && text.isBlank()) return
        if (text.contains("checking for new messages", ignoreCase = true) ||
            text.contains("messages from", ignoreCase = true)
        ) return

        val appLabel = when {
            pkg.contains("whatsapp") -> "WhatsApp"
            pkg.contains("instagram") -> "Instagram"
            pkg.contains("telegram") -> "Telegram"
            pkg.contains("messaging") || pkg.contains("mms") -> "Messages"
            pkg.contains("gm") -> "Gmail"
            else -> {
                try {
                    packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
                } catch (_: Exception) {
                    "App"
                }
            }
        }

        val replyAct = notif.actions?.firstOrNull { act ->
            act.remoteInputs != null && act.remoteInputs.isNotEmpty()
        }

        val captured = CapturedNotification(
            packageName = pkg,
            appLabel = appLabel,
            sender = title.ifBlank { appLabel },
            message = text,
            timestamp = System.currentTimeMillis(),
            replyAction = replyAct
        )
        latestNotification = captured

        // Help Max Emergency Auto-Reply (Works for RCS, SMS, WhatsApp, Telegram)
        val lowerText = text.lowercase()
        val isEmergencyTrigger = lowerText.contains("help max") ||
            lowerText.contains("help me hey max") ||
            lowerText.contains("help me max")

        if (isEmergencyTrigger && replyAct != null) {
            val now = System.currentTimeMillis()
            if (now - lastAutoReplyTime > 10000L) { // 10 sec cooldown
                lastAutoReplyTime = now
                val batteryPct = getBatteryPercentage(this)
                val locationLink = getLastKnownLocationLink(this)
                val replyMsg = """
                    MAX EMERGENCY ALERT
                    Battery: $batteryPct%
                    Location: $locationLink
                """.trimIndent()

                sendDirectNotificationReply(this, captured, replyMsg)
            }
        }
    }

    private fun getBatteryPercentage(context: Context): Int {
        return try {
            val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = status?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = status?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            if (level >= 0 && scale > 0) (level * 100 / scale) else 0
        } catch (_: Exception) {
            0
        }
    }

    private fun getLastKnownLocationLink(context: Context): String {
        val hasFine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasFine && !hasCoarse) {
            return "Location permission nahi hai"
        }

        return try {
            val locationManager =
                context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val providers = locationManager.getProviders(true)
            var bestLocation: Location? = null

            for (provider in providers) {
                val loc = locationManager.getLastKnownLocation(provider) ?: continue
                if (bestLocation == null || loc.accuracy < bestLocation.accuracy) {
                    bestLocation = loc
                }
            }

            if (bestLocation != null) {
                "https://maps.google.com/?q=${bestLocation.latitude},${bestLocation.longitude}"
            } else {
                "GPS location abhi available nahi hai"
            }
        } catch (_: Exception) {
            "Location error"
        }
    }
}

fun sendDirectNotificationReply(context: Context, notif: CapturedNotification, replyText: String): Boolean {
    val action = notif.replyAction ?: return false
    val remoteInputs = action.remoteInputs ?: return false
    return try {
        val intent = Intent()
        val bundle = Bundle()
        for (ri: RemoteInput in remoteInputs) {
            bundle.putCharSequence(ri.resultKey, replyText)
        }
        RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)
        action.actionIntent.send(context, 0, intent)
        true
    } catch (_: Exception) {
        false
    }
}
