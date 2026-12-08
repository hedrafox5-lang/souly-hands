package com.souly.hands.engines.security

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.Toast
import org.json.JSONObject

class SoulyDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        Toast.makeText(context, "✅ تم تفعيل صلاحية مدير الجهاز لـ Souly OS v2.7.0 Pro", Toast.LENGTH_SHORT).show()
    }

    override fun onDisabled(context: Context, intent: Intent) {
        super.onDisabled(context, intent)
        Toast.makeText(context, "⚠️ تم إلغاء صلاحية مدير الجهاز لـ Souly OS", Toast.LENGTH_SHORT).show()
    }

    companion object {
        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, SoulyDeviceAdminReceiver::class.java)

        fun isActive(context: Context): Boolean {
            val dpm = context.applicationContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            return dpm?.isAdminActive(componentName(context)) == true
        }

        fun createActivationIntent(context: Context): Intent {
            return Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, componentName(context))
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "تفعيل مدير الجهاز (Device Admin) يمكّن Souly OS v2.7.0 Pro من القفل الآمن الفوري وحماية حارس الرام M13."
                )
            }
        }

        fun getStatus(context: Context): JSONObject {
            val active = isActive(context)
            return JSONObject()
                .put("ok", true)
                .put("device_admin_active", active)
                .put("component", componentName(context).flattenToShortString())
        }

        fun lockNow(context: Context): JSONObject {
            val appCtx = context.applicationContext
            val dpm = appCtx.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
                ?: return JSONObject().put("ok", false).put("error", "dpm_unavailable")
            if (!dpm.isAdminActive(componentName(appCtx))) {
                return JSONObject()
                    .put("ok", false)
                    .put("device_admin_active", false)
                    .put("error", "device_admin_not_active")
            }
            return try {
                dpm.lockNow()
                JSONObject().put("ok", true).put("locked", true).put("device_admin_active", true)
            } catch (e: Exception) {
                JSONObject().put("ok", false).put("error", e.message ?: "lock_failed")
            }
        }
    }
}
