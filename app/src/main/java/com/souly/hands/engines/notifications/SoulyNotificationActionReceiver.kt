package com.souly.hands.engines.notifications

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.souly.hands.core.network.HubApiClient
import kotlinx.coroutines.*
import org.json.JSONObject

class SoulyNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uuid = intent.getStringExtra("uuid") ?: return
        val notifId = intent.getIntExtra("notif_id", 0)
        val account = intent.getStringExtra("account") ?: "Account-2"
        val actionId = intent.getStringExtra("action_id") ?: "reply"

        val replyText = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(SoulyRichNotificationManager.KEY_TEXT_REPLY)
            ?.toString()
            ?: ""

        if (actionId in listOf("ack", "dismiss", "approve", "reject", "cancel")) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (notifId > 0) nm.cancel(notifId)
        }

        CoroutineScope(Dispatchers.IO).launch {
            val api = HubApiClient(context.applicationContext)
            api.postJson("/api/v1/notifications/$uuid/action", JSONObject().apply {
                put("uuid", uuid)
                put("account", account)
                put("action_id", actionId)
                put("reply_text", replyText)
                put("decided_at", System.currentTimeMillis())
            })
        }
    }
}
