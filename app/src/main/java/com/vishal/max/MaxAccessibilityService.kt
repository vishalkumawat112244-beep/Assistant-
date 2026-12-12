package com.vishal.max

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class MaxAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: MaxAccessibilityService? = null

        @Volatile
        var pendingTaskType: String = "" // "youtube_play" or "whatsapp_send"

        @Volatile
        var pendingMessageText: String = ""

        @Volatile
        var pendingTaskTimeMs: Long = 0L

        fun scheduleYouTubeAutoPlay() {
            pendingTaskType = "youtube_play"
            pendingMessageText = ""
            pendingTaskTimeMs = System.currentTimeMillis()
        }

        fun scheduleWhatsAppSend(message: String) {
            pendingTaskType = "whatsapp_send"
            pendingMessageText = message
            pendingTaskTimeMs = System.currentTimeMillis()
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastStepMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        if (instance == this) instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val task = pendingTaskType
        if (task.isEmpty()) return

        val now = System.currentTimeMillis()
        // 15 second ke andar task complete karo, warna expire
        if (now - pendingTaskTimeMs > 15000L) {
            pendingTaskType = ""
            return
        }
        if (now - lastStepMs < 900L) return

        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString().orEmpty()

        if (task == "youtube_play" && pkg.contains("youtube", ignoreCase = true)) {
            if (now - pendingTaskTimeMs < 1400L) return
            lastStepMs = now
            if (clickFirstYouTubeVideo(root)) {
                pendingTaskType = ""
            }
        } else if (task == "whatsapp_send" && pkg.contains("whatsapp", ignoreCase = true)) {
            if (now - pendingTaskTimeMs < 1200L) return
            lastStepMs = now
            if (performWhatsAppSend(root, pendingMessageText)) {
                pendingTaskType = ""
            }
        }
    }

    fun readCurrentScreenText(): String {
        val root = rootInActiveWindow ?: return ""
        val lines = LinkedHashSet<String>()
        collectTextNodes(root, lines)
        return lines.take(25).joinToString(". ")
    }

    private fun collectTextNodes(node: AccessibilityNodeInfo?, out: MutableSet<String>) {
        if (node == null || out.size >= 25) return
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        if (t.length in 2..120) out.add(t)
        else if (d.length in 2..120) out.add(d)

        for (i in 0 until node.childCount) {
            collectTextNodes(node.getChild(i), out)
        }
    }

    private fun clickFirstYouTubeVideo(root: AccessibilityNodeInfo): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val desc = node.contentDescription?.toString().orEmpty()
            // YouTube video cards usually have duration/views/channel in contentDescription
            if (node.isClickable && desc.length > 25 &&
                !desc.contains("Search", ignoreCase = true) &&
                !desc.contains("Voice", ignoreCase = true) &&
                !desc.contains("Navigate", ignoreCase = true) &&
                !desc.contains("Filter", ignoreCase = true)
            ) {
                return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return false
    }

    private fun performWhatsAppSend(root: AccessibilityNodeInfo, msg: String): Boolean {
        // 1. Pehle Send button dekho (agar message pehle se pre-filled hai)
        val sendBtn = findSendButton(root)
        if (sendBtn != null) {
            return sendBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }

        // 2. Warna message EditText box dhoondh kar text type karo
        val editBox = findEditText(root)
        if (editBox != null && msg.isNotBlank()) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, msg)
            }
            editBox.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            editBox.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

            handler.postDelayed({
                val freshRoot = rootInActiveWindow ?: return@postDelayed
                findSendButton(freshRoot)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }, 600L)
            return true
        }
        return false
    }

    private fun findSendButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val desc = node.contentDescription?.toString().orEmpty()
            val id = node.viewIdResourceName.orEmpty()
            if (node.isClickable && (desc.equals("Send", ignoreCase = true) || id.endsWith(":id/send"))) {
                return node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun findEditText(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val cls = node.className?.toString().orEmpty()
            if (cls.contains("EditText") && node.isEditable) {
                return node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }
}
