package com.vishal.max

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONObject

data class AgentResult(
    val success: Boolean,
    val message: String
)

private data class ScreenElement(
    val index: Int,
    val label: String,
    val bounds: Rect,
    val clickable: Boolean,
    val editable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val node: AccessibilityNodeInfo
)

class MaxAgent(
    private val service: AccessibilityService,
    private val askBrainJson: (String) -> String
) {

    @Volatile
    var stopFlag: Boolean = false

    var setOverlayPassThrough: ((Boolean) -> Unit)? = null

    fun run(goal: String, maxSteps: Int = 14): AgentResult {
        val history = mutableListOf<String>()

        for (step in 1..maxSteps) {
            if (stopFlag) return AgentResult(false, "User ne roka")

            val elements = dumpScreenElements()
            val screenText = buildScreenDescription(elements)

            val prompt = buildPrompt(goal, screenText, history, step, maxSteps)
            val rawReply = askBrainJson(prompt)
            val cmd = parseJsonSafe(rawReply)
                ?: return AgentResult(false, "Brain reply samajh nahi aaya")

            val action = cmd.optString("action", "").lowercase().trim()
            val reason = cmd.optString("reason", "")
            history.add("Step $step: $action ($reason)")

            when (action) {
                "done" -> return AgentResult(true, reason.ifEmpty { "Kaam poora ho gaya" })
                "fail" -> return AgentResult(false, reason.ifEmpty { "Kaam nahi ho paya" })

                "click" -> {
                    val id = cmd.optInt("id", -1)
                    val target = elements.firstOrNull { it.index == id }
                    if (target != null) {
                        clickElement(target)
                    } else {
                        val x = cmd.optDouble("x", -1.0).toFloat()
                        val y = cmd.optDouble("y", -1.0).toFloat()
                        if (x > 0f && y > 0f) performTap(x, y)
                    }
                    Thread.sleep(1000L)
                }

                "tap" -> {
                    val x = cmd.optDouble("x", -1.0).toFloat()
                    val y = cmd.optDouble("y", -1.0).toFloat()
                    if (x > 0f && y > 0f) performTap(x, y)
                    Thread.sleep(1000L)
                }

                "type" -> {
                    val id = cmd.optInt("id", -1)
                    val text = cmd.optString("text", "")
                    val target = elements.firstOrNull { it.index == id }
                        ?: elements.firstOrNull { it.editable }
                    if (target != null) {
                        typeIntoElement(target, text)
                    }
                    Thread.sleep(1100L)
                }

                "scroll_down" -> {
                    performSwipe(0.5f, 0.78f, 0.5f, 0.25f)
                    Thread.sleep(900L)
                }

                "scroll_up" -> {
                    performSwipe(0.5f, 0.28f, 0.5f, 0.78f)
                    Thread.sleep(900L)
                }

                "open_notifications" -> {
                    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                    Thread.sleep(900L)
                }

                "open_quick_settings" -> {
                    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                    Thread.sleep(950L)
                }

                "back" -> {
                    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    Thread.sleep(800L)
                }

                "home" -> {
                    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                    Thread.sleep(800L)
                }

                "wait" -> Thread.sleep(1300L)

                else -> return AgentResult(false, "Unknown action: $action")
            }
        }

        return AgentResult(false, "Kadam seema khatam ($maxSteps)")
    }

    private fun dumpScreenElements(): List<ScreenElement> {
        val out = mutableListOf<ScreenElement>()
        val roots = getRelevantRoots()
        for (r in roots) {
            collectNodes(r, out)
        }
        return out
    }

    private fun getRelevantRoots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        val myPkg = service.packageName
        for (w in service.windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                w.type != AccessibilityWindowInfo.TYPE_SYSTEM
            ) continue
            val r = w.root ?: continue
            if (r.packageName?.toString() == myPkg) continue
            list.add(r)
        }
        if (list.isEmpty()) {
            service.rootInActiveWindow?.let {
                if (it.packageName?.toString() != myPkg) list.add(it)
            }
        }
        return list
    }

    private fun collectNodes(node: AccessibilityNodeInfo, out: MutableList<ScreenElement>) {
        if (out.size >= 85) return
        if (!node.isVisibleToUser) return

        val rect = Rect()
        node.getBoundsInScreen(rect)

        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val resId = node.viewIdResourceName?.substringAfterLast("/")?.trim().orEmpty()
        val label = when {
            text.isNotEmpty() && desc.isNotEmpty() && text != desc -> "$text ($desc)"
            text.isNotEmpty() -> text
            desc.isNotEmpty() -> desc
            resId.isNotEmpty() -> "[$resId]"
            else -> ""
        }

        val isUseful = label.isNotEmpty() || node.isClickable || node.isEditable || node.isCheckable
        if (isUseful && rect.width() > 6 && rect.height() > 6 && !node.isPassword) {
            out.add(
                ScreenElement(
                    index = out.size,
                    label = label.ifEmpty { node.className?.toString()?.substringAfterLast(".") ?: "View" },
                    bounds = rect,
                    clickable = node.isClickable,
                    editable = node.isEditable,
                    checkable = node.isCheckable,
                    checked = node.isChecked,
                    node = node
                )
            )
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectNodes(child, out)
        }
    }

    private fun buildScreenDescription(elements: List<ScreenElement>): String {
        val dm = service.resources.displayMetrics
        val sb = StringBuilder()
        sb.append("Screen: ${dm.widthPixels}x${dm.heightPixels}\n")
        for (e in elements) {
            val flags = mutableListOf<String>()
            if (e.clickable) flags.add("click")
            if (e.editable) flags.add("input")
            if (e.checkable) flags.add(if (e.checked) "ON" else "OFF")
            val flagStr = if (flags.isEmpty()) "" else " ${flags.joinToString(",")}"
            sb.append("#${e.index} \"${e.label.take(48)}\" (${e.bounds.centerX()},${e.bounds.centerY()})$flagStr\n")
        }
        return sb.toString()
    }

    private fun buildPrompt(
        goal: String,
        screenText: String,
        history: List<String>,
        step: Int,
        maxSteps: Int
    ): String {
        val histText = if (history.isEmpty()) "None" else history.takeLast(6).joinToString(" -> ")
        return """
You are an autonomous Android UI Vision Brain. Look at the live screen elements and complete the user's goal step by step.
GOAL: $goal
STEP: $step / $maxSteps
HISTORY: $histText

LIVE SCREEN ELEMENTS:
$screenText

RULES:
- Return ONLY valid JSON with one next action:
  {"action":"click","id":5,"reason":"..."}
  {"action":"type","id":3,"text":"exact clean query","reason":"..."}
  {"action":"tap","x":540,"y":1200,"reason":"..."}
  {"action":"scroll_down","reason":"..."}
  {"action":"scroll_up","reason":"..."}
  {"action":"open_quick_settings","reason":"..."}
  {"action":"back","reason":"..."}
  {"action":"wait","reason":"..."}
  {"action":"done","reason":"..."}
  {"action":"fail","reason":"..."}
- When typing into a search box or chat input, pass ONLY the clean search/message text (never include 'karo', 'search', 'se', etc.).
- After typing, check the next screen: click the matching suggestion, Search button, Send button, Install button, Directions/Start button, or toggle switch.
- If a switch/radio button already shows ON (or checked) when turning ON, return "done".
- Only return "done" AFTER the final goal is visibly completed on screen.
""".trimIndent()
    }

    private fun parseJsonSafe(raw: String): JSONObject? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            JSONObject(raw.substring(start, end + 1))
        } catch (_: Exception) {
            null
        }
    }

    private fun clickElement(el: ScreenElement) {
        var cur: AccessibilityNodeInfo? = el.node
        while (cur != null) {
            if (cur.isClickable) {
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            }
            cur = cur.parent
        }
        performTap(el.bounds.centerX().toFloat(), el.bounds.centerY().toFloat())
    }

    private fun typeIntoElement(el: ScreenElement, text: String) {
        el.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        el.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        el.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        if (Build.VERSION.SDK_INT >= 30) {
            try {
                el.node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } catch (_: Exception) {
            }
        }
    }

    private fun performTap(x: Float, y: Float) {
        setOverlayPassThrough?.invoke(true)
        try {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            service.dispatchGesture(gesture, null, null)
            Thread.sleep(120L)
        } finally {
            setOverlayPassThrough?.invoke(false)
        }
    }

    private fun performSwipe(x1Ratio: Float, y1Ratio: Float, x2Ratio: Float, y2Ratio: Float) {
        val dm = service.resources.displayMetrics
        val x1 = dm.widthPixels * x1Ratio
        val y1 = dm.heightPixels * y1Ratio
        val x2 = dm.widthPixels * x2Ratio
        val y2 = dm.heightPixels * y2Ratio

        setOverlayPassThrough?.invoke(true)
        try {
            val path = Path().apply {
                moveTo(x1, y1)
                lineTo(x2, y2)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 320L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            service.dispatchGesture(gesture, null, null)
            Thread.sleep(360L)
        } finally {
            setOverlayPassThrough?.invoke(false)
        }
    }
}
