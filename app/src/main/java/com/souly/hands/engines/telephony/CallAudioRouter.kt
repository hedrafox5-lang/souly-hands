package com.souly.hands.engines.telephony

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

enum class AudioRoute { SPEAKERPHONE, TRRS_LOOPBACK }

class CallAudioRouter(private val context: Context) {
    private var savedMode: Int = AudioManager.MODE_NORMAL
    private var savedSpeakerphone: Boolean = false
    private var savedMicMute: Boolean = false
    private var savedMusicVol: Int = -1
    private var savedVoiceVol: Int = -1
    private var hasSavedState: Boolean = false
    private var focusRequest: AudioFocusRequest? = null

    fun setAudioRoute(route: AudioRoute = AudioRoute.SPEAKERPHONE) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (!hasSavedState) {
            savedMode = am.mode
            savedSpeakerphone = am.isSpeakerphoneOn
            savedMicMute = am.isMicrophoneMute
            savedMusicVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            savedVoiceVol = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
            hasSavedState = true
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .build()
            focusRequest = req
            try { am.requestAudioFocus(req) } catch (_: Exception) {}
        }

        // OPPO A5s (Android 8.1 / ColorOS) requires MODE_IN_COMMUNICATION + speakerphone ON
        // + max STREAM_MUSIC so Arabic TTS acoustic loopback is clearly heard by caller.
        try { am.mode = AudioManager.MODE_IN_COMMUNICATION } catch (_: Exception) {}
        try { am.isMicrophoneMute = false } catch (_: Exception) {}

        if (route == AudioRoute.SPEAKERPHONE) {
            try { am.isSpeakerphoneOn = true } catch (_: Exception) {}
            try {
                am.setStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    am.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                    0
                )
            } catch (_: Exception) {}
            try {
                am.setStreamVolume(
                    AudioManager.STREAM_VOICE_CALL,
                    am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL),
                    0
                )
            } catch (_: Exception) {}
        } else {
            try { am.isSpeakerphoneOn = false } catch (_: Exception) {}
        }
    }

    fun resetAudioRoute() {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let {
                try { am.abandonAudioFocusRequest(it) } catch (_: Exception) {}
            }
            focusRequest = null
        }
        if (hasSavedState) {
            try { am.isSpeakerphoneOn = savedSpeakerphone } catch (_: Exception) {}
            try { am.isMicrophoneMute = savedMicMute } catch (_: Exception) {}
            if (savedMusicVol >= 0) {
                try { am.setStreamVolume(AudioManager.STREAM_MUSIC, savedMusicVol, 0) } catch (_: Exception) {}
            }
            if (savedVoiceVol >= 0) {
                try { am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, savedVoiceVol, 0) } catch (_: Exception) {}
            }
            try { am.mode = AudioManager.MODE_NORMAL } catch (_: Exception) {}
            hasSavedState = false
        }
    }
}
