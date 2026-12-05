package com.souly.hands.engines.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.souly.hands.engines.notifications.SoulyRichNotificationManager
import org.json.JSONObject

class KillSwitchReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_KILL_SWITCH = "com.souly.hands.ACTION_KILL_SWITCH"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_KILL_SWITCH) return
        SoulySafetyGuard.triggerKillSwitch()
        Toast.makeText(context, "🛑 تم تفعيل زر الطوارئ — توقفت كل الأتمتة فوراً", Toast.LENGTH_LONG).show()
        SoulyRichNotificationManager(context).showRichNotification(JSONObject().apply {
            put("uuid", "killswitch_${System.currentTimeMillis()}")
            put("account", "Account-2")
            put("type", "urgent")
            put("title", "🛑 تم إيقاف الأتمتة بزر الطوارئ")
            put("short_body", "تم تجميد جميع الماكرو وأوامر التحكم البشري فوراً. افتح Souly OS للاستئناف.")
            put("sticky", true)
            put("speak_tts", false)
        })
    }
}
