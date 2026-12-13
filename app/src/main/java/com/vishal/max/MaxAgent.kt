package com.vishal.max

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class UiEl(
    val id: Int,
    val node: AccessibilityNodeInfo,
    val label: String,
    val cx: Int,
    val cy: Int,
    val clickable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val editable: Boolean
)

data class StepLog(
    val step: Int,
    val action: String,
    val target: String,
    val method: String,
    val changed: Boolean,
    val pkg: String,
    val ms: Long,
    val note: String
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("step", step)
        o.put("action", action)
        o.put("target", target)
        o.put("method", method)
        o.put("screenChanged", changed)
        o.put("pkg", pkg)
        o.put("ms", ms)
        o.put("note", note)
        return o
    }
}

data class AgentResult(val success: Boolean, val message: String, val logs: List<StepLog>) {
    fun logJson(): String {
        val a = JSONArray()
        for (l in logs) {
            a.put(l.toJson())
        }
        return a.toString(2)
    }
}

class MaxAgent(
    private val svc: AccessibilityService,
    private val askLlm: (String) -> String
) {

    @Volatile
    var stopFlag = false

    var setOverlayPassThrough: (Boolean) -> Unit = { }

    var lastGestureError = ""

    fun run(goal: String, maxSteps: Int): AgentResult {
        val logs = ArrayList<StepLog>()
        val history = ArrayList<String>()
        val fails = HashMap<String, Int>()
        var warn = ""
        var sameCount = 0
        var lastKey = ""
        stopFlag = false
        setOverlayPassThrough(true)

        try {
            for (step in 1..maxSteps) {
                if (stopFlag) {
                    return AgentResult(false, "User ne roka", logs)
                }
                val t0 = System.currentTimeMillis()
                val root = appRoot()
                if (root == null) {
                    Thread.sleep(500)
                    continue
                }
                val pkg = root.packageName?.toString() ?: ""
                val els = collect(root)
                val before = signature(pkg, els)

                val reply = askLlm(buildPrompt(goal, els, pkg, history, warn))
                warn = ""
                val cmd = parse(reply)
                if (cmd == null) {
                    history.add("step " + step + ": JSON samajh nahi aaya, sirf JSON do")
                    logs.add(StepLog(step, "parse", "", "", false, pkg, System.currentTimeMillis() - t0, "bad_json"))
                    continue
                }

                val action = cmd.optString("action")
                val id = cmd.optInt("id", -1)
                val text = cmd.optString("text")
                val reason = cmd.optString("reason")

                if (action == "done") {
                    logs.add(StepLog(step, action, "", "", true, pkg, System.currentTimeMillis() - t0, reason))
                    return AgentResult(true, reason, logs)
                }
                if (action == "fail" || action == "confirm") {
                    logs.add(StepLog(step, action, "", "", false, pkg, System.currentTimeMillis() - t0, reason))
                    return AgentResult(false, action + ": " + reason, logs)
                }

                val el = if (id >= 0 && id < els.size) els[id] else null
                val key = action + ":" + id + ":" + text + ":" + before
                val tries = fails[key] ?: 0
                var method = ""
                var target = ""
                var skip = false

                if (tries >= 2) {
                    method = "skipped_repeated_fail"
                    skip = true
                    warn = "Ye kadam 2 baar bekaar gaya. Dusra element ya dusra tarika chuno."
                } else if (action == "click") {
                    if (el == null) {
                        method = "no_such_id"
                        skip = true
                        warn = "Ye id screen par nahi hai."
                    } else {
                        target = el.label
                        if (tries == 0) {
                            method = "node_click"
                            if (!clickNodeOrParent(el.node)) {
                                method = "node_click_failed_then_tap"
                                tapAt(el.cx, el.cy)
                            }
                        } else {
                            method = "gesture_tap"
                            tapAt(el.cx, el.cy)
                        }
                    }
                } else if (action == "toggle") {
                    target = text
                    method = setToggle(text, cmd.optString("state") == "on")
                } else if (action == "type") {
                    var node: AccessibilityNodeInfo? = null
                    if (el != null) {
                        node = el.node
                    } else {
                        for (e in els) {
                            if (e.editable) {
                                node = e.node
                                break
                            }
                        }
                    }
                    if (node != null) {
                        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        val b = Bundle()
                        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)
                        method = if (ok) "set_text" else "set_text_failed"
                        target = text
                    } else {
                        method = "no_input_field"
                        skip = true
                        warn = "Screen par koi input box nahi mila."
                    }
                } else if (action == "enter") {
                    val f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    if (f != null && Build.VERSION.SDK_INT >= 30) {
                        val ok = f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                        method = if (ok) "ime_enter" else "ime_enter_failed"
                    } else {
                        method = "enter_not_possible"
                        skip = true
                        warn = "Enter nahi ho paya, search button ya suggestion par click karo."
                    }
                } else if (action == "scroll_down" || action == "scroll_up") {
                    val sc = findScrollable(root)
                    if (sc != null) {
                        val act = if (action == "scroll_down") {
                            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        } else {
                            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        }
                        method = if (sc.performAction(act)) "scroll_ok" else "scroll_failed"
                    } else {
                        method = "nothing_scrollable"
                        skip = true
                    }
                } else if (action == "global") {
                    target = text
                    method = if (doGlobal(text)) "global_ok" else "global_failed"
                } else if (action == "open_app") {
                    target = cmd.optString("app")
                    method = if (openApp(target)) "launched" else "app_not_found"
                } else if (action == "wait") {
                    Thread.sleep(1000)
                    method = "waited"
                } else {
                    method = "unknown_action"
                    skip = true
                    warn = "Galat action: " + action
                }

                var changed = false
                if (!skip) {
                    val after = waitChange(before)
                    changed = after != before
                }
                if (!changed) {
                    fails[key] = tries + 1
                }

                val note = if (changed) "screen_badli" else "screen_NAHI_badli"
                logs.add(StepLog(step, action, target, method, changed, pkg, System.currentTimeMillis() - t0, note))
                history.add("step " + step + ": " + action + " '" + target + "' via " + method + " -> " + note)

                if (key == lastKey) {
                    sameCount = sameCount + 1
                } else {
                    sameCount = 0
                }
                lastKey = key
                if (sameCount >= 2) {
                    warn = warn + " Tum wahi kadam dohra rahe ho."
                }
                if (sameCount >= 4) {
                    return AgentResult(false, "Loop mein atak gaya", logs)
                }
            }
            return AgentResult(false, "Kadam seema khatam (" + maxSteps + ")", logs)
        } finally {
            setOverlayPassThrough(false)
        }
    }

    private fun buildPrompt(goal: String, els: List<UiEl>, pkg: String, history: List<String>, warn: String): String {
        val sb = StringBuilder()
        sb.append("Tum ek Android agent ho. Goal: ").append(goal).append("\n")
        sb.append("Abhi ka app: ").append(pkg).append("\n")
        sb.append("Screen ke elements (id | label | flags):\n")
        for (e in els) {
            sb.append(e.id).append(" | ").append(e.label).append(" | ")
            if (e.clickable) {
                sb.append("click ")
            }
            if (e.checkable) {
                sb.append(if (e.checked) "switch:ON " else "switch:OFF ")
            }
            if (e.editable) {
                sb.append("input ")
            }
            sb.append("\n")
        }
        sb.append("Ab tak ke kadam:\n")
        for (h in history.takeLast(6)) {
            sb.append(h).append("\n")
        }
        if (warn.isNotEmpty()) {
            sb.append("CHETAVNI: ").append(warn).append("\n")
        }
        sb.append("Sirf ek JSON do, aur kuch nahi: ")
        sb.append("{\"action\":\"click|type|enter|scroll_down|scroll_up|toggle|global|open_app|wait|done|fail|confirm\",")
        sb.append("\"id\":number,\"text\":\"...\",\"state\":\"on|off\",\"app\":\"...\",\"reason\":\"...\"}\n")
        sb.append("click: id do. type: text do (id optional). toggle: text = setting ka naam (Bluetooth, Wi-Fi), state on ya off. ")
        sb.append("global: text = back|home|recents|notifications|quick_settings|split. open_app: app = app ka naam.\n")
        sb.append("Agar kadam ka note 'screen_NAHI_badli' hai to wahi dobara mat karo. ")
        sb.append("Goal poora ho gaya to done. Payment, order ya message bhejne se pehle confirm do.")
        return sb.toString()
    }

    private fun parse(s: String): JSONObject? {
        val a = s.indexOf('{')
        val b = s.lastIndexOf('}')
        if (a < 0 || b <= a) {
            return null
        }
        return try {
            JSONObject(s.substring(a, b + 1))
        } catch (e: Exception) {
            null
        }
    }

    private fun appRoot(): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        for (w in svc.windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) {
                continue
            }
            val r = w.root
            if (r == null) {
                continue
            }
            if (r.packageName != null && r.packageName.toString() == svc.packageName) {
                continue
            }
            if (w.isActive) {
                return r
            }
            if (best == null) {
                best = r
            }
        }
        if (best != null) {
            return best
        }
        return svc.rootInActiveWindow
    }

    private fun collect(root: AccessibilityNodeInfo): List<UiEl> {
        val out = ArrayList<UiEl>()
        walk(root, out)
        return out
    }

    private fun walk(n: AccessibilityNodeInfo, out: MutableList<UiEl>) {
        if (out.size >= 60) {
            return
        }
        if (n.isVisibleToUser && !n.isPassword) {
            val r = Rect()
            n.getBoundsInScreen(r)
            var label = ""
            val t = n.text
            val d = n.contentDescription
            if (t != null) {
                label = t.toString()
            } else if (d != null) {
                label = d.toString()
            }
            val actionable = n.isClickable || n.isCheckable || n.isEditable
            if ((actionable || label.isNotEmpty()) && r.width() > 0 && r.height() > 0) {
                out.add(
                    UiEl(
                        out.size,
                        n,
                        label.take(40),
                        r.centerX(),
                        r.centerY(),
                        n.isClickable,
                        n.isCheckable,
                        n.isChecked,
                        n.isEditable
                    )
                )
            }
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i)
            if (c != null) {
                walk(c, out)
            }
        }
    }

    private fun flatten(n: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        out.add(n)
        for (i in 0 until n.childCount) {
            val c = n.getChild(i)
            if (c != null) {
                flatten(c, out)
            }
        }
    }

    private fun findScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val all = ArrayList<AccessibilityNodeInfo>()
        flatten(root, all)
        for (n in all) {
            if (n.isScrollable && n.isVisibleToUser) {
                return n
            }
        }
        return null
    }

    private fun signature(pkg: String, els: List<UiEl>): Int {
        val sb = StringBuilder(pkg)
        for (e in els) {
            sb.append(e.label).append(e.checked).append(e.cx / 20).append(e.cy / 20)
        }
        return sb.toString().hashCode()
    }

    private fun waitChange(before: Int): Int {
        var sig = before
        var waited = 0
        while (waited < 2500) {
            Thread.sleep(300)
            waited = waited + 300
            val r = appRoot()
            if (r != null) {
                val p = r.packageName?.toString() ?: ""
                sig = signature(p, collect(r))
                if (sig != before) {
                    Thread.sleep(400)
                    val r2 = appRoot()
                    if (r2 != null) {
                        val p2 = r2.packageName?.toString() ?: ""
                        sig = signature(p2, collect(r2))
                    }
                    return sig
                }
            }
        }
        return sig
    }

    private fun clickNodeOrParent(n: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = n
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur.isClickable && cur.isEnabled) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
            depth = depth + 1
        }
        return false
    }

    private fun gesture(p: Path, ms: Long): Boolean {
        lastGestureError = ""
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0L, ms))
            .build()
        val latch = CountDownLatch(1)
        var ok = false
        val cb = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                ok = true
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                ok = false
                lastGestureError = "cancelled"
                latch.countDown()
            }
        }
        val accepted = svc.dispatchGesture(g, cb, null)
        if (!accepted) {
            lastGestureError = "dispatch_rejected (canPerformGestures / service connected?)"
            return false
        }
        val finished = latch.await(3, TimeUnit.SECONDS)
        if (!finished) {
            lastGestureError = "timeout"
        }
        return ok
    }

    fun tapAt(x: Int, y: Int): Boolean {
        val p = Path()
        p.moveTo(x.toFloat(), y.toFloat())
        return gesture(p, 80L)
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long): Boolean {
        val p = Path()
        p.moveTo(x1.toFloat(), y1.toFloat())
        p.lineTo(x2.toFloat(), y2.toFloat())
        return gesture(p, ms)
    }

    private fun doGlobal(name: String): Boolean {
        val code = when (name) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "split" -> AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            else -> -1
        }
        if (code < 0) {
            return false
        }
        return svc.performGlobalAction(code)
    }

    private fun openApp(name: String): Boolean {
        val pm = svc.packageManager
        val i = Intent(Intent.ACTION_MAIN)
        i.addCategory(Intent.CATEGORY_LAUNCHER)
        val list = pm.queryIntentActivities(i, 0)
        for (ri in list) {
            val label = ri.loadLabel(pm).toString()
            if (label.equals(name, true) || label.contains(name, true)) {
                val launch = pm.getLaunchIntentForPackage(ri.activityInfo.packageName)
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    svc.startActivity(launch)
                    return true
                }
            }
        }
        return false
    }

    private fun isSwitch(n: AccessibilityNodeInfo): Boolean {
        if (n.isCheckable) {
            return true
        }
        val cn = n.className
        return cn != null && cn.toString().contains("Switch", true)
    }

    private fun findToggle(root: AccessibilityNodeInfo, label: String): AccessibilityNodeInfo? {
        val all = ArrayList<AccessibilityNodeInfo>()
        flatten(root, all)
        val labels = ArrayList<Rect>()
        val switches = ArrayList<AccessibilityNodeInfo>()
        for (n in all) {
            val t = n.text
            if (t != null && t.toString().equals(label, true)) {
                val r = Rect()
                n.getBoundsInScreen(r)
                labels.add(r)
            }
            if (isSwitch(n) && n.isVisibleToUser) {
                switches.add(n)
            }
        }
        var best: AccessibilityNodeInfo? = null
        var bestDist = 220
        for (lr in labels) {
            for (s in switches) {
                val sr = Rect()
                s.getBoundsInScreen(sr)
                val dy = abs(sr.centerY() - lr.centerY())
                if (dy < bestDist && sr.centerX() > lr.centerX()) {
                    bestDist = dy
                    best = s
                }
            }
        }
        return best
    }

    private fun setToggle(label: String, wantOn: Boolean): String {
        val r0 = appRoot()
        if (r0 == null) {
            return "no_root"
        }
        val s0 = findToggle(r0, label)
        if (s0 == null) {
            return "toggle_not_found"
        }
        if (s0.isChecked == wantOn) {
            return if (wantOn) "already_on" else "already_off"
        }

        clickNodeOrParent(s0)
        Thread.sleep(800)
        val r1 = appRoot()
        if (r1 != null) {
            val s1 = findToggle(r1, label)
            if (s1 != null && s1.isChecked == wantOn) {
                return "ok_node_click"
            }
        }

        val rect = Rect()
        s0.getBoundsInScreen(rect)
        tapAt(rect.centerX(), rect.centerY())
        Thread.sleep(800)
        val r2 = appRoot()
        if (r2 != null) {
            val s2 = findToggle(r2, label)
            if (s2 != null && s2.isChecked == wantOn) {
                return "ok_gesture_tap"
            }
        }
        return "toggle_failed (gestureError=" + lastGestureError + ")"
    }
}
