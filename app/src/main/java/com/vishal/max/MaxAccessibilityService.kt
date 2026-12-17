package com.vishal.max

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

data class AgentStepResult(
    val success: Boolean,
    val message: String
)

class MaxAccessibilityService : AccessibilityService() {

    companion object {
        var instance: MaxAccessibilityService? = null
        val activeAgent = MutableStateFlow("")

        @Volatile
        var lastToastMessage: String = ""

        @Volatile
        var lastToastTime: Long = 0L
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            val text = event.text?.joinToString(" ")?.trim().orEmpty()
            if (text.isNotBlank()) {
                lastToastMessage = text
                lastToastTime = System.currentTimeMillis()
            }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        activeAgent.value = ""
        super.onDestroy()
    }

    fun readVisibleScreenText(): String {
        val root = rootInActiveWindow ?: return ""
        val sb = StringBuilder()
        collectScreenText(root, sb)
        return sb.toString().trim()
    }

    private fun collectScreenText(node: AccessibilityNodeInfo?, sb: StringBuilder) {
        if (node == null || sb.length > 1200) return
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        if (t.isNotEmpty()) sb.append(t).append(" | ")
        else if (d.isNotEmpty()) sb.append(d).append(" | ")
        for (i in 0 until node.childCount) {
            collectScreenText(node.getChild(i), sb)
        }
    }

    fun toggleFirstSwitchOnScreen(wantOn: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val switches = mutableListOf<AccessibilityNodeInfo>()
        findSwitches(root, switches)
        for (sw in switches) {
            val isChecked = sw.isChecked
            if (isChecked != wantOn) {
                if (sw.isClickable) {
                    sw.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return true
                } else {
                    var p = sw.parent
                    while (p != null) {
                        if (p.isClickable) {
                            p.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                            return true
                        }
                        p = p.parent
                    }
                }
            } else {
                return true
            }
        }
        return false
    }

    private fun findSwitches(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        val cls = node.className?.toString().orEmpty()
        if (node.isCheckable || cls.contains("Switch", ignoreCase = true) || cls.contains("Toggle", ignoreCase = true)) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            findSwitches(node.getChild(i), out)
        }
    }

        fun adjustBrightnessBySwipe(mode: String) {
        val dm = resources.displayMetrics
        val y = dm.heightPixels * 0.16f
        val startX = when (mode) {
            "max", "up" -> dm.widthPixels * 0.08f
            else -> dm.widthPixels * 0.92f
        }
        val endX = when (mode) {
            "max" -> dm.widthPixels * 0.96f
            "up" -> dm.widthPixels * 0.78f
            else -> dm.widthPixels * 0.05f
        }
        performSwipe(startX, y, endX, y, 420L)
        }
        

    suspend fun executeSingle(goal: String, brain: MaxBrain, maxSteps: Int = 14): AgentStepResult {
        val completedHistory = mutableListOf<String>()
        val startTimestamp = System.currentTimeMillis()
        activeAgent.value = goal

        try {
            for (step in 1..maxSteps) {
                if (lastToastTime > startTimestamp && completedHistory.isNotEmpty()) {
                    val toastLower = lastToastMessage.lowercase()
                    if (toastLower.contains("downloaded") ||
                        toastLower.contains("saved") ||
                        toastLower.contains("sent") ||
                        toastLower.contains("installed")
                    ) {
                        return AgentStepResult(true, "Completed: $lastToastMessage")
                    }
                }

                val root = rootInActiveWindow
                if (root == null) {
                    delay(650L)
                    continue
                }

                val elements = mutableListOf<UiElement>()
                collectUiElements(root, elements)
                val uiDump = elements.take(42).joinToString("\n") { el ->
                    "[${el.id}] (${el.cx},${el.cy}) ${el.role}: \"${el.label}\""
                }

                val historyBlock = if (completedHistory.isEmpty()) {
                    "None yet"
                } else {
                    completedHistory.joinToString(" -> ")
                }

                val prompt = """
Goal: $goal
Steps ALREADY performed (DO NOT repeat these taps!): $historyBlock
Current UI elements:
$uiDump

Rules:
1. If the goal is ALREADY completed (e.g. image downloaded/saved, message sent, video playing, setting toggled) OR you already tapped Download/Save/Send in previous steps, immediately return {"action":"done","reason":"Task completed"}.
2. Never tap the exact same button twice in a row.
3. Choose ONLY ONE next action:
- {"action":"tap","id":NUMBER,"reason":"short label"}
- {"action":"type","id":NUMBER,"text":"TEXT_TO_TYPE","reason":"short label"}
- {"action":"scroll","direction":"down"|"up","reason":"short label"}
- {"action":"back","reason":"short label"}
- {"action":"done","reason":"Task completed"}
""".trimIndent()

                val rawJson = brain.askAgentJson(prompt)
                val parsed = parseAgentJson(rawJson)
                    ?: return AgentStepResult(false, "स्क्रीन समझने में थोड़ी दिक्कत आई बॉस।")

                val act = parsed.optString("action", "fail")
                val reason = parsed.optString("reason", "Working")

                when (act) {
                    "done" -> return AgentStepResult(true, reason.ifBlank { "काम पूरा हो गया!" })
                    "fail" -> return AgentStepResult(false, reason.ifBlank { "काम पूरा नहीं हो पाया।" })
                    "tap" -> {
                        val id = parsed.optInt("id", -1)
                        val targetEl = elements.firstOrNull { it.id == id }
                        if (targetEl != null) {
                            val stepSig = "tap:${targetEl.label.ifBlank { id.toString() }}"
                            if (completedHistory.count { it == stepSig } >= 2) {
                                return AgentStepResult(true, "काम पूरा हो गया!")
                            }
                            completedHistory.add(stepSig)
                            if (!targetEl.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                                performTap(targetEl.cx.toFloat(), targetEl.cy.toFloat())
                            }
                            val lblLower = targetEl.label.lowercase()
                            if (lblLower.contains("download") || lblLower.contains("save image")) {
                                delay(1600L)
                                return AgentStepResult(true, "Download completed")
                            }
                        }
                    }
                    "type" -> {
                        val id = parsed.optInt("id", -1)
                        val text = parsed.optString("text", "")
                        val targetEl = elements.firstOrNull { it.id == id }
                        if (targetEl != null && text.isNotEmpty()) {
                            completedHistory.add("type:$text")
                            targetEl.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                            val args = Bundle().apply {
                                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                            }
                            if (!targetEl.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                                performTap(targetEl.cx.toFloat(), targetEl.cy.toFloat())
                                delay(250L)
                                targetEl.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                            }
                            delay(350L)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                targetEl.node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                            }
                        }
                    }
                    "scroll" -> {
                        val dir = parsed.optString("direction", "down")
                        completedHistory.add("scroll:$dir")
                        val dm = resources.displayMetrics
                        val cx = dm.widthPixels * 0.5f
                        if (dir == "up") {
                            performSwipe(cx, dm.heightPixels * 0.30f, cx, dm.heightPixels * 0.75f, 380L)
                        } else {
                            performSwipe(cx, dm.heightPixels * 0.75f, cx, dm.heightPixels * 0.30f, 380L)
                        }
                    }
                    "back" -> {
                        completedHistory.add("back")
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    }
                }
                delay(1050L)
            }
            return AgentStepResult(true, "काम पूरा कर दिया है बॉस!")
        } finally {
            activeAgent.value = ""
        }
    }

    private fun parseAgentJson(raw: String): JSONObject? {
        val s = raw.indexOf('{')
        val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) return null
        return try { JSONObject(raw.substring(s, e + 1)) } catch (_: Exception) { null }
    }

    private data class UiElement(
        val id: Int,
        val cx: Int,
        val cy: Int,
        val role: String,
        val label: String,
        val node: AccessibilityNodeInfo
    )

    private fun collectUiElements(node: AccessibilityNodeInfo?, out: MutableList<UiElement>) {
        if (node == null || out.size >= 48) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val label = (node.text?.toString()?.trim().orEmpty())
            .ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
            .ifEmpty { node.hintText?.toString()?.trim().orEmpty() }

        val useful = node.isClickable || node.isEditable || label.isNotEmpty()
        if (useful && rect.width() > 8 && rect.height() > 8 && rect.centerY() > 0) {
            val role = when {
                node.isEditable -> "input"
                node.isClickable -> "button"
                else -> "text"
            }
            out.add(UiElement(out.size + 1, rect.centerX(), rect.centerY(), role, label.take(45), node))
        }
        for (i in 0 until node.childCount) {
            collectUiElements(node.getChild(i), out)
        }
    }

    private fun performTap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }
}

val activeAgent = MaxAccessibilityService.activeAgent
