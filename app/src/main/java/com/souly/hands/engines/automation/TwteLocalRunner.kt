package com.souly.hands.engines.automation

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.souly.hands.core.network.HubApiClient
import com.souly.hands.engines.notifications.SoulyRichNotificationManager
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.random.Random

/**
 * TWTE Local Runner (Locked Spec BUS-095539 / spec_souly_lego_automation_os_v2)
 * - Runs playbook steps locally on OPPO A5s with ZERO LLM tokens per step
 * - Multi-Selector Fallback: resource_id -> text/desc -> fallback_coords (±6px jitter)
 * - Human-Like Simulation: random delay 0.7-2.4s, ±6px click/swipe jitter, chunked typing
 * - Zero-Token Local Feedback: Toast + 1 fixed Sticky ProgressBar notif_id + Lock Banner update
 * - Variable resolution: {{vault.key}} & {{var.key}}
 * - Supports pause_for_human (2FA/CAPTCHA) and resume via start_step_index / resume_from_step
 * - Returns ONLY completed, paused_for_human, or paused_for_heal (with compact_ui_tree) to POST /api/v1/twt/runs/{run_uuid}/callback
 */
class TwteLocalRunner(private val context: Context, private val api: HubApiClient) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val notifMgr = SoulyRichNotificationManager(context)

    private fun showLocalToast(msg: String) {
        mainHandler.post {
            Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun resolveTemplate(raw: String, vault: JSONObject, vars: JSONObject): String {
        if (!raw.contains("{{")) return raw
        val regex = Regex("""\{\{\s*([a-zA-Z0-9_.-]+)\s*\}\}""")
        return regex.replace(raw) { m ->
            val key = m.groupValues[1]
            when {
                key.startsWith("vault.") -> {
                    val k = key.removePrefix("vault.")
                    if (vault.has(k)) vault.optString(k) else vars.optString(k, m.value)
                }
                key.startsWith("var.") -> {
                    val k = key.removePrefix("var.")
                    if (vars.has(k)) vars.optString(k) else vault.optString(k, m.value)
                }
                vars.has(key) -> vars.optString(key)
                vault.has(key) -> vault.optString(key)
                else -> m.value
            }
        }
    }

    private fun jitter(value: Float): Float = (value + Random.nextInt(-6, 7)).coerceAtLeast(1f)

    private fun updateFixedProgress(runUuid: String, title: String, stepText: String, pct: Int, sticky: Boolean) {
        val fixedNotifId = 70000 + (abs(runUuid.hashCode()) % 20000)
        val payload = JSONObject().apply {
            put("uuid", "twte_$runUuid")
            put("task_id", "TWTE-$runUuid")
            put("notif_id", fixedNotifId)
            put("account", "Account-2")
            put("type", "task_progress")
            put("title", "⚡ TWTE · $title")
            put("short_body", stepText)
            put("progress_percent", pct.coerceIn(0, 100))
            put("sticky", sticky)
        }
        notifMgr.showRichNotification(payload)
    }

    private fun compactUiTree(acc: SoulyAccessibilityService, maxNodes: Int = 45): JSONObject {
        val raw = acc.dumpScreenTree(120)
        val nodes = raw.optJSONArray("nodes") ?: JSONArray()
        val filtered = JSONArray()
        for (i in 0 until nodes.length()) {
            if (filtered.length() >= maxNodes) break
            val n = nodes.optJSONObject(i) ?: continue
            val hasText = n.optString("text").isNotBlank() || n.optString("desc").isNotBlank()
            val interactive = n.optBoolean("clickable", false) || n.optBoolean("editable", false)
            if (hasText || interactive) {
                filtered.put(JSONObject().apply {
                    if (n.optString("id").isNotBlank()) put("id", n.optString("id"))
                    if (n.optString("text").isNotBlank()) put("text", n.optString("text"))
                    if (n.optString("desc").isNotBlank()) put("desc", n.optString("desc"))
                    put("clickable", n.optBoolean("clickable", false))
                    put("editable", n.optBoolean("editable", false))
                    put("cx", n.optInt("cx"))
                    put("cy", n.optInt("cy"))
                })
            }
        }
        return JSONObject()
            .put("package", raw.optString("package"))
            .put("count", filtered.length())
            .put("nodes", filtered)
    }

    private fun verifyAssert(acc: SoulyAccessibilityService, step: JSONObject, vault: JSONObject, vars: JSONObject): Pair<Boolean, String> {
        val rawAssert = step.opt("assert") ?: step.opt("assert_visible") ?: return true to ""
        val tree = acc.dumpScreenTree(120)
        val pkg = tree.optString("package")
        val nodes = tree.optJSONArray("nodes") ?: JSONArray()

        var expectedText = ""
        var expectedId = ""
        var expectedPkg = ""
        when (rawAssert) {
            is String -> expectedText = resolveTemplate(rawAssert, vault, vars).trim()
            is JSONObject -> {
                expectedText = resolveTemplate(rawAssert.optString("text", rawAssert.optString("visible_text", "")), vault, vars).trim()
                expectedId = resolveTemplate(rawAssert.optString("resource_id", rawAssert.optString("view_id", "")), vault, vars).trim()
                expectedPkg = resolveTemplate(rawAssert.optString("package", ""), vault, vars).trim()
            }
        }
        if (expectedText.isEmpty() && expectedId.isEmpty() && expectedPkg.isEmpty()) return true to ""
        if (expectedPkg.isNotEmpty() && !pkg.equals(expectedPkg, ignoreCase = true)) {
            return false to "expected package=$expectedPkg, actual=$pkg"
        }
        if (expectedText.isEmpty() && expectedId.isEmpty()) return true to ""

        for (i in 0 until nodes.length()) {
            val n = nodes.optJSONObject(i) ?: continue
            val t = n.optString("text")
            val d = n.optString("desc")
            val id = n.optString("id")
            val textOk = expectedText.isEmpty() || t.contains(expectedText, ignoreCase = true) || d.contains(expectedText, ignoreCase = true)
            val idOk = expectedId.isEmpty() || id.contains(expectedId, ignoreCase = true)
            if (textOk && idOk) return true to ""
        }
        val cond = listOfNotNull(
            expectedId.takeIf { it.isNotEmpty() }?.let { "id=$it" },
            expectedText.takeIf { it.isNotEmpty() }?.let { "text=$it" },
            expectedPkg.takeIf { it.isNotEmpty() }?.let { "pkg=$it" }
        ).joinToString(", ")
        return false to "assert_failed: $cond"
    }

    private fun postCallback(runUuid: String, callbackUrl: String, body: JSONObject) {
        if (runUuid.isBlank() && callbackUrl.isBlank()) return
        val path = if (callbackUrl.isNotBlank()) callbackUrl else "/api/v1/twt/runs/$runUuid/callback"
        api.postJson(path, body)
    }

    suspend fun runPlaybook(payload: JSONObject): JSONObject {
        val acc = SoulyAccessibilityService.instance
            ?: return JSONObject().put("ok", false).put("status", "paused_for_heal").put("error", "accessibility_service_not_connected")

        val runUuid = payload.optString("run_uuid", "local_${System.currentTimeMillis()}")
        val title = payload.optString("title", payload.optString("playbook_slug", "Playbook"))
        val callbackUrl = payload.optString("callback_url", "")
        val steps = payload.optJSONArray("steps") ?: JSONArray()
        val vault = payload.optJSONObject("vault") ?: JSONObject()
        val vars = payload.optJSONObject("variables") ?: JSONObject()
        val startIdx = payload.optInt("start_step_index", payload.optInt("resume_from_step", 0)).coerceAtLeast(0)
        val useLock = payload.optBoolean("lock_screen", true)
        val total = steps.length()

        if (total == 0) {
            return JSONObject().put("ok", false).put("error", "empty_playbook_steps")
        }

        val lockedByRunner = useLock && !ScreenLockOverlayManager.isLocked
        if (lockedByRunner) {
            ScreenLockOverlayManager.lock(context, "⚡ TWTE · $title (0/$total)", 300L)
        }

        var completedSteps = startIdx
        try {
            for (idx in startIdx until total) {
                if (SoulySafetyGuard.killSwitchActive) {
                    val failBody = JSONObject()
                        .put("ok", false)
                        .put("run_uuid", runUuid)
                        .put("status", "paused_for_heal")
                        .put("completed_steps", completedSteps)
                        .put("failed_step_index", idx)
                        .put("error", "kill_switch_active")
                        .put("resume_from_step", idx)
                    postCallback(runUuid, callbackUrl, failBody)
                    return failBody
                }

                val st = steps.getJSONObject(idx)
                val action = st.optString("action", st.optString("type", "")).trim().lowercase()
                val label = resolveTemplate(st.optString("label", st.optString("name", action)), vault, vars)
                val pct = ((idx * 100) / total).coerceIn(5, 95)
                val stepBanner = "▶ خطوة ${idx + 1}/$total: $label"

                showLocalToast(stepBanner)
                updateFixedProgress(runUuid, title, stepBanner, pct, sticky = true)
                if (ScreenLockOverlayManager.isLocked) {
                    ScreenLockOverlayManager.updateBanner("⚡ $title · $stepBanner")
                }

                // Pause for Human (2FA / CAPTCHA / OTP)
                if (action == "pause_for_human") {
                    if (lockedByRunner) ScreenLockOverlayManager.unlock(context)
                    val reason = resolveTemplate(st.optString("message", "مطلوب تدخل يدوي (2FA / CAPTCHA)"), vault, vars)
                    updateFixedProgress(runUuid, title, "⏸️ $reason", pct, sticky = false)
                    val pauseBody = JSONObject()
                        .put("ok", true)
                        .put("run_uuid", runUuid)
                        .put("status", "paused_for_human")
                        .put("completed_steps", completedSteps)
                        .put("resume_from_step", idx + 1)
                        .put("message", reason)
                    postCallback(runUuid, callbackUrl, pauseBody)
                    return pauseBody
                }

                val stepRes: JSONObject = when (action) {
                    "open_app" -> acc.openApp(resolveTemplate(st.optString("package", st.optString("package_name", st.optString("pkg", ""))), vault, vars))
                    "switch_app" -> acc.switchApp(resolveTemplate(st.optString("package", st.optString("pkg", "")), vault, vars))
                    "delay", "wait" -> {
                        delay(st.optLong("ms", 1200L).coerceIn(100L, 15000L))
                        JSONObject().put("ok", true)
                    }
                    "back", "home", "recents" -> acc.doGlobal(action)
                    "swipe" -> {
                        val x1 = jitter(st.optDouble("x1", 360.0).toFloat())
                        val y1 = jitter(st.optDouble("y1", 1100.0).toFloat())
                        val x2 = jitter(st.optDouble("x2", 360.0).toFloat())
                        val y2 = jitter(st.optDouble("y2", 300.0).toFloat())
                        acc.swipe(x1, y1, x2, y2, st.optLong("duration_ms", 380L))
                    }
                    "type_text" -> {
                        val fullText = resolveTemplate(st.optString("text", ""), vault, vars)
                        val viewId = resolveTemplate(st.optString("resource_id", st.optString("view_id", "")), vault, vars)
                        // Chunked human-like typing
                        var typedSoFar = ""
                        var lastRes = JSONObject().put("ok", false).put("error", "empty_text")
                        val chunkSize = 5
                        var pos = 0
                        while (pos < fullText.length) {
                            val end = minOf(pos + chunkSize, fullText.length)
                            typedSoFar += fullText.substring(pos, end)
                            lastRes = acc.typeText(typedSoFar, viewId)
                            if (!lastRes.optBoolean("ok", false)) break
                            pos = end
                            if (pos < fullText.length) delay(Random.nextLong(80L, 165L))
                        }
                        if (fullText.isEmpty()) acc.typeText("", viewId) else lastRes
                    }
                    "click", "tap", "click_id", "click_text", "click_coords", "click_xy" -> {
                        val resId = resolveTemplate(st.optString("resource_id", st.optString("view_id", "")), vault, vars)
                        val txt = resolveTemplate(st.optString("text", st.optString("desc", "")), vault, vars)
                        val bypass = st.optBoolean("bypass_guardrail", false)
                        var res = JSONObject().put("ok", false).put("error", "selector_not_matched")

                        // Tier 1: resource_id
                        if (resId.isNotBlank()) {
                            res = acc.clickByViewId(resId)
                        }
                        // Tier 2: text / desc
                        if (!res.optBoolean("ok", false) && txt.isNotBlank()) {
                            res = acc.clickByText(txt, bypass)
                        }
                        // Tier 3: fallback_coords (±6px human jitter)
                        if (!res.optBoolean("ok", false)) {
                            val fc = st.optJSONObject("fallback_coords")
                            val fx = fc?.optDouble("x", -1.0) ?: st.optDouble("x", -1.0)
                            val fy = fc?.optDouble("y", -1.0) ?: st.optDouble("y", -1.0)
                            if (fx >= 0.0 && fy >= 0.0) {
                                res = acc.clickXY(jitter(fx.toFloat()), jitter(fy.toFloat()))
                            }
                        }
                        res
                    }
                    "assert", "assert_visible" -> JSONObject().put("ok", true)
                    else -> JSONObject().put("ok", false).put("error", "unsupported_twte_action: $action")
                }

                // Human-like inter-step delay (0.7s - 2.4s)
                val postDelay = st.optLong("delay_after_ms", Random.nextLong(700L, 2401L))
                delay(postDelay.coerceIn(300L, 6000L))

                val (assertOk, assertErr) = if (stepRes.optBoolean("ok", false)) {
                    verifyAssert(acc, st, vault, vars)
                } else {
                    false to stepRes.optString("error", "step_execution_failed")
                }

                if (!stepRes.optBoolean("ok", false) || !assertOk) {
                    val healPayload = JSONObject()
                        .put("ok", false)
                        .put("run_uuid", runUuid)
                        .put("status", "paused_for_heal")
                        .put("completed_steps", completedSteps)
                        .put("failed_step_index", idx)
                        .put("failed_step", st)
                        .put("expected_condition", assertErr)
                        .put("error", assertErr)
                        .put("resume_from_step", idx)
                        .put("compact_ui_tree", compactUiTree(acc))
                    updateFixedProgress(runUuid, title, "⚠️ توقف للشفاء الذاتي عند خطوة ${idx + 1}/$total", pct, sticky = false)
                    postCallback(runUuid, callbackUrl, healPayload)
                    return healPayload
                }
                completedSteps = idx + 1
            }

            updateFixedProgress(runUuid, title, "✅ اكتمل التنفيذ ($total/$total خطوة)", 100, sticky = false)
            val donePayload = JSONObject()
                .put("ok", true)
                .put("run_uuid", runUuid)
                .put("status", "completed")
                .put("completed_steps", completedSteps)
                .put("total_steps", total)
            postCallback(runUuid, callbackUrl, donePayload)
            return donePayload
        } finally {
            if (lockedByRunner) {
                ScreenLockOverlayManager.unlock(context)
            }
        }
    }
}
