package com.souly.hands.engines.telephony

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager

class IncomingCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: "Unknown"
        val appCtx = context.applicationContext

        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                IvrCallClientEngine.onIncomingCall(appCtx, number)
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                IvrCallClientEngine.onCallOffhook(appCtx)
            }
            TelephonyManager.EXTRA_STATE_IDLE -> {
                IvrCallClientEngine.onCallEnded(appCtx)
            }
        }
    }
}
