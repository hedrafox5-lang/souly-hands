package com.souly.hands.engines.telephony

import android.content.Context
import android.media.AudioManager

enum class AudioRoute { SPEAKERPHONE, TRRS_LOOPBACK }

class CallAudioRouter(private val context: Context) {
    fun setAudioRoute(route: AudioRoute = AudioRoute.SPEAKERPHONE) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_IN_CALL
        if (route == AudioRoute.SPEAKERPHONE) {
            am.isSpeakerphoneOn = true
            am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL), 0)
        } else {
            am.isSpeakerphoneOn = false
        }
    }
}
