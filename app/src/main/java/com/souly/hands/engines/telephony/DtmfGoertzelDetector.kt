package com.souly.hands.engines.telephony

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Real-time ITU-T DTMF decoder using the Goertzel algorithm on 8 kHz 16-bit PCM frames.
 * Designed for OPPO A5s (Android 8.1 / API 27) with safe AudioSource fallback.
 */
class DtmfGoertzelDetector(private val context: Context) {

    companion object {
        private const val SAMPLE_RATE = 8000
        private const val FRAME_SIZE = 205 // ~25.6 ms at 8 kHz (optimal DTMF bin resolution)
        private val LOW_FREQS = doubleArrayOf(697.0, 770.0, 852.0, 941.0)
        private val HIGH_FREQS = doubleArrayOf(1209.0, 1336.0, 1477.0, 1633.0)
        private val KEYPAD = arrayOf(
            charArrayOf('1', '2', '3', 'A'),
            charArrayOf('4', '5', '6', 'B'),
            charArrayOf('7', '8', '9', 'C'),
            charArrayOf('*', '0', '#', 'D')
        )

        private const val MIN_POWER_THRESHOLD = 1.5e7
        private const val DOMINANCE_RATIO = 4.0
        private const val MAX_TWIST_RATIO = 6.5
        private const val DEBOUNCE_MS = 350L

        /**
         * Pure-math Goertzel single-frame detector (also callable for deterministic self-tests).
         */
        fun detectDigitInFrame(samples: ShortArray, count: Int = samples.size): Char? {
            if (count < FRAME_SIZE) return null

            val lowPowers = DoubleArray(4) { i -> goertzelPower(samples, count, LOW_FREQS[i]) }
            val highPowers = DoubleArray(4) { i -> goertzelPower(samples, count, HIGH_FREQS[i]) }

            var lowMaxIdx = 0
            var lowSecondMax = 0.0
            for (i in 0..3) {
                if (lowPowers[i] > lowPowers[lowMaxIdx]) {
                    lowSecondMax = lowPowers[lowMaxIdx]
                    lowMaxIdx = i
                } else if (i != lowMaxIdx && lowPowers[i] > lowSecondMax) {
                    lowSecondMax = lowPowers[i]
                }
            }

            var highMaxIdx = 0
            var highSecondMax = 0.0
            for (i in 0..3) {
                if (highPowers[i] > highPowers[highMaxIdx]) {
                    highSecondMax = highPowers[highMaxIdx]
                    highMaxIdx = i
                } else if (i != highMaxIdx && highPowers[i] > highSecondMax) {
                    highSecondMax = highPowers[i]
                }
            }

            val lowPeak = lowPowers[lowMaxIdx]
            val highPeak = highPowers[highMaxIdx]

            if (lowPeak < MIN_POWER_THRESHOLD || highPeak < MIN_POWER_THRESHOLD) return null
            if (lowSecondMax > 0.0 && lowPeak / lowSecondMax < DOMINANCE_RATIO) return null
            if (highSecondMax > 0.0 && highPeak / highSecondMax < DOMINANCE_RATIO) return null

            val twist = if (lowPeak > highPeak) lowPeak / highPeak else highPeak / lowPeak
            if (twist > MAX_TWIST_RATIO) return null

            return KEYPAD[lowMaxIdx][highMaxIdx]
        }

        private fun goertzelPower(samples: ShortArray, count: Int, targetFreq: Double): Double {
            // Exact-frequency generalized Goertzel (zero bin-rounding error)
            val omega = (2.0 * PI * targetFreq) / SAMPLE_RATE
            val coeff = 2.0 * cos(omega)
            var s0: Double
            var s1 = 0.0
            var s2 = 0.0
            for (i in 0 until count) {
                s0 = samples[i].toDouble() + coeff * s1 - s2
                s2 = s1
                s1 = s0
            }
            return s1 * s1 + s2 * s2 - coeff * s1 * s2
        }

        /**
         * Generates a synthetic DTMF PCM frame for unit/runtime self-verification.
         */
        fun synthesizeToneFrame(digit: Char): ShortArray {
            var r = -1
            var c = -1
            for (i in 0..3) {
                for (j in 0..3) {
                    if (KEYPAD[i][j] == digit) {
                        r = i
                        c = j
                    }
                }
            }
            val buf = ShortArray(FRAME_SIZE)
            if (r < 0 || c < 0) return buf
            val fLow = LOW_FREQS[r]
            val fHigh = HIGH_FREQS[c]
            for (n in 0 until FRAME_SIZE) {
                val t = n.toDouble() / SAMPLE_RATE
                val v = 0.5 * (sin(2.0 * PI * fLow * t) + sin(2.0 * PI * fHigh * t))
                buf[n] = (v * 14000.0).toInt().toShort()
            }
            return buf
        }
    }

    private var job: Job? = null
    private var audioRecord: AudioRecord? = null

    fun start(
        scope: CoroutineScope,
        onDigit: (String) -> Unit,
        onInitFailed: (() -> Unit)? = null
    ) {
        stop()
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onInitFailed?.invoke()
            return
        }

        job = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferSize = maxOf(minBuf, FRAME_SIZE * 4)
            val sources = intArrayOf(
                MediaRecorder.AudioSource.VOICE_DOWNLINK,
                MediaRecorder.AudioSource.VOICE_CALL,
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.MIC
            )

            var record: AudioRecord? = null
            for (src in sources) {
                try {
                    val candidate = AudioRecord(
                        src,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufferSize
                    )
                    if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                        candidate.startRecording()
                        if (candidate.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            record = candidate
                            break
                        }
                    }
                    candidate.release()
                } catch (_: Exception) {
                }
            }

            if (record == null) {
                onInitFailed?.invoke()
                return@launch
            }
            audioRecord = record

            val frame = ShortArray(FRAME_SIZE)
            var lastCandidate: Char? = null
            var consecutiveCount = 0
            var lastEmittedDigit: Char? = null
            var lastEmittedAt = 0L

            try {
                while (isActive) {
                    val read = record.read(frame, 0, FRAME_SIZE)
                    if (read == FRAME_SIZE) {
                        val digit = detectDigitInFrame(frame, read)
                        if (digit != null) {
                            if (digit == lastCandidate) {
                                consecutiveCount++
                            } else {
                                lastCandidate = digit
                                consecutiveCount = 1
                            }
                            val now = System.currentTimeMillis()
                            if (consecutiveCount >= 2 && (digit != lastEmittedDigit || now - lastEmittedAt >= DEBOUNCE_MS)) {
                                lastEmittedDigit = digit
                                lastEmittedAt = now
                                consecutiveCount = 0
                                onDigit(digit.toString())
                            }
                        } else {
                            lastCandidate = null
                            consecutiveCount = 0
                        }
                    } else {
                        delay(20L)
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { record.stop() } catch (_: Exception) {}
                try { record.release() } catch (_: Exception) {}
                if (audioRecord === record) audioRecord = null
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
    }
}
