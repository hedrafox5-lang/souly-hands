package com.souly.hands.engines.telephony

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.speech.tts.TextToSpeech
import android.telecom.TelecomManager
import com.souly.hands.core.network.HubApiClient
import org.json.JSONObject
import java.util.Locale

class IvrCallClientEngine(private val context: Context) {
    private val api = HubApiClient(context)
    private val router = CallAudioRouter(context)
    private val recorder = CallRecorderManager(context)
    private var tts: TextToSpeech? = null

    fun onIncomingCall(callerNumber: String) {
        val (code, body) = api.postJson("/api/v1/mobile/calls/incoming", JSONObject().apply {
            put("callerNumber", callerNumber)
            put("timestamp", System.currentTimeMillis())
        })
        if (code !in 200..299) return
        val res = JSONObject(body)
        if (res.optString("decision") == "ANSWER_AND_IVR") {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            if (context.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
                tm.acceptRingingCall()
            }
            router.setAudioRoute(AudioRoute.SPEAKERPHONE)
            recorder.startRecording(res.optString("call_uuid", "local"))
            val prompt = res.optString("root_prompt", "مرحباً بك في منظومة سولي")
            speakPrompt(prompt)
        }
    }

    fun speakPrompt(text: String) {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("ar")
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "IVR_UTTERANCE_ID")
            }
        }
    }

    fun onCallEnded() {
        recorder.stopRecording()
        tts?.shutdown()
    }
}
