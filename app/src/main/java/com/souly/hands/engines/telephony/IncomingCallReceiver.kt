package com.souly.hands.engines.telephony

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import kotlinx.coroutines.*

class IncomingCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE)
        val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: "Unknown"
        val engine = IvrCallClientEngine(context.applicationContext)
        if (state == TelephonyManager.EXTRA_STATE_RINGING) {
            CoroutineScope(Dispatchers.IO).launch { engine.onIncomingCall(number) }
        } else if (state == TelephonyManager.EXTRA_STATE_IDLE) {
            engine.onCallEnded()
        }
    }
}
