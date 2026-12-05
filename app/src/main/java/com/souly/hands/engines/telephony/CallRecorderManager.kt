package com.souly.hands.engines.telephony

import android.content.Context
import android.media.MediaRecorder
import java.io.File

class CallRecorderManager(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null

    fun startRecording(callUuid: String): File? {
        val file = File(context.cacheDir, "call_${callUuid}.m4a")
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_CALL,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC
        )
        for (src in sources) {
            try {
                val mr = MediaRecorder().apply {
                    setAudioSource(src)
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioEncodingBitRate(32000)
                    setAudioSamplingRate(16000)
                    setOutputFile(file.absolutePath)
                    prepare()
                    start()
                }
                recorder = mr
                outputFile = file
                return file
            } catch (_: Exception) {
                try { recorder?.release() } catch (_: Exception) {}
                recorder = null
            }
        }
        return null
    }

    fun stopRecording(): File? {
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        return outputFile
    }
}
