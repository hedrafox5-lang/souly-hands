package com.souly.hands.engines.hardware

import android.app.ActivityManager
import android.content.Context
import android.provider.Settings
import com.souly.hands.engines.automation.SoulyAccessibilityService
import com.souly.hands.engines.automation.SoulySafetyGuard
import org.json.JSONArray
import org.json.JSONObject

/**
 * M13: RAM & Process Guardian (Souly OS v2.7.0 Pro)
 * - Tier-1 ActivityManager.killBackgroundProcesses() auto-sweep (periodic or low-RAM threshold)
 * - Hardcoded System Safety Blacklist (never touches systemui, phone, providers, Souly OS, Termux, launchers, active IME, or foreground app)
 * - Whitelist Lock (locked_packages), Keep-Alive Pinned Apps (keep_alive_packages), Force-Kill Targets (force_kill_targets)
 * - Respects Human Priority Pause (respect_human_pause) & Kill Switch
 */
object RamGuardianService {
    private const val PREFS_NAME = "souly_ram_guardian_prefs"

    private val HARDCODED_SAFETY_EXACT = setOf(
        "android",
        "com.android.systemui",
        "com.android.phone",
        "com.android.settings",
        "com.souly.hands",
        "com.termux",
        "com.termux.api",
        "com.android.launcher",
        "com.android.launcher3",
        "com.oppo.launcher",
        "com.coloros.launcher",
        "com.google.android.gms",
        "com.google.android.gsf"
    )

    private val HARDCODED_SAFETY_PREFIXES = listOf(
        "com.android.providers.",
        "com.android.internal.",
        "com.coloros.safecenter"
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun activeImePackage(context: Context): String {
        return try {
            val ime = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
            ime.substringBefore("/").trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun isProtectedSystemPackage(pkg: String, fgPkg: String, imePkg: String): Boolean {
        if (pkg.isBlank()) return true
        if (pkg == fgPkg || (imePkg.isNotBlank() && pkg == imePkg)) return true
        if (HARDCODED_SAFETY_EXACT.contains(pkg)) return true
        if (HARDCODED_SAFETY_PREFIXES.any { pkg.startsWith(it) }) return true
        return false
    }

    private fun readSet(context: Context, key: String, defaults: Set<String> = emptySet()): Set<String> {
        val raw = prefs(context).getString(key, null) ?: return defaults
        return try {
            val arr = JSONArray(raw)
            val out = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) out.add(s)
            }
            out
        } catch (_: Exception) {
            defaults
        }
    }

    private fun saveSet(context: Context, key: String, values: Collection<String>) {
        val arr = JSONArray()
        values.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { arr.put(it) }
        prefs(context).edit().putString(key, arr.toString()).apply()
    }

    fun getRamSnapshot(context: Context): JSONObject {
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val totalMb = (mi.totalMem / (1024L * 1024L)).toInt()
        val freeMb = (mi.availMem / (1024L * 1024L)).toInt()
        val usedMb = (totalMb - freeMb).coerceAtLeast(0)
        val usedPct = if (totalMb > 0) ((usedMb * 100.0) / totalMb).toInt() else 0
        return JSONObject()
            .put("free_ram_mb", freeMb)
            .put("total_ram_mb", totalMb)
            .put("used_ram_mb", usedMb)
            .put("used_percent", usedPct)
            .put("low_memory", mi.lowMemory)
    }

    fun getPolicy(context: Context): JSONObject {
        val p = prefs(context)
        val locked = readSet(context, "locked_packages", setOf("com.souly.hands", "com.termux"))
        val keepAlive = readSet(context, "keep_alive_packages", setOf("com.souly.hands", "com.termux"))
        val forceKill = readSet(context, "force_kill_targets", emptySet())
        return JSONObject()
            .put("enabled", p.getBoolean("enabled", true))
            .put("sweep_interval_sec", p.getInt("sweep_interval_sec", 300))
            .put("ram_threshold_mb", p.getInt("ram_threshold_mb", 550))
            .put("keep_alive_interval_sec", p.getInt("keep_alive_interval_sec", 60))
            .put("respect_human_pause", p.getBoolean("respect_human_pause", true))
            .put("locked_packages", JSONArray(locked.toList()))
            .put("keep_alive_packages", JSONArray(keepAlive.toList()))
            .put("force_kill_targets", JSONArray(forceKill.toList()))
    }

    fun syncPolicy(context: Context, payload: JSONObject): JSONObject {
        val ed = prefs(context).edit()
        if (payload.has("enabled")) ed.putBoolean("enabled", payload.optBoolean("enabled", true))
        if (payload.has("sweep_interval_sec")) {
            ed.putInt("sweep_interval_sec", payload.optInt("sweep_interval_sec", 300).coerceIn(30, 3600))
        }
        if (payload.has("ram_threshold_mb")) {
            ed.putInt("ram_threshold_mb", payload.optInt("ram_threshold_mb", 550).coerceIn(150, 2048))
        }
        if (payload.has("keep_alive_interval_sec")) {
            ed.putInt("keep_alive_interval_sec", payload.optInt("keep_alive_interval_sec", 60).coerceIn(30, 600))
        }
        if (payload.has("respect_human_pause")) {
            ed.putBoolean("respect_human_pause", payload.optBoolean("respect_human_pause", true))
        }
        ed.apply()

        fun updateArrayKey(jsonKey: String, prefKey: String) {
            val arr = payload.optJSONArray(jsonKey) ?: return
            val list = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val pkg = arr.optString(i).trim()
                if (pkg.isNotEmpty()) list.add(pkg)
            }
            saveSet(context, prefKey, list)
        }
        updateArrayKey("locked_packages", "locked_packages")
        updateArrayKey("keep_alive_packages", "keep_alive_packages")
        updateArrayKey("force_kill_targets", "force_kill_targets")

        return JSONObject()
            .put("ok", true)
            .put("synced", true)
            .put("policy", getPolicy(context))
    }

    fun sweepNow(context: Context, trigger: String = "manual", force: Boolean = false): JSONObject {
        val appCtx = context.applicationContext
        val p = prefs(appCtx)
        val respectHuman = p.getBoolean("respect_human_pause", true)

        if (!force && respectHuman && SoulySafetyGuard.isHumanPaused()) {
            return JSONObject()
                .put("ok", false)
                .put("skipped", true)
                .put("reason", "human_priority_pause_active")
                .put("ram", getRamSnapshot(appCtx))
        }

        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val pm = appCtx.packageManager
        val before = getRamSnapshot(appCtx)
        val freeBefore = before.optInt("free_ram_mb", 0)

        val fgPkg = SoulyAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString().orEmpty()
        val imePkg = activeImePackage(appCtx)
        val locked = readSet(appCtx, "locked_packages", setOf("com.souly.hands", "com.termux"))
        val keepAlive = readSet(appCtx, "keep_alive_packages", setOf("com.souly.hands", "com.termux"))
        val forceTargets = readSet(appCtx, "force_kill_targets", emptySet())

        val candidates = LinkedHashSet<String>()
        candidates.addAll(forceTargets)

        try {
            val running = am.runningAppProcesses ?: emptyList()
            for (proc in running) {
                proc.pkgList?.forEach { if (it != null) candidates.add(it) }
            }
        } catch (_: Exception) {}

        try {
            for (app in pm.getInstalledApplications(0)) {
                if (pm.getLaunchIntentForPackage(app.packageName) != null) {
                    candidates.add(app.packageName)
                }
            }
        } catch (_: Exception) {}

        val killed = JSONArray()
        var skippedLocked = 0
        for (pkg in candidates) {
            if (isProtectedSystemPackage(pkg, fgPkg, imePkg)) continue
            if (locked.contains(pkg) || keepAlive.contains(pkg)) {
                skippedLocked++
                continue
            }
            try {
                am.killBackgroundProcesses(pkg)
                killed.put(pkg)
            } catch (_: Exception) {}
        }

        try { Thread.sleep(150L) } catch (_: Exception) {}
        val after = getRamSnapshot(appCtx)
        val freeAfter = after.optInt("free_ram_mb", freeBefore)
        val freedMb = (freeAfter - freeBefore).coerceAtLeast(0)
        val now = System.currentTimeMillis()

        val totalSweeps = p.getInt("total_sweeps", 0) + 1
        val audit = try { JSONArray(p.getString("audit_log", "[]")) } catch (_: Exception) { JSONArray() }
        val entry = JSONObject()
            .put("ts", now)
            .put("trigger", trigger)
            .put("free_before_mb", freeBefore)
            .put("free_after_mb", freeAfter)
            .put("freed_mb", freedMb)
            .put("killed_count", killed.length())
        val trimmedAudit = JSONArray().apply {
            put(entry)
            for (i in 0 until minOf(audit.length(), 19)) put(audit.get(i))
        }

        p.edit()
            .putLong("last_sweep_at", now)
            .putInt("last_freed_mb", freedMb)
            .putInt("last_killed_count", killed.length())
            .putInt("total_sweeps", totalSweeps)
            .putString("audit_log", trimmedAudit.toString())
            .apply()

        return JSONObject()
            .put("ok", true)
            .put("trigger", trigger)
            .put("free_before_mb", freeBefore)
            .put("free_after_mb", freeAfter)
            .put("freed_mb", freedMb)
            .put("killed_count", killed.length())
            .put("skipped_locked_count", skippedLocked)
            .put("foreground_protected", fgPkg)
            .put("killed_packages", killed)
            .put("ram", after)
    }

    fun runPeriodicTick(context: Context) {
        val appCtx = context.applicationContext
        val p = prefs(appCtx)
        if (!p.getBoolean("enabled", true)) return
        if (SoulySafetyGuard.killSwitchActive) return

        val now = System.currentTimeMillis()
        val lastSweep = p.getLong("last_sweep_at", 0L)
        val intervalMs = p.getInt("sweep_interval_sec", 300) * 1000L
        val thresholdMb = p.getInt("ram_threshold_mb", 550)
        val snap = getRamSnapshot(appCtx)
        val freeMb = snap.optInt("free_ram_mb", 999)

        if (freeMb < thresholdMb) {
            sweepNow(appCtx, trigger = "auto_threshold", force = false)
        } else if (now - lastSweep >= intervalMs) {
            sweepNow(appCtx, trigger = "auto_periodic", force = false)
        }
    }

    fun getStatus(context: Context): JSONObject {
        val p = prefs(context)
        val audit = try { JSONArray(p.getString("audit_log", "[]")) } catch (_: Exception) { JSONArray() }
        return JSONObject()
            .put("ok", true)
            .put("ram", getRamSnapshot(context))
            .put("policy", getPolicy(context))
            .put("last_sweep_at", p.getLong("last_sweep_at", 0L))
            .put("last_freed_mb", p.getInt("last_freed_mb", 0))
            .put("last_killed_count", p.getInt("last_killed_count", 0))
            .put("total_sweeps", p.getInt("total_sweeps", 0))
            .put("recent_audits", audit)
    }
}
