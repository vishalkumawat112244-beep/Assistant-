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
        var pendingTaskType: String = "" // "whatsapp_send"

        @Volatile
        var pendingText: String = ""

        @Volatile
        var pendingTaskTimeMs: Long = 0L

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

    fun performSwipeDirection(direction: String, customYFraction: Float = 0.55f): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val cy = (h * customYFraction).coerceIn(100f, h - 100f)

        val path = Path()
        when (direction.lowercase()) {
            "down", "neeche" -> {
                path.moveTo(w * 0.5f, h * 0.74f)
                path.lineTo(w * 0.5f, h * 0.26f)
            }
            "up", "upar" -> {
                path.moveTo(w * 0.5f, h * 0.26f)
                path.lineTo(w * 0.5f, h * 0.74f)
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
                path.moveTo(w * 0.5f, h * 0.72f)
                path.lineTo(w * 0.5f, h * 0.28f)
            }
        }

        val stroke = GestureDescription.StrokeDescription(path, 0L, 280L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun tapAtCoordinates(x: Float, y: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        if (x <= 1f || y <= 1f) return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 80L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    /**
     * Settings screen par kisi bhi label (jaise "Bluetooth" ya "Wi-Fi") ke right-side switch par seedha finger tap karta hai
     */
    fun toggleSettingSwitchByLabel(labelQuery: String, wantOn: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val dm = resources.displayMetrics
        val switchX = dm.widthPixels * 0.88f
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)

        var labelCenterY = -1f
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            val combined = "$t $d".lowercase()

            if (node.isCheckable || node.className?.toString()?.contains("Switch", true) == true) {
                if (node.isChecked == wantOn) {
                    return true // Pehle se desired state mein hai
                }
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.centerX() > 0 && r.centerY() > 0) {
                    return tapAtCoordinates(r.centerX().toFloat(), r.centerY().toFloat())
                }
            }

            if (combined.contains(labelQuery.lowercase())) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.centerY() > 80) {
                    labelCenterY = r.centerY().toFloat()
                }
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }

        if (labelCenterY > 80f) {
            return tapAtCoordinates(switchX, labelCenterY)
        }
        return false
    }

    /**
     * YouTube search screen par Sponsored Ads ko skip karke pehle asli video par tap karta hai
     */
    fun clickRealYouTubeVideoOrScroll(): String {
        val root = rootInActiveWindow ?: return "no_root"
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
                lowerDesc.contains("amazon music") ||
                lowerDesc.contains("google flow")

            val hasVideoDuration = lowerDesc.contains("minute") ||
                lowerDesc.contains("second") ||
                lowerDesc.contains("views") ||
                lowerDesc.contains("ago") ||
                Regex("\\b\\d{1,2}:\\d{2}\\b").containsMatchIn(lowerDesc)

            if (desc.length > 20 && !isAd && hasVideoDuration &&
                !lowerDesc.contains("search") &&
                !lowerDesc.contains("voice") &&
                !lowerDesc.contains("navigate") &&
                !lowerDesc.contains("filter")
            ) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.centerY() > 160 && r.centerY() < resources.displayMetrics.heightPixels - 140) {
                    val clicked = clickNodeOrParent(node)
                    val tapped = tapAtCoordinates(r.centerX().toFloat(), r.centerY().toFloat())
                    if (clicked || tapped) return "played"
                }
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }

        performSwipeDirection("down")
        return "scrolled"
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val task = pendingTaskType
        if (task.isEmpty()) return

        val now = System.currentTimeMillis()
        if (now - pendingTaskTimeMs > 15000L) {
            pendingTaskType = ""
            return
        }
        if (now - lastStepMs < 900L) return

        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString().orEmpty()

        if (task == "whatsapp_send" && pkg.contains("whatsapp", ignoreCase = true)) {
            if (now - pendingTaskTimeMs < 900L) return
            lastStepMs = now
            if (performWhatsAppSend(root, pendingText)) {
                pendingTaskType = ""
            }
        }
    }

    // ==================== Universal Screen Observer (With Password Protection) ====================
    fun captureSpatialScreenMap(): String {
        val root = rootInActiveWindow ?: return ""
        val dm = resources.displayMetrics
        val h = dm.heightPixels
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectMeaningfulNodes(root, nodes)
        lastSnapshotNodes = nodes

        val sb = StringBuilder()
        sb.append("ScreenSize: ").append(dm.widthPixels).append("x").append(h).append("\n")
        sb.append("ActiveApp: ").append(root.packageName ?: "unknown").append("\n")

        val rect = Rect()
        for (i in nodes.indices) {
            val n = nodes[i]
            n.getBoundsInScreen(rect)
            val cls = n.className?.toString()?.substringAfterLast('.') ?: "View"

            // Security Rule: Password fields ko mask rakho
            val isPassword = n.isPassword
            val t = if (isPassword) "[PASSWORD_HIDDEN]" else n.text?.toString()?.trim().orEmpty()
            val d = if (isPassword) "[PASSWORD_HIDDEN]" else n.contentDescription?.toString()?.trim().orEmpty()
            val viewId = n.viewIdResourceName?.substringAfterLast('/')?.trim().orEmpty()
            val childLabels = if (isPassword) "" else extractDirectChildText(n)

            val label = when {
                t.isNotEmpty() && d.isNotEmpty() && t != d -> "$t ($d)"
                t.isNotEmpty() -> t
                d.isNotEmpty() -> d
                childLabels.isNotEmpty() -> childLabels
                viewId.isNotEmpty() -> "icon:$viewId"
                else -> ""
            }

            val zone = when {
                rect.centerY() < h * 0.16 -> "top-bar"
                rect.centerY() > h * 0.86 -> "bottom-bar"
                else -> "middle"
            }

            sb.append("[").append(i).append("] ")
                .append(cls)
                .append(" | zone=").append(zone)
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
            if (c.isPassword) continue
            val ct = c.text?.toString()?.trim().orEmpty()
            val cd = c.contentDescription?.toString()?.trim().orEmpty()
            if (ct.isNotEmpty()) parts.add(ct)
            else if (cd.isNotEmpty()) parts.add(cd)
        }
        return parts.joinToString(" ").trim()
    }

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
                    if (targetX <= 1f && r.centerX() > 0) targetX = r.centerX().toFloat()
                    if (targetY <= 1f && r.centerY() > 0) targetY = r.centerY().toFloat()
                    clicked = clickNodeOrParent(node)
                }

                if (targetX > 1f && targetY > 1f) {
                    val tapped = tapAtCoordinates(targetX, targetY)
                    return clicked || tapped
                }
                clicked
            }
            "type" -> {
                val list = lastSnapshotNodes
                val targetNode = if (nodeId in list.indices) list[nodeId] else findEditText(rootInActiveWindow ?: return false)
                if (targetNode != null && !targetNode.isPassword) {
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
        if (node == null || out.size >= 80) return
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
        if (!node.isPassword) {
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            if (t.length in 2..140) out.add(t)
            else if (d.length in 2..140) out.add(d)
        }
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
            }, 500L)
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
