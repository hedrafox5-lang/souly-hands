package com.souly.hands.engines.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.souly.hands.core.network.HubApiClient
import kotlinx.coroutines.*
import org.json.JSONObject

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        val sender = msgs.firstOrNull()?.originatingAddress ?: "Unknown"
        val body = msgs.joinToString("") { it.messageBody ?: "" }
        CoroutineScope(Dispatchers.IO).launch {
            HubApiClient(context.applicationContext).postJson("/api/v1/sms/incoming", JSONObject().apply {
                put("sender", sender)
                put("body", body)
                put("direction", "incoming")
            })
        }
    }
}
