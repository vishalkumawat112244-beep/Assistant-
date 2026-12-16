package com.vishal.max

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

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

        latestNotification = CapturedNotification(
            packageName = pkg,
            appLabel = appLabel,
            sender = title.ifBlank { appLabel },
            message = text,
            timestamp = System.currentTimeMillis(),
            replyAction = replyAct
        )
    }
}

fun sendDirectNotificationReply(notif: CapturedNotification, replyText: String): Boolean {
    val action = notif.replyAction ?: return false
    val remoteInputs = action.remoteInputs ?: return false
    return try {
        val intent = Intent()
        val bundle = Bundle()
        for (ri: RemoteInput in remoteInputs) {
            bundle.putCharSequence(ri.resultKey, replyText)
        }
        RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)
        action.actionIntent.send(null, 0, intent)
        true
    } catch (_: Exception) {
        false
    }
}
