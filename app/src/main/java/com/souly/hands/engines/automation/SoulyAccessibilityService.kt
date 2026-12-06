package com.souly.hands.engines.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

class SoulyAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: SoulyAccessibilityService? = null

        /**
         * Returns foreground package + recent/running apps via Accessibility + UsageStatsManager
         * with ActivityManager fallback (works even if Accessibility window is temporarily null).
         */
        fun collectRunningApps(context: Context, limit: Int = 20): JSONObject {
            val appCtx = context.applicationContext
            val pm = appCtx.packageManager
            val cap = limit.coerceIn(5, 50)

            var fgPkg = instance?.rootInActiveWindow?.packageName?.toString().orEmpty()
            val recentList = JSONArray()
            val seen = HashSet<String>()

            try {
                val usm = appCtx.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                val now = System.currentTimeMillis()
                val stats = usm?.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 30 * 60 * 1000L, now)
                if (!stats.isNullOrEmpty()) {
                    val sorted = stats
                        .filter { it.lastTimeUsed > 0L && it.packageName != null }
                        .sortedByDescending { it.lastTimeUsed }
                    if (fgPkg.isBlank() && sorted.isNotEmpty()) {
                        fgPkg = sorted.first().packageName
                    }
                    for (st in sorted) {
                        val pkg = st.packageName ?: continue
                        if (!seen.add(pkg)) continue
                        if (pm.getLaunchIntentForPackage(pkg) == null && pkg != fgPkg) continue
                        val label = try {
                            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                        } catch (_: Exception) { pkg }
                        recentList.put(JSONObject().apply {
                            put("pkg", pkg)
                            put("name", label)
                            put("last_used_ms", st.lastTimeUsed)
                            put("is_foreground", pkg == fgPkg)
                        })
                        if (recentList.length() >= cap) break
                    }
                }
            } catch (_: Exception) {}

            // Fallback to ActivityManager.runningAppProcesses if UsageStats permission not granted
            if (recentList.length() == 0) {
                try {
                    val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                    val procs = am?.runningAppProcesses ?: emptyList()
                    for (p in procs) {
                        val pkg = p.pkgList?.firstOrNull() ?: p.processName ?: continue
                        if (!seen.add(pkg)) continue
                        val label = try {
                            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                        } catch (_: Exception) { pkg }
                        recentList.put(JSONObject().apply {
                            put("pkg", pkg)
                            put("name", label)
                            put("importance", p.importance)
                            put("is_foreground", pkg == fgPkg || p.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
                        })
                        if (recentList.length() >= cap) break
                    }
                } catch (_: Exception) {}
            }

            val fgName = if (fgPkg.isNotBlank()) {
                try {
                    pm.getApplicationLabel(pm.getApplicationInfo(fgPkg, 0)).toString()
                } catch (_: Exception) { fgPkg }
            } else ""

            return JSONObject()
                .put("ok", true)
                .put("foreground_package", fgPkg)
                .put("foreground_app_name", fgName)
                .put("count", recentList.length())
                .put("running_apps", recentList)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        if (instance == this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null && (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
                event.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START)) {
            SoulySafetyGuard.markHumanTouch()
        }
        val pkg = event?.packageName?.toString() ?: return
        // Zero-Touch Self-Update Auto-Click on Android 8.1 & OPPO ColorOS
        if (pkg == "com.android.packageinstaller" || pkg == "com.coloros.safecenter") {
            val root = rootInActiveWindow ?: return
            val labels = listOf("تثبيت", "Install", "تأكيد", "فتح", "Open")
            for (label in labels) {
                val nodes = root.findAccessibilityNodeInfosByText(label) ?: continue
                for (node in nodes) {
                    if (node.isClickable) {
                        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                }
            }
        }
    }

    override fun onInterrupt() {}

    fun openApp(packageName: String): JSONObject {
        if (packageName.isBlank()) {
            return JSONObject().put("ok", false).put("error", "missing_package_name")
        }
        SoulySafetyGuard.isAutomationActing = true
        return try {
            val launch = packageManager.getLaunchIntentForPackage(packageName)
                ?: return JSONObject().put("ok", false).put("error", "app_not_found: $packageName")
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            startActivity(launch)
            JSONObject().put("ok", true).put("launched", packageName)
        } finally {
            SoulySafetyGuard.isAutomationActing = false
        }
    }

    fun switchApp(packageName: String? = null): JSONObject {
        if (!packageName.isNullOrBlank()) {
            SoulySafetyGuard.isAutomationActing = true
            return try {
                val launch = packageManager.getLaunchIntentForPackage(packageName)
                    ?: return JSONObject().put("ok", false).put("error", "app_not_found: $packageName")
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                startActivity(launch)
                JSONObject().put("ok", true).put("switched_to", packageName)
            } finally {
                SoulySafetyGuard.isAutomationActing = false
            }
        }
        return doGlobal("recents")
    }

    fun dumpScreenTree(maxNodes: Int = 120): JSONObject {
        val root = rootInActiveWindow ?: return JSONObject().put("ok", false).put("error", "no_active_window")
        val items = JSONArray()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || items.length() >= maxNodes) return
            val text = node.text?.toString()?.trim() ?: ""
            val desc = node.contentDescription?.toString()?.trim() ?: ""
            val id = node.viewIdResourceName ?: ""
            if (text.isNotEmpty() || desc.isNotEmpty() || node.isClickable || node.isEditable) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                items.put(JSONObject().apply {
                    put("depth", depth)
                    put("cls", node.className?.toString()?.substringAfterLast('.') ?: "")
                    if (id.isNotEmpty()) put("id", id)
                    if (text.isNotEmpty()) put("text", text)
                    if (desc.isNotEmpty()) put("desc", desc)
                    put("clickable", node.isClickable)
                    put("editable", node.isEditable)
                    put("cx", rect.centerX())
                    put("cy", rect.centerY())
                    put("bounds", "[${rect.left},${rect.top},${rect.right},${rect.bottom}]")
                })
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }
        walk(root, 0)
        return JSONObject()
            .put("ok", true)
            .put("package", root.packageName?.toString() ?: "")
            .put("count", items.length())
            .put("nodes", items)
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var cur = node
        var hops = 0
        while (cur != null && hops < 5) {
            if (cur.isClickable) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
            hops++
        }
        return false
    }

    fun clickByText(query: String, bypassGuardrail: Boolean = false): JSONObject {
        if (SoulySafetyGuard.killSwitchActive) return JSONObject().put("ok", false).put("error", "kill_switch_active")
        if (!bypassGuardrail) {
            SoulySafetyGuard.matchedSensitiveKeyword(query)?.let { kw ->
                return SoulySafetyGuard.blockWithHitl(this, "click_text", query, kw)
            }
        }
        SoulySafetyGuard.isAutomationActing = true
        try {
            val root = rootInActiveWindow ?: return JSONObject().put("ok", false).put("error", "no_active_window")
            val matches = root.findAccessibilityNodeInfosByText(query)
            if (!matches.isNullOrEmpty()) {
                for (n in matches) {
                    if (clickNodeOrParent(n)) return JSONObject().put("ok", true).put("clicked_text", query)
                }
            }
            return JSONObject().put("ok", false).put("error", "text_not_found: $query")
        } finally {
            SoulySafetyGuard.isAutomationActing = false
        }
    }

    fun clickByViewId(viewId: String): JSONObject {
        SoulySafetyGuard.isAutomationActing = true
        return try {
            val root = rootInActiveWindow ?: return JSONObject().put("ok", false).put("error", "no_active_window")
            val matches = root.findAccessibilityNodeInfosByViewId(viewId)
            if (!matches.isNullOrEmpty()) {
                for (n in matches) {
                    if (clickNodeOrParent(n)) return JSONObject().put("ok", true).put("clicked_id", viewId)
                }
            }
            JSONObject().put("ok", false).put("error", "id_not_found: $viewId")
        } finally {
            SoulySafetyGuard.isAutomationActing = false
        }
    }

    fun clickXY(x: Float, y: Float): JSONObject {
        SoulySafetyGuard.isAutomationActing = true
        val wasLocked = ScreenLockOverlayManager.isLocked
        if (wasLocked) {
            ScreenLockOverlayManager.setTouchPassThrough(this, true)
            try { Thread.sleep(45L) } catch (_: Exception) {}
        }
        return try {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 80L)
            val cb = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (wasLocked) ScreenLockOverlayManager.setTouchPassThrough(this@SoulyAccessibilityService, false)
                    SoulySafetyGuard.isAutomationActing = false
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (wasLocked) ScreenLockOverlayManager.setTouchPassThrough(this@SoulyAccessibilityService, false)
                    SoulySafetyGuard.isAutomationActing = false
                }
            }
            val ok = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), cb, null)
            if (!ok) {
                if (wasLocked) ScreenLockOverlayManager.setTouchPassThrough(this, false)
                SoulySafetyGuard.isAutomationActing = false
            }
            JSONObject().put("ok", ok).put("x", x).put("y", y)
        } catch (e: Exception) {
            if (wasLocked) ScreenLockOverlayManager.setTouchPassThrough(this, false)
            SoulySafetyGuard.isAutomationActing = false
            JSONObject().put("ok", false).put("error", e.message ?: "gesture_failed")
        }
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 350L): JSONObject {
        SoulySafetyGuard.isAutomationActing = true
        val dur = durationMs.coerceIn(50L, 2000L)
        val wasLocked = ScreenLockOverlayManager.isLocked
        if (wasLocked) {
            ScreenLockOverlayManager.setTouchPassThrough(this, true)
            try { Thread.sleep(45L) } catch (_: Exception) {}
        }
        return try {
            val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, dur)
            val cb = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (wasLocked) ScreenLockOverlayManager.setTouchPassThrough(this@SoulyAccessibilityService, false)
                    SoulySafetyGuard.isAutomationActing = false
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (wasLocked) ScreenLockOverlayManager.setTouchPassThrough(this@SoulyAccessibilityService, false)
                    SoulySafetyGuard.isAutomationActing = false
                }
            }
            val ok = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), cb, null)
            if (!ok) {
                if (wasLocked) ScreenLockOverlayManager.setTouchPassThrough(this, false)
                SoulySafetyGuard.isAutomationActing = false
            }
            JSONObject().put("ok", ok).put("swipe", "($x1,$y1)->($x2,$y2)").put("duration_ms", dur)
        } catch (e: Exception) {
            if (wasLocked) ScreenLockOverlayManager.setTouchPassThrough(this, false)
            SoulySafetyGuard.isAutomationActing = false
            JSONObject().put("ok", false).put("error", e.message ?: "swipe_failed")
        }
    }

    fun typeText(text: String, viewId: String? = null): JSONObject {
        SoulySafetyGuard.isAutomationActing = true
        return try {
            val root = rootInActiveWindow ?: return JSONObject().put("ok", false).put("error", "no_active_window")
            var target: AccessibilityNodeInfo? = null
            if (!viewId.isNullOrBlank()) {
                target = root.findAccessibilityNodeInfosByViewId(viewId)?.firstOrNull()
            }
            if (target == null) {
                target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            }
            if (target == null) {
                fun findEditable(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                    if (n == null) return null
                    if (n.isEditable) return n
                    for (i in 0 until n.childCount) {
                        val found = findEditable(n.getChild(i))
                        if (found != null) return found
                    }
                    return null
                }
                target = findEditable(root)
            }
            if (target == null) return JSONObject().put("ok", false).put("error", "no_editable_field")
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            JSONObject().put("ok", ok).put("typed", text)
        } finally {
            SoulySafetyGuard.isAutomationActing = false
        }
    }

    fun doGlobal(actionName: String): JSONObject {
        SoulySafetyGuard.isAutomationActing = true
        return try {
            val code = when (actionName.lowercase()) {
                "back" -> GLOBAL_ACTION_BACK
                "home" -> GLOBAL_ACTION_HOME
                "recents", "switch_app" -> GLOBAL_ACTION_RECENTS
                "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
                else -> return JSONObject().put("ok", false).put("error", "unknown_global: $actionName")
            }
            JSONObject().put("ok", performGlobalAction(code)).put("global", actionName)
        } finally {
            SoulySafetyGuard.isAutomationActing = false
        }
    }
}
