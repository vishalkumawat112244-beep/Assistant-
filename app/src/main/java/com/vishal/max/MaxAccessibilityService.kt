package com.vishal.max

import android.accessibilityservice.AccessibilityService
import android.os.Build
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
        var pendingTaskType: String = "" // "youtube_play", "whatsapp_send", "whatsapp_status", "instagram_follow"

        @Volatile
        var pendingText: String = ""

        @Volatile
        var pendingTaskTimeMs: Long = 0L

        @Volatile
        var taskStage: Int = 0

        fun scheduleYouTubeAutoPlay() {
            pendingTaskType = "youtube_play"
            pendingText = ""
            taskStage = 0
            pendingTaskTimeMs = System.currentTimeMillis()
        }

        fun scheduleWhatsAppSend(message: String) {
            pendingTaskType = "whatsapp_send"
            pendingText = message
            taskStage = 0
            pendingTaskTimeMs = System.currentTimeMillis()
        }

        fun scheduleWhatsAppStatusPost() {
            pendingTaskType = "whatsapp_status"
            pendingText = ""
            taskStage = 0
            pendingTaskTimeMs = System.currentTimeMillis()
        }

        fun scheduleInstagramFollow(username: String) {
            pendingTaskType = "instagram_follow"
            pendingText = username
            taskStage = 0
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

    fun triggerSplitScreen(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
        } else {
            false
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val task = pendingTaskType
        if (task.isEmpty()) return

        val now = System.currentTimeMillis()
        if (now - pendingTaskTimeMs > 18000L) {
            pendingTaskType = ""
            return
        }
        if (now - lastStepMs < 950L) return

        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString().orEmpty()

        when (task) {
            "youtube_play" -> {
                if (pkg.contains("youtube", ignoreCase = true) && now - pendingTaskTimeMs > 1400L) {
                    lastStepMs = now
                    if (clickFirstYouTubeVideo(root)) {
                        pendingTaskType = ""
                    }
                }
            }
            "whatsapp_send" -> {
                if (pkg.contains("whatsapp", ignoreCase = true) && now - pendingTaskTimeMs > 1100L) {
                    lastStepMs = now
                    if (performWhatsAppSend(root, pendingText)) {
                        pendingTaskType = ""
                    }
                }
            }
            "whatsapp_status" -> {
                lastStepMs = now
                handleWhatsAppStatusFlow(root, pkg)
            }
            "instagram_follow" -> {
                if (pkg.contains("instagram", ignoreCase = true)) {
                    lastStepMs = now
                    handleInstagramFollowFlow(root, pendingText)
                }
            }
        }
    }

    // ==================== 1. WhatsApp Status Auto-Post Flow ====================
    private fun handleWhatsAppStatusFlow(root: AccessibilityNodeInfo, pkg: String) {
        if (!pkg.contains("whatsapp", ignoreCase = true)) {
            // Stage 0: Gallery / Photos par Share button dabao
            val shareBtn = findNodeByTextOrDesc(root, listOf("Share", "शेयर", "Send"))
            if (shareBtn != null) {
                clickNodeOrParent(shareBtn)
                taskStage = 1
                return
            }
            // Stage 1: Share sheet mein WhatsApp par tap karo
            val waOption = findNodeByTextOrDesc(root, listOf("WhatsApp"))
            if (waOption != null) {
                clickNodeOrParent(waOption)
                taskStage = 2
            }
        } else {
            // WhatsApp khul chuka hai -> "My status" par tap karo
            val myStatus = findNodeByTextOrDesc(root, listOf("My status", "मेरा स्टेटस", "Status"))
            if (myStatus != null) {
                clickNodeOrParent(myStatus)
                handler.postDelayed({
                    val fresh = rootInActiveWindow ?: return@postDelayed
                    val send = findSendButton(fresh) ?: findNodeByTextOrDesc(fresh, listOf("Send", "Next", "भेजें"))
                    if (send != null) {
                        clickNodeOrParent(send)
                    }
                }, 900L)
                pendingTaskType = ""
                return
            }
            val sendBtn = findSendButton(root)
            if (sendBtn != null) {
                clickNodeOrParent(sendBtn)
                pendingTaskType = ""
            }
        }
    }

    // ==================== 2. Instagram Search & Follow Flow ====================
    private fun handleInstagramFollowFlow(root: AccessibilityNodeInfo, query: String) {
        when (taskStage) {
            0 -> {
                // Bottom bar mein Search / Explore tab dabao
                val searchTab = findNodeByTextOrDesc(root, listOf("Search and explore", "Search", "Explore"))
                if (searchTab != null) {
                    clickNodeOrParent(searchTab)
                    taskStage = 1
                }
            }
            1 -> {
                // Search EditText box dhoondho ya tap karo
                val edit = findEditText(root)
                if (edit != null) {
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query)
                    }
                    edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    taskStage = 2
                } else {
                    val searchBar = findNodeByTextOrDesc(root, listOf("Search"))
                    if (searchBar != null) clickNodeOrParent(searchBar)
                }
            }
            2 -> {
                // Search results mein pehle matching user par tap karo
                val firstWord = query.split(" ").firstOrNull().orEmpty()
                val userNode = findNodeByTextOrDesc(root, listOf(query, firstWord))
                if (userNode != null && !userNode.className.toString().contains("EditText")) {
                    clickNodeOrParent(userNode)
                    taskStage = 3
                }
            }
            3 -> {
                // Profile page par "Follow" button par tap karo
                val followBtn = findNodeByTextOrDesc(root, listOf("Follow", "फ़ॉलो करें"))
                if (followBtn != null) {
                    val txt = followBtn.text?.toString().orEmpty()
                    if (!txt.equals("Following", ignoreCase = true) && !txt.equals("Requested", ignoreCase = true)) {
                        clickNodeOrParent(followBtn)
                    }
                    pendingTaskType = ""
                }
            }
        }
    }

    // ==================== 3. Universal AI Screen Agent (Koi Bhi App) ====================
    private var lastSnapshotNodes: List<AccessibilityNodeInfo> = emptyList()

    fun captureInteractiveScreenSnapshot(): String {
        val root = rootInActiveWindow ?: return ""
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectInteractiveNodes(root, nodes)
        lastSnapshotNodes = nodes

        val sb = StringBuilder()
        sb.append("App: ").append(root.packageName ?: "unknown").append("\n")
        for (i in nodes.indices) {
            val n = nodes[i]
            val cls = n.className?.toString()?.substringAfterLast('.') ?: "View"
            val t = n.text?.toString()?.trim().orEmpty()
            val d = n.contentDescription?.toString()?.trim().orEmpty()
            val label = if (t.isNotEmpty()) t else d
            sb.append("[").append(i).append("] ")
                .append(cls)
                .append(" | text=\"").append(label.take(60)).append("\"")
                .append(" | editable=").append(n.isEditable)
                .append(" | clickable=").append(n.isClickable)
                .append("\n")
        }
        return sb.toString()
    }

    fun executeSnapshotAction(op: String, nodeId: Int, text: String): Boolean {
        if (op == "back") {
            return performGlobalAction(GLOBAL_ACTION_BACK)
        }
        val list = lastSnapshotNodes
        if (nodeId < 0 || nodeId >= list.size) return false
        val node = list[nodeId]

        return when (op) {
            "click" -> clickNodeOrParent(node)
            "type" -> {
                clickNodeOrParent(node)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }
            else -> false
        }
    }

    private fun collectInteractiveNodes(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null || out.size >= 45) return
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        if ((node.isClickable || node.isEditable) && (t.isNotEmpty() || d.isNotEmpty() || node.isEditable)) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            collectInteractiveNodes(node.getChild(i), out)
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

    private fun findNodeByTextOrDesc(root: AccessibilityNodeInfo, keywords: List<String>): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            for (kw in keywords) {
                if (kw.isNotBlank() && (t.contains(kw, ignoreCase = true) || d.contains(kw, ignoreCase = true))) {
                    return node
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var cur = node
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
    }

    private fun clickFirstYouTubeVideo(root: AccessibilityNodeInfo): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val desc = node.contentDescription?.toString().orEmpty()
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
        val sendBtn = findSendButton(root)
        if (sendBtn != null) {
            return sendBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }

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
