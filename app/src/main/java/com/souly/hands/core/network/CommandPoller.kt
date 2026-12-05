package com.souly.hands.core.network

import android.content.Context
import com.souly.hands.engines.automation.SoulyAccessibilityService
import com.souly.hands.engines.automation.SoulySafetyGuard
import com.souly.hands.engines.hardware.TelemetryCollector
import com.souly.hands.engines.notifications.SoulyRichNotificationManager
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

class CommandPoller(private val context: Context, private val api: HubApiClient) {
    private var job: Job? = null
    private var backoffIndex = 0
    private val backoffs = longArrayOf(3000L, 10000L, 30000L, 60000L)

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            val telemetry = TelemetryCollector(context)
            while (isActive) {
                val payload = telemetry.collectHeartbeatJson()
                val (code, body) = api.postJson("/api/v1/mobile/heartbeat", payload)
                if (code in 200..299) {
                    backoffIndex = 0
                    handlePendingCommands(body)
                    delay(3000L)
                } else {
                    val waitMs = backoffs[minOf(backoffIndex, backoffs.lastIndex)]
                    backoffIndex++
                    delay(waitMs)
                }
            }
        }
    }

    private suspend fun executeSingle(action: String, p: JSONObject): JSONObject {
        val acc = SoulyAccessibilityService.instance
        if (action == "emergency_kill") {
            SoulySafetyGuard.triggerKillSwitch()
            return JSONObject().put("ok", true).put("kill_switch", true)
        }
        if (action == "resume_automation") {
            SoulySafetyGuard.resetKillSwitch()
            return JSONObject().put("ok", true).put("kill_switch", false)
        }
        if (action == "show_notification" || action == "task_progress") {
            val nid = SoulyRichNotificationManager(context).showRichNotification(p)
            return JSONObject().put("ok", true).put("notif_id", nid)
        }
        if (action == "list_apps") {
            val pm = context.packageManager
            val arr = JSONArray()
            for (app in pm.getInstalledApplications(0)) {
                if (pm.getLaunchIntentForPackage(app.packageName) != null) {
                    arr.put(JSONObject().put("pkg", app.packageName).put("name", pm.getApplicationLabel(app).toString()))
                }
            }
            return JSONObject().put("ok", true).put("count", arr.length()).put("apps", arr)
        }
        if (SoulySafetyGuard.killSwitchActive) {
            return JSONObject().put("ok", false).put("error", "kill_switch_active")
        }
        val pauseRem = SoulySafetyGuard.remainingHumanPauseMs()
        if (pauseRem > 0 && action != "dump_tree") {
            delay(minOf(pauseRem, 5000L))
            if (SoulySafetyGuard.isHumanPaused()) {
                return JSONObject().put("ok", false).put("error", "human_priority_pause_active").put("remaining_ms", SoulySafetyGuard.remainingHumanPauseMs())
            }
        }
        if (acc == null) {
            return JSONObject().put("ok", false).put("error", "accessibility_service_not_connected")
        }
        return when (action.lowercase()) {
            "open_app" -> acc.openApp(p.optString("package"))
            "dump_tree" -> acc.dumpScreenTree(p.optInt("max_nodes", 120))
            "click_text" -> acc.clickByText(p.optString("text"), p.optBoolean("bypass_guardrail", false))
            "click_id" -> acc.clickByViewId(p.optString("view_id"))
            "click_xy" -> acc.clickXY(p.optDouble("x", 0.0).toFloat(), p.optDouble("y", 0.0).toFloat())
            "swipe" -> acc.swipe(
                p.optDouble("x1", 360.0).toFloat(),
                p.optDouble("y1", 1100.0).toFloat(),
                p.optDouble("x2", 360.0).toFloat(),
                p.optDouble("y2", 300.0).toFloat(),
                p.optLong("duration_ms", 350L)
            )
            "type_text" -> acc.typeText(p.optString("text"), p.optString("view_id", ""))
            "global_action" -> acc.doGlobal(p.optString("name", "home"))
            "run_macro" -> {
                val steps = p.optJSONArray("steps") ?: JSONArray()
                val results = JSONArray()
                for (i in 0 until steps.length()) {
                    val st = steps.getJSONObject(i)
                    val act = st.optString("action")
                    if (act == "delay") {
                        delay(st.optLong("ms", 800L))
                        results.put(JSONObject().put("step", i).put("delayed_ms", st.optLong("ms", 800L)))
                    } else {
                        results.put(executeSingle(act, st))
                    }
                }
                JSONObject().put("ok", true).put("steps_results", results)
            }
            else -> JSONObject().put("ok", false).put("error", "unsupported_action: $action")
        }
    }

    private suspend fun handlePendingCommands(responseBody: String) {
        try {
            val json = JSONObject(responseBody)
            val arr = json.optJSONArray("pending_commands") ?: return
            for (i in 0 until arr.length()) {
                val cmd = arr.getJSONObject(i)
                val id = cmd.optString("uuid", cmd.optString("id"))
                val action = cmd.optString("action", "ping")
                val payloadObj = cmd.optJSONObject("payload_json") ?: JSONObject()
                val res = executeSingle(action, payloadObj)
                val status = if (res.optBoolean("ok", false)) "done" else "failed"
                api.postJson("/api/v1/mobile/commands/$id/response", JSONObject().apply {
                    put("status", status)
                    put("result", res)
                })
            }
        } catch (_: Exception) {}
    }

    fun stop() { job?.cancel() }
}
