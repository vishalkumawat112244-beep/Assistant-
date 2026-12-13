package com.vishal.max

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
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
        var pendingTaskType: String = "" // "youtube_play", "whatsapp_send"

        @Volatile
        var pendingText: String = ""

        @Volatile
        var pendingTaskTimeMs: Long = 0L

        fun scheduleYouTubeAutoPlay() {
            pendingTaskType = "youtube_play"
            pendingText = ""
            pendingTaskTimeMs = System.currentTimeMillis()
        }

        fun scheduleWhatsAppSend(message: String) {
            pendingTaskType = "whatsapp_send"
            pendingText = message
            pendingTaskTimeMs = System.currentTimeMillis()
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastStepMs = 0L
    private var lastSnapshotNodes: List<AccessibilityNodeInfo> = emptyList()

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

    fun getCurrentPackageName(): String {
        return rootInActiveWindow?.packageName?.toString().orEmpty()
    }

    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    fun openNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    /**
     * Realme UI / ColorOS par 3-finger swipe up gesture se seedha Split Screen kholta hai
     */
    fun performThreeFingerSplitGesture(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()

        val startY = h * 0.72f
        val endY = h * 0.25f

        val p1 = Path().apply { moveTo(w * 0.25f, startY); lineTo(w * 0.25f, endY) }
        val p2 = Path().apply { moveTo(w * 0.50f, startY); lineTo(w * 0.50f, endY) }
        val p3 = Path().apply { moveTo(w * 0.75f, startY); lineTo(w * 0.75f, endY) }

        val s1 = GestureDescription.StrokeDescription(p1, 0L, 350L)
        val s2 = GestureDescription.StrokeDescription(p2, 0L, 350L)
        val s3 = GestureDescription.StrokeDescription(p3, 0L, 350L)

        val gesture = GestureDescription.Builder()
            .addStroke(s1)
            .addStroke(s2)
            .addStroke(s3)
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun performSwipeDirection(direction: String, customYFraction: Float = 0.55f): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val cy = (h * customYFraction).coerceIn(100f, h - 100f)

        val path = Path()
        when (direction.lowercase()) {
            "down", "neeche" -> {
                path.moveTo(w * 0.5f, h * 0.72f)
                path.lineTo(w * 0.5f, h * 0.28f)
            }
            "up", "upar" -> {
                path.moveTo(w * 0.5f, h * 0.28f)
                path.lineTo(w * 0.5f, h * 0.72f)
            }
            "left", "right_items" -> {
                path.moveTo(w * 0.86f, cy)
                path.lineTo(w * 0.14f, cy)
            }
            "right", "left_items" -> {
                path.moveTo(w * 0.14f, cy)
                path.lineTo(w * 0.86f, cy)
            }
            else -> {
                path.moveTo(w * 0.5f, h * 0.70f)
                path.lineTo(w * 0.5f, h * 0.30f)
            }
        }

        val stroke = GestureDescription.StrokeDescription(path, 0L, 320L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun tapAtCoordinates(x: Float, y: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        if (x <= 1f || y <= 1f) return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 95L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val task = pendingTaskType
        if (task.isEmpty()) return

        val now = System.currentTimeMillis()
        if (now - pendingTaskTimeMs > 18000L) {
            pendingTaskType = ""
            return
        }
        if (now - lastStepMs < 1100L) return

        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString().orEmpty()

        if (task == "youtube_play" && pkg.contains("youtube", ignoreCase = true)) {
            if (now - pendingTaskTimeMs < 1600L) return
            lastStepMs = now
            if (clickFirstRealYouTubeVideo(root)) {
                pendingTaskType = ""
            } else {
                performSwipeDirection("down")
            }
        } else if (task == "whatsapp_send" && pkg.contains("whatsapp", ignoreCase = true)) {
            if (now - pendingTaskTimeMs < 1100L) return
            lastStepMs = now
            if (performWhatsAppSend(root, pendingText)) {
                pendingTaskType = ""
            }
        }
    }

    private fun clickFirstRealYouTubeVideo(root: AccessibilityNodeInfo): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val desc = node.contentDescription?.toString().orEmpty()
            val lowerDesc = desc.lowercase()

            val isAd = lowerDesc.contains("sponsored") ||
                lowerDesc.contains("ad ·") ||
                lowerDesc.contains("visit site") ||
                lowerDesc.contains("install") ||
                lowerDesc.contains("shop now") ||
                lowerDesc.contains("google flow")

            val hasVideoDuration = lowerDesc.contains("minute") ||
                lowerDesc.contains("second") ||
                lowerDesc.contains("views") ||
                lowerDesc.contains("ago") ||
                Regex("\\b\\d{1,2}:\\d{2}\\b").containsMatchIn(lowerDesc)

            if (node.isClickable && desc.length > 20 && !isAd && hasVideoDuration &&
                !lowerDesc.contains("search") &&
                !lowerDesc.contains("voice") &&
                !lowerDesc.contains("navigate") &&
                !lowerDesc.contains("filter")
            ) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                if (r.centerX() > 0 && r.centerY() > 0) {
                    return tapAtCoordinates(r.centerX().toFloat(), r.centerY().toFloat())
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return false
    }

    // ==================== Autonomous Screen Observer (Node + Parent Context + Switch State) ====================
    fun captureSpatialScreenMap(): String {
        val root = rootInActiveWindow ?: return ""
        val dm = resources.displayMetrics
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectMeaningfulNodes(root, nodes)
        lastSnapshotNodes = nodes

        val sb = StringBuilder()
        sb.append("ScreenSize: ").append(dm.widthPixels).append("x").append(dm.heightPixels).append("\n")
        sb.append("ActiveApp: ").append(root.packageName ?: "unknown").append("\n")

        val rect = Rect()
        for (i in nodes.indices) {
            val n = nodes[i]
            n.getBoundsInScreen(rect)
            val cls = n.className?.toString()?.substringAfterLast('.') ?: "View"
            val t = n.text?.toString()?.trim().orEmpty()
            val d = n.contentDescription?.toString()?.trim().orEmpty()
            val childLabels = extractDirectChildText(n)

            val label = when {
                t.isNotEmpty() && d.isNotEmpty() && t != d -> "$t ($d)"
                t.isNotEmpty() -> t
                d.isNotEmpty() -> d
                childLabels.isNotEmpty() -> childLabels
                else -> ""
            }

            sb.append("[").append(i).append("] ")
                .append(cls)
                .append(" | label=\"").append(label.take(75)).append("\"")
                .append(" | center=(").append(rect.centerX()).append(",").append(rect.centerY()).append(")")
                .append(" | click=").append(n.isClickable)
                .append(" | edit=").append(n.isEditable)
            if (n.isCheckable || cls.contains("Switch", true) || cls.contains("CompoundButton", true)) {
                sb.append(" | switch_checked=").append(n.isChecked)
            }
            sb.append("\n")
        }
        return sb.toString()
    }

    private fun extractDirectChildText(node: AccessibilityNodeInfo): String {
        val parts = mutableListOf<String>()
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            val ct = c.text?.toString()?.trim().orEmpty()
            val cd = c.contentDescription?.toString()?.trim().orEmpty()
            if (ct.isNotEmpty()) parts.add(ct)
            else if (cd.isNotEmpty()) parts.add(cd)
        }
        return parts.joinToString(" ").trim()
    }

    /**
     * Har action mein pehle asli finger tap (tapAtCoordinates) aur node click dono try karta hai
     */
    fun executeVisionStep(op: String, nodeId: Int, text: String, x: Float, y: Float, swipeDir: String): Boolean {
        return when (op.lowercase()) {
            "click", "tap_xy" -> {
                val list = lastSnapshotNodes
                var targetX = x
                var targetY = y
                var clicked = false

                if (nodeId in list.indices) {
                    val node = list[nodeId]
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    if (r.centerX() > 0 && r.centerY() > 0) {
                        targetX = r.centerX().toFloat()
                        targetY = r.centerY().toFloat()
                    }
                    clicked = clickNodeOrParent(node)
                }

                // Realme UI switches aur custom icons par finger tap (dispatchGesture) sabse pakka kaam karta hai
                if (targetX > 0f && targetY > 0f) {
                    val tapped = tapAtCoordinates(targetX, targetY)
                    return clicked || tapped
                }
                clicked
            }
            "type" -> {
                val list = lastSnapshotNodes
                val targetNode = if (nodeId in list.indices) list[nodeId] else findEditText(rootInActiveWindow ?: return false)
                if (targetNode != null) {
                    val r = Rect()
                    targetNode.getBoundsInScreen(r)
                    if (r.centerX() > 0 && r.centerY() > 0) {
                        tapAtCoordinates(r.centerX().toFloat(), r.centerY().toFloat())
                    }
                    clickNodeOrParent(targetNode)
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                    }
                    targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                } else {
                    false
                }
            }
            "swipe" -> {
                val yFrac = if (y > 0f) (y / resources.displayMetrics.heightPixels.toFloat()) else 0.55f
                performSwipeDirection(swipeDir.ifBlank { "down" }, yFrac)
            }
            "back" -> goBack()
            "home" -> goHome()
            else -> false
        }
    }

    private fun collectMeaningfulNodes(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null || out.size >= 70) return
        val cls = node.className?.toString().orEmpty()
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        val isSwitch = node.isCheckable || cls.contains("Switch", true) || cls.contains("CompoundButton", true)
        val isUseful = node.isClickable || node.isEditable || node.isScrollable || isSwitch || t.isNotEmpty() || d.isNotEmpty()

        val rect = Rect()
        node.getBoundsInScreen(rect)
        val onScreen = rect.width() > 4 && rect.height() > 4 && rect.bottom > 0 && rect.right > 0

        if (isUseful && onScreen) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            collectMeaningfulNodes(node.getChild(i), out)
        }
    }

    fun readCurrentScreenText(): String {
        val root = rootInActiveWindow ?: return ""
        val lines = LinkedHashSet<String>()
        collectTextNodes(root, lines)
        return lines.take(32).joinToString(". ")
    }

    private fun collectTextNodes(node: AccessibilityNodeInfo?, out: MutableSet<String>) {
        if (node == null || out.size >= 32) return
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        if (t.length in 2..140) out.add(t)
        else if (d.length in 2..140) out.add(d)

        for (i in 0 until node.childCount) {
            collectTextNodes(node.getChild(i), out)
        }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var cur = node
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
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
