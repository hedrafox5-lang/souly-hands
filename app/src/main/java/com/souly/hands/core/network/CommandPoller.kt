package com.souly.hands.core.network

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.souly.hands.engines.automation.ScreenLockOverlayManager
import com.souly.hands.engines.automation.SoulyAccessibilityService
import com.souly.hands.engines.automation.SoulySafetyGuard
import com.souly.hands.engines.automation.TwteLocalRunner
import com.souly.hands.engines.hardware.RamGuardianService
import com.souly.hands.engines.hardware.TelemetryCollector
import com.souly.hands.engines.security.SoulyDeviceAdminReceiver
import com.souly.hands.engines.notifications.SoulyRichNotificationManager
import com.souly.hands.engines.telephony.DtmfGoertzelDetector
import com.souly.hands.engines.telephony.IvrCallClientEngine
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.LinkedHashMap

class CommandPoller(private val context: Context, private val api: HubApiClient) {
    private var job: Job? = null
    private var backoffIndex = 0
    private val backoffs = longArrayOf(3000L, 10000L, 30000L, 60000L)

    // Anti-replay deduplication ring buffer (fixes BUS-010854 infinite command replay loop)
    private val dedupLock = Any()
    private val executedCache = object : LinkedHashMap<String, Pair<Long, JSONObject>>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, JSONObject>>?): Boolean {
            return size > 250
        }
    }
    private val reAckTimestamps = HashMap<String, Long>()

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

    private fun extractPayload(cmd: JSONObject): JSONObject {
        val raw = cmd.opt("payload_json") ?: cmd.opt("payload") ?: return JSONObject()
        return when (raw) {
            is JSONObject -> raw
            is String -> {
                val trimmed = raw.trim()
                if (trimmed.startsWith("{")) {
                    try { JSONObject(trimmed) } catch (_: Exception) { JSONObject() }
                } else JSONObject()
            }
            else -> JSONObject()
        }
    }

    private suspend fun executeSingle(action: String, p: JSONObject): JSONObject {
        val acc = SoulyAccessibilityService.instance
        val actLower = action.trim().lowercase()

        // --- Always-allowed control, safety, notification, telephony, and read-only tools ---
        if (actLower == "emergency_kill") {
            SoulySafetyGuard.triggerKillSwitch()
            ScreenLockOverlayManager.unlock(context)
            return JSONObject().put("ok", true).put("kill_switch", true).put("screen_locked", false)
        }
        if (actLower == "resume_automation") {
            SoulySafetyGuard.resetKillSwitch()
            return JSONObject().put("ok", true).put("kill_switch", false)
        }
        if (actLower == "screen_lock") {
            val banner = p.optString("banner", p.optString("title", "🔒 سولي يتحكم في الهاتف الآن — يرجى عدم اللمس"))
            val autoUnlockSec = p.optLong("auto_unlock_sec", 180L)
            return ScreenLockOverlayManager.lock(context, banner, autoUnlockSec)
        }
        if (actLower == "screen_unlock") {
            return ScreenLockOverlayManager.unlock(context)
        }
        if (actLower == "show_notification" || actLower == "task_progress" || actLower == "notify") {
            val nid = SoulyRichNotificationManager(context).showRichNotification(p)
            return JSONObject().put("ok", true).put("notif_id", nid)
        }
        if (actLower == "running_apps") {
            return SoulyAccessibilityService.collectRunningApps(context, p.optInt("limit", 20))
        }
        if (actLower == "list_apps") {
            val pm = context.packageManager
            val arr = JSONArray()
            for (app in pm.getInstalledApplications(0)) {
                if (pm.getLaunchIntentForPackage(app.packageName) != null) {
                    arr.put(JSONObject().put("pkg", app.packageName).put("name", pm.getApplicationLabel(app).toString()))
                }
            }
            return JSONObject().put("ok", true).put("count", arr.length()).put("apps", arr)
        }
        if (actLower == "test_outbound_call") {
            val phone = p.optString("phone_number", p.optString("phone", ""))
            val msg = p.optString("message_text", p.optString("message", ""))
            val delayMs = p.optLong("delay_before_speak_ms", 4500L)
            val autoHangup = p.optBoolean("auto_hangup", false)
            return IvrCallClientEngine.startOutboundTestCall(context, phone, msg, delayMs, autoHangup)
        }
        if (actLower == "ivr_test_dtmf") {
            val digits = charArrayOf('1', '2', '0', '9', '*', '#')
            val results = JSONObject()
            var allPass = true
            for (d in digits) {
                val frame = DtmfGoertzelDetector.synthesizeToneFrame(d)
                val detected = DtmfGoertzelDetector.detectDigitInFrame(frame)
                val pass = detected == d
                if (!pass) allPass = false
                results.put(d.toString(), detected?.toString() ?: "null")
            }
            return JSONObject().put("ok", allPass).put("goertzel_self_test", results)
        }
        if (actLower == "device_admin_status") {
            return SoulyDeviceAdminReceiver.getStatus(context)
        }
        if (actLower == "device_admin_lock") {
            return SoulyDeviceAdminReceiver.lockNow(context)
        }
        if (actLower == "ram_sweep" || actLower == "ram_boost") {
            return RamGuardianService.sweepNow(context, p.optString("trigger", "remote"), p.optBoolean("force", true))
        }
        if (actLower == "ram_policy_sync") {
            return RamGuardianService.syncPolicy(context, p)
        }
        if (actLower == "ram_status") {
            return RamGuardianService.getStatus(context)
        }
        if (actLower == "twt_run" || actLower == "run_twt") {
            return TwteLocalRunner(context, api).runPlaybook(p)
        }
        if (actLower == "verify_9tools") {
            val hasOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
            val running = SoulyAccessibilityService.collectRunningApps(context, 5)
            val tools = JSONObject().apply {
                put("running_apps", running.optBoolean("ok", false))
                put("list_apps", true)
                put("open_app", acc != null)
                put("switch_app_home_back", acc != null)
                put("screen_lock_unlock", hasOverlay)
                put("task_progress", true)
                put("dump_tree", acc != null)
                put("click_text_coords", acc != null)
                put("swipe_type_text", acc != null)
            }
            return JSONObject()
                .put("ok", true)
                .put("version", "2.7.0")
                .put("device_admin_active", SoulyDeviceAdminReceiver.isActive(context))
                .put("m13_ram_guardian", true)
                .put("twte_local_runner", true)
                .put("accessibility_connected", acc != null)
                .put("overlay_permission", hasOverlay)
                .put("screen_locked", ScreenLockOverlayManager.isLocked)
                .put("tools", tools)
        }

        // --- Guarded UI Automation Actions ---
        if (SoulySafetyGuard.killSwitchActive) {
            return JSONObject().put("ok", false).put("error", "kill_switch_active")
        }
        val bypassPause = ScreenLockOverlayManager.isLocked || actLower == "dump_tree" || actLower == "get_ui_tree"
        if (!bypassPause) {
            val pauseRem = SoulySafetyGuard.remainingHumanPauseMs()
            if (pauseRem > 0) {
                delay(minOf(pauseRem, 5000L))
                if (SoulySafetyGuard.isHumanPaused()) {
                    return JSONObject()
                        .put("ok", false)
                        .put("error", "human_priority_pause_active")
                        .put("remaining_ms", SoulySafetyGuard.remainingHumanPauseMs())
                }
            }
        }
        if (acc == null) {
            return JSONObject().put("ok", false).put("error", "accessibility_service_not_connected")
        }

        return when (actLower) {
            "open_app" -> acc.openApp(p.optString("package", p.optString("package_name", p.optString("pkg", ""))))
            "switch_app" -> acc.switchApp(p.optString("package", p.optString("package_name", p.optString("pkg", ""))))
            "dump_tree", "get_ui_tree" -> acc.dumpScreenTree(p.optInt("max_nodes", 120))
            "click_text" -> acc.clickByText(p.optString("text"), p.optBoolean("bypass_guardrail", false))
            "click_id" -> acc.clickByViewId(p.optString("view_id"))
            "click_xy", "click_coords" -> acc.clickXY(p.optDouble("x", 0.0).toFloat(), p.optDouble("y", 0.0).toFloat())
            "swipe" -> acc.swipe(
                p.optDouble("x1", 360.0).toFloat(),
                p.optDouble("y1", 1100.0).toFloat(),
                p.optDouble("x2", 360.0).toFloat(),
                p.optDouble("y2", 300.0).toFloat(),
                p.optLong("duration_ms", 350L)
            )
            "type_text" -> acc.typeText(p.optString("text"), p.optString("view_id", ""))
            "global_action" -> acc.doGlobal(p.optString("name", "home"))
            "home" -> acc.doGlobal("home")
            "back" -> acc.doGlobal("back")
            "recents" -> acc.doGlobal("recents")
            "run_macro" -> {
                val steps = p.optJSONArray("steps") ?: JSONArray()
                val results = JSONArray()
                for (i in 0 until steps.length()) {
                    val st = steps.getJSONObject(i)
                    val act = st.optString("action")
                    if (act.equals("delay", ignoreCase = true)) {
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
                val numericId = cmd.optLong("id", -1L)
                val uuid = cmd.optString("uuid", "").trim()
                val action = cmd.optString("action", "ping")

                // CRITICAL FIX (BUS-010854): Prefer numeric primary key ID in URL so MariaDB never
                // coerces a digit-leading UUID string (e.g. "5dfc...") into an older BIGINT row (#5)!
                val responseTarget = if (numericId > 0L) numericId.toString() else uuid
                if (responseTarget.isBlank()) continue

                val dedupKey = if (numericId > 0L) "id:$numericId" else "uuid:$uuid"

                // Anti-replay loop guard: never re-execute an already executed command
                val cachedResult: JSONObject? = synchronized(dedupLock) {
                    executedCache[dedupKey]?.second
                }
                if (cachedResult != null) {
                    val now = System.currentTimeMillis()
                    val lastReAck = synchronized(dedupLock) { reAckTimestamps[dedupKey] ?: 0L }
                    if (now - lastReAck >= 60_000L) {
                        synchronized(dedupLock) { reAckTimestamps[dedupKey] = now }
                        val status = if (cachedResult.optBoolean("ok", false)) "done" else "failed"
                        api.postJson("/api/v1/mobile/commands/$responseTarget/response", JSONObject().apply {
                            if (numericId > 0L) put("command_id", numericId)
                            if (uuid.isNotBlank()) put("command_uuid", uuid)
                            put("status", status)
                            put("result", cachedResult)
                            put("deduplicated", true)
                        })
                    }
                    continue
                }

                val payloadObj = extractPayload(cmd)
                val res = executeSingle(action, payloadObj)
                synchronized(dedupLock) {
                    executedCache[dedupKey] = System.currentTimeMillis() to res
                    if (uuid.isNotBlank()) {
                        executedCache["uuid:$uuid"] = System.currentTimeMillis() to res
                    }
                }

                val status = if (res.optBoolean("ok", false)) "done" else "failed"
                api.postJson("/api/v1/mobile/commands/$responseTarget/response", JSONObject().apply {
                    if (numericId > 0L) put("command_id", numericId)
                    if (uuid.isNotBlank()) put("command_uuid", uuid)
                    put("status", status)
                    put("result", res)
                })
            }
        } catch (_: Exception) {}
    }

    fun stop() { job?.cancel() }
}
