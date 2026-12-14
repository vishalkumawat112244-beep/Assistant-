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

    fun run(goal: String, maxSteps: Int = 12): AgentResult {
        val history = mutableListOf<String>()
        // Agent ke poore run ke dauran capsule ko non-touchable rakho taaki tap se galti se 'User ne roka' na ho
        setOverlayPassThrough?.invoke(true)

        try {
            for (step in 1..maxSteps) {
                if (stopFlag) return AgentResult(false, "User ne roka")

                var elements = dumpScreenElements()
                // Agar app abhi load ho raha hai (screen par sirf status bar / <4 items hain), to 1.2s aur ruko
                if (elements.size < 4) {
                    Thread.sleep(1200L)
                    elements = dumpScreenElements()
                }
                if (elements.size < 3) {
                    Thread.sleep(1200L)
                    elements = dumpScreenElements()
                }

                val screenText = buildScreenDescription(elements)

                val prompt = buildPrompt(goal, screenText, history, step, maxSteps)
                val rawReply = askBrainJson(prompt)
                val cmd = parseJsonSafe(rawReply)
                    ?: return AgentResult(false, "Brain reply samajh nahi aaya")

                val action = cmd.optString("action", "").lowercase().trim()
                val reason = cmd.optString("reason", "")
                history.add("S$step:$action")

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
                        Thread.sleep(1100L)
                    }

                    "tap" -> {
                        val x = cmd.optDouble("x", -1.0).toFloat()
                        val y = cmd.optDouble("y", -1.0).toFloat()
                        if (x > 0f && y > 0f) performTap(x, y)
                        Thread.sleep(1100L)
                    }

                    "type" -> {
                        val id = cmd.optInt("id", -1)
                        val text = cmd.optString("text", "")
                        val target = elements.firstOrNull { it.index == id }
                            ?: elements.firstOrNull { it.editable }
                        if (target != null) {
                            typeIntoElement(target, text)
                        }
                        Thread.sleep(1200L)
                    }

                    "scroll_down" -> {
                        performSwipe(0.5f, 0.78f, 0.5f, 0.25f)
                        Thread.sleep(900L)
                    }

                    "scroll_up" -> {
                        performSwipe(0.5f, 0.28f, 0.5f, 0.78f)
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

                    "wait" -> Thread.sleep(1200L)

                    else -> return AgentResult(false, "Unknown action: $action")
                }
            }
        } finally {
            setOverlayPassThrough?.invoke(false)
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
            // Status bar / navigation bar ko skip karke asli app window lo
            val pkg = r.packageName?.toString().orEmpty()
            if (pkg == "com.android.systemui" && w.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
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
        if (out.size >= 42) return
        if (!node.isVisibleToUser) return

        val rect = Rect()
        node.getBoundsInScreen(rect)

        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val resId = node.viewIdResourceName?.substringAfterLast("/")?.trim().orEmpty()
        val label = when {
            text.isNotEmpty() -> text
            desc.isNotEmpty() -> desc
            resId.isNotEmpty() && (node.isClickable || node.isEditable || node.isCheckable) -> "[$resId]"
            else -> ""
        }

        val isUseful = label.isNotEmpty() || node.isClickable || node.isEditable || node.isCheckable
        if (isUseful && rect.width() > 8 && rect.height() > 8 && !node.isPassword) {
            out.add(
                ScreenElement(
                    index = out.size,
                    label = label.ifEmpty { "icon" },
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
        sb.append("UI(${dm.widthPixels}x${dm.heightPixels}):\n")
        for (e in elements) {
            val tag = when {
                e.editable -> " [input]"
                e.checkable -> if (e.checked) " [ON]" else " [OFF]"
                e.clickable -> " [btn]"
                else -> ""
            }
            sb.append("#${e.index} \"${e.label.take(36)}\" (${e.bounds.centerX()},${e.bounds.centerY()})$tag\n")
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
        val histText = if (history.isEmpty()) "none" else history.takeLast(4).joinToString(",")
        return """
Goal: $goal
Step $step/$maxSteps | Done: $histText
$screenText
Return ONLY JSON:
{"action":"click","id":5,"reason":"..."} or {"action":"type","id":3,"text":"clean text","reason":"..."} or {"action":"tap","x":540,"y":1200,"reason":"..."} or {"action":"scroll_down"|"open_quick_settings"|"back"|"wait"|"done"|"fail","reason":"..."}
Rules: Type clean query without 'karo/search'. After typing, click matching item, Search, Send, Install, Directions/Start, or switch. If app is still loading, return "wait". Return "done" only when goal is visibly complete.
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
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        service.dispatchGesture(gesture, null, null)
        Thread.sleep(110L)
    }

    private fun performSwipe(x1Ratio: Float, y1Ratio: Float, x2Ratio: Float, y2Ratio: Float) {
        val dm = service.resources.displayMetrics
        val x1 = dm.widthPixels * x1Ratio
        val y1 = dm.heightPixels * y1Ratio
        val x2 = dm.widthPixels * x2Ratio
        val y2 = dm.heightPixels * y2Ratio

        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 300L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        service.dispatchGesture(gesture, null, null)
        Thread.sleep(340L)
    }
}
