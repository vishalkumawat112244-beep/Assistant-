package com.vishal.max

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.delay

class MaxAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: MaxAccessibilityService? = null
    }

    @Volatile
    var activeAgent: MaxAgent? = null

    private var windowManager: WindowManager? = null
    private var trustedGlowView: EdgeGlowView? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        hideTrustedOverlay()
        activeAgent?.stopFlag = true
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    // Pinterest, Shopsy, Instagram, Chrome aadi kisi bhi app ke andar search icon dabakar text likhta hai aur Search submit karta hai!
    suspend fun searchInsideActiveApp(query: String): Boolean {
        val root1 = getActiveAppRoot() ?: return false

        // Step 1: Pehle dekho ki kya screen par EditText (search box) pehle se khula hai
        var editBox = findEditableNode(root1)
        if (editBox == null) {
            // Search icon ya "Search" likhe hue bar par tap karo
            val searchTrigger = findSearchButtonOrBar(root1)
            if (searchTrigger != null) {
                clickNodeOrCenter(searchTrigger)
            } else {
                // Bottom bar mein 2nd icon (Pinterest / Instagram search magnifying glass) par fallback tap
                val w = resources.displayMetrics.widthPixels
                val h = resources.displayMetrics.heightPixels
                tapScreenPoint(w * 0.30f, h * 0.96f)
            }
            delay(950L)
            val root2 = getActiveAppRoot() ?: return false
            editBox = findEditableNode(root2)
            if (editBox == null) {
                // Kuch apps (jaise Pinterest) mein Search tab kholne ke baad upar ek aur fake search bar hota hai
                val secondBar = findSearchButtonOrBar(root2)
                if (secondBar != null) {
                    clickNodeOrCenter(secondBar)
                    delay(850L)
                    val root3 = getActiveAppRoot() ?: return false
                    editBox = findEditableNode(root3)
                }
            }
        }

        if (editBox == null) return false

        // Step 2: Search box par focus karke text likho
        editBox.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        editBox.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        delay(250L)

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query)
        }
        editBox.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        delay(500L)

        // Step 3: Keyboard ka Search / Enter button dabao (IME_ACTION_SEARCH)
        if (Build.VERSION.SDK_INT >= 30) {
            editBox.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        delay(350L)

        // Step 4: Agar screen par "Search" suggestion ya keyboard search button dikhe to us par bhi tap karo
        val rootAfterType = getActiveAppRoot()
        if (rootAfterType != null) {
            val suggestion = findSearchSuggestionOrButton(rootAfterType, query)
            if (suggestion != null) {
                clickNodeOrCenter(suggestion)
                return true
            }
        }

        // Keyboard ke neeche-right corner par Search/Enter button ki position par fallback tap
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        tapScreenPoint(screenW * 0.91f, screenH * 0.94f)
        return true
    }

    private fun findEditableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (!node.isVisibleToUser) return null
        val cls = node.className?.toString().orEmpty()
        if (node.isEditable || cls.contains("EditText", ignoreCase = true)) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findEditableNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun findSearchButtonOrBar(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (!node.isVisibleToUser) return null
        val t = node.text?.toString()?.lowercase()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.lowercase()?.trim().orEmpty()
        val id = node.viewIdResourceName?.lowercase().orEmpty()

        if (t.contains("search") || d.contains("search") || id.contains("search")) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findSearchButtonOrBar(child)
            if (found != null) return found
        }
        return null
    }

    private fun findSearchSuggestionOrButton(node: AccessibilityNodeInfo, query: String): AccessibilityNodeInfo? {
        if (!node.isVisibleToUser) return null
        val cls = node.className?.toString().orEmpty()
        if (!node.isEditable && !cls.contains("EditText", ignoreCase = true)) {
            val t = node.text?.toString()?.lowercase()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.lowercase()?.trim().orEmpty()
            if (t == query.lowercase().trim() || d == "search" || t == "search") {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findSearchSuggestionOrButton(child, query)
            if (found != null) return found
        }
        return null
    }

    private fun clickNodeOrCenter(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        while (cur != null) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cur = cur.parent
        }
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.centerX() > 0 && r.centerY() > 0) {
            tapScreenPoint(r.centerX().toFloat(), r.centerY().toFloat())
            return true
        }
        return false
    }

    fun toggleFirstSwitchOnScreen(wantOn: Boolean): Boolean {
        val root = getActiveAppRoot() ?: return false
        val switchNode = findCheckableNode(root)
        if (switchNode != null) {
            val currentlyOn = switchNode.isChecked
            if (currentlyOn == wantOn) return true
            if (switchNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            var p = switchNode.parent
            while (p != null) {
                if (p.isClickable && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                p = p.parent
            }
            val r = Rect()
            switchNode.getBoundsInScreen(r)
            if (r.centerX() > 0 && r.centerY() > 0) {
                tapScreenPoint(r.centerX().toFloat(), r.centerY().toFloat())
                return true
            }
        }
        return false
    }

    private fun findCheckableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (!node.isVisibleToUser) return null
        val cls = node.className?.toString().orEmpty()
        if (node.isCheckable || cls.contains("Switch", ignoreCase = true)) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findCheckableNode(child)
            if (found != null) return found
        }
        return null
    }

    fun clickInstagramReelsTab(): Boolean {
        val root = getActiveAppRoot() ?: return false
        val reelsNode = findNodeByDescOrText(root, "reels")
        if (reelsNode != null && clickNodeOrCenter(reelsNode)) {
            return true
        }
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        tapScreenPoint(screenW * 0.70f, screenH * 0.96f)
        return true
    }

    fun clickPlayStoreInstallButton(): Boolean {
        val root = getActiveAppRoot() ?: return false
        val installNode = findNodeByDescOrText(root, "install")
        if (installNode != null) {
            return clickNodeOrCenter(installNode)
        }
        return false
    }

    private fun findNodeByDescOrText(node: AccessibilityNodeInfo, targetLower: String): AccessibilityNodeInfo? {
        if (!node.isVisibleToUser) return null
        val t = node.text?.toString()?.lowercase()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.lowercase()?.trim().orEmpty()
        if (t == targetLower || d == targetLower || d.startsWith("$targetLower ")) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findNodeByDescOrText(child, targetLower)
            if (found != null) return found
        }
        return null
    }

    fun clickFirstYouTubeVideo(): Boolean {
        val root = getActiveAppRoot() ?: return false
        val screenH = resources.displayMetrics.heightPixels
        val screenW = resources.displayMetrics.widthPixels

        val candidate = findBestVideoNode(root, screenH)
        if (candidate != null) {
            return clickNodeOrCenter(candidate)
        }

        tapScreenPoint(screenW * 0.5f, screenH * 0.45f)
        return true
    }

    private fun findBestVideoNode(node: AccessibilityNodeInfo, screenH: Int): AccessibilityNodeInfo? {
        if (!node.isVisibleToUser) return null
        val r = Rect()
        node.getBoundsInScreen(r)

        if (r.top > (screenH * 0.25f).toInt() && r.bottom < (screenH * 0.85f).toInt() && r.height() > 140) {
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val txt = node.text?.toString()?.lowercase().orEmpty()
            val combined = "$desc $txt"

            val isAdOrChip = combined.contains("sponsored") ||
                combined.contains("ad ·") ||
                combined.contains("install") ||
                combined.contains("filters") ||
                combined.contains("all")

            val looksLikeVideo = combined.contains("views") ||
                combined.contains("ago") ||
                combined.contains("minute") ||
                combined.contains("second") ||
                combined.length > 25

            if (!isAdOrChip && looksLikeVideo) {
                return node
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findBestVideoNode(child, screenH)
            if (found != null) return found
        }
        return null
    }

    private fun tapScreenPoint(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    fun executeSingle(goal: String, brain: MaxBrain, maxSteps: Int = 6): AgentResult {
        val agent = MaxAgent(this) { prompt ->
            brain.askAgentJson(prompt)
        }
        agent.setOverlayPassThrough = { passThrough ->
            setGlowTouchable(!passThrough)
        }
        activeAgent = agent
        return try {
            agent.run(goal, maxSteps)
        } finally {
            activeAgent = null
        }
    }

    fun readVisibleScreenText(): String {
        val root = getActiveAppRoot() ?: return ""
        val sb = StringBuilder()
        collectTextNodes(root, sb)
        return sb.toString().trim()
    }

    private fun getActiveAppRoot(): AccessibilityNodeInfo? {
        var fallback: AccessibilityNodeInfo? = null
        for (w in windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val r = w.root ?: continue
            if (r.packageName?.toString() == packageName) continue
            if (w.isActive) return r
            if (fallback == null) fallback = r
        }
        return fallback ?: rootInActiveWindow
    }

    private fun collectTextNodes(node: AccessibilityNodeInfo, sb: StringBuilder) {
        if (sb.length >= 1600) return
        if (node.isVisibleToUser && !node.isPassword) {
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            if (t.isNotEmpty()) {
                sb.append(t).append(" | ")
            } else if (d.isNotEmpty()) {
                sb.append(d).append(" | ")
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            if (child != null) collectTextNodes(child, sb)
        }
    }

    fun showTrustedOverlay(thinking: Boolean = false) {
        val wm = windowManager ?: return
        val existing = trustedGlowView
        if (existing != null) {
            existing.isThinking = thinking
            existing.invalidate()
            return
        }

        val d = resources.displayMetrics.density
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            (110f * d).toInt(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL

        val gv = EdgeGlowView(this)
        gv.isThinking = thinking
        gv.setOnClickListener {
            activeAgent?.stopFlag = true
            MaxService.lastDebugStatus.value = "Capsule tap: Kaam wahin rok diya"
            hideTrustedOverlay()
        }
        try {
            wm.addView(gv, lp)
            trustedGlowView = gv
        } catch (_: Exception) {
        }
    }

    fun hideTrustedOverlay() {
        val gv = trustedGlowView ?: return
        try {
            windowManager?.removeView(gv)
        } catch (_: Exception) {
        }
        trustedGlowView = null
    }

    private fun setGlowTouchable(touchable: Boolean) {
        val gv = trustedGlowView ?: return
        val wm = windowManager ?: return
        try {
            val lp = gv.layoutParams as? WindowManager.LayoutParams ?: return
            lp.flags = if (touchable) {
                lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            } else {
                lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            wm.updateViewLayout(gv, lp)
        } catch (_: Exception) {
        }
    }
}
