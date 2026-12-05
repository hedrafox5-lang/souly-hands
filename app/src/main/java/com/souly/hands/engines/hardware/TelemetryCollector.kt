package com.souly.hands.engines.hardware

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.provider.Settings
import com.souly.hands.engines.automation.SoulyAccessibilityService
import org.json.JSONObject

class TelemetryCollector(private val context: Context) {
    private fun hasPerm(p: String): Boolean =
        context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun hasNotifListener(): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: ""
        return enabled.contains(context.packageName)
    }

    fun collectHeartbeatJson(): JSONObject {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batt = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val freeMb = (mi.availMem / (1024 * 1024)).toInt()

        val accOk = SoulyAccessibilityService.instance != null
        val notifOk = hasNotifListener()
        val callOk = hasPerm(Manifest.permission.READ_PHONE_STATE) && hasPerm(Manifest.permission.CALL_PHONE)
        val smsOk = hasPerm(Manifest.permission.RECEIVE_SMS) && hasPerm(Manifest.permission.READ_SMS)
        val mediaOk = hasPerm(Manifest.permission.READ_EXTERNAL_STORAGE) && hasPerm(Manifest.permission.CAMERA)
        val locOk = hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)

        val caps = JSONObject().apply {
            put("E01", if (callOk) "online" else "degraded")
            put("E02", if (smsOk) "online" else "degraded")
            put("E03", if (notifOk) "online" else "offline")
            put("E04", if (accOk) "online" else "offline")
            put("E05", "online")
            put("E06", if (mediaOk) "online" else "degraded")
            put("E07", if (locOk) "online" else "degraded")
            put("E12", "online")
        }

        return JSONObject().apply {
            put("device_identifier", "OPPO-A5s-PRIMARY")
            put("battery_level", batt)
            put("ram_free_mb", freeMb)
            put("app_version", "2.1.0")
            put("capabilities", caps)
        }
    }
}
