package com.vishal.max

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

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

    // Instagram khulne ke baad bottom bar ke Reels tab par direct click karta hai
    fun clickInstagramReelsTab(): Boolean {
        val root = getActiveAppRoot() ?: return false
        val reelsNode = findNodeByDescOrText(root, "reels")
        if (reelsNode != null) {
            var cur: AccessibilityNodeInfo? = reelsNode
            while (cur != null) {
                if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
                cur = cur.parent
            }
            val r = Rect()
            reelsNode.getBoundsInScreen(r)
            if (r.centerX() > 0 && r.centerY() > 0) {
                tapScreenPoint(r.centerX().toFloat(), r.centerY().toFloat())
                return true
            }
        }
        // Fallback: Instagram bottom bar mein 4th icon (Reels) ki exact position
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        tapScreenPoint(screenW * 0.70f, screenH * 0.96f)
        return true
    }

    // Play Store search page par pehle result ke Install button par direct click karta hai
    fun clickPlayStoreInstallButton(): Boolean {
        val root = getActiveAppRoot() ?: return false
        val installNode = findNodeByDescOrText(root, "install")
        if (installNode != null) {
            var cur: AccessibilityNodeInfo? = installNode
            while (cur != null) {
                if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
                cur = cur.parent
            }
            val r = Rect()
            installNode.getBoundsInScreen(r)
            if (r.centerX() > 0 && r.centerY() > 0) {
                tapScreenPoint(r.centerX().toFloat(), r.centerY().toFloat())
                return true
            }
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
            var cur: AccessibilityNodeInfo? = candidate
            while (cur != null) {
                if (cur.isClickable) {
                    if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                }
                cur = cur.parent
            }
            val r = Rect()
            candidate.getBoundsInScreen(r)
            if (r.centerX() > 0 && r.centerY() > 0) {
                tapScreenPoint(r.centerX().toFloat(), r.centerY().toFloat())
                return true
            }
        }

        tapScreenPoint(screenW * 0.5f, screenH * 0.34f)
        return true
    }

    private fun findBestVideoNode(node: AccessibilityNodeInfo, screenH: Int): AccessibilityNodeInfo? {
        if (!node.isVisibleToUser) return null
        val r = Rect()
        node.getBoundsInScreen(r)

        if (r.top > (screenH * 0.23f).toInt() && r.bottom < (screenH * 0.78f).toInt() && r.height() > 120) {
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val txt = node.text?.toString()?.lowercase().orEmpty()
            val combined = "$desc $txt"

            val isAdOrChip = combined.contains("sponsored") ||
                combined.contains("ad ·") ||
                combined.contains("shorts") ||
                combined.contains("filters") ||
                combined.contains("all")

            if (!isAdOrChip && (node.isClickable || combined.length > 15)) {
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
        // Capsule par click karne par chalta hua kaam wahin ruk jaayega (service band nahi hogi!)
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
            // Chalte hue agent aur bolne ko wahin rok do, lekin background service chalu rakho
            activeAgent?.stopFlag = true
            MaxService.lastDebugStatus.value = "Capsule tap: Kaam wahin rok diya (Hey Siri chalu hai)"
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
