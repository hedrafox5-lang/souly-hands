package com.souly.hands.engines.telephony

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.telecom.TelecomManager
import com.souly.hands.core.network.HubApiClient
import com.souly.hands.engines.notifications.SoulyRichNotificationManager
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean

data class OutboundTestSession(
    val phoneNumber: String,
    val messageText: String,
    val delayBeforeSpeakMs: Long,
    val autoHangup: Boolean,
    val createdAtMs: Long = System.currentTimeMillis(),
    var spoken: Boolean = false
)

/**
 * Shared singleton IVR & Outbound Test Call engine so IncomingCallReceiver
 * and CommandPoller share live call state across RINGING -> OFFHOOK -> IDLE.
 */
object IvrCallClientEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var router: CallAudioRouter? = null
    private var dtmfDetector: DtmfGoertzelDetector? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = AtomicBoolean(false)

    @Volatile private var activeCallUuid: String? = null
    @Volatile private var callStartedAtMs: Long = 0L
    @Volatile private var callAnsweredAtMs: Long = 0L
    @Volatile private var isCallActive: Boolean = false
    @Volatile private var pendingOutboundTest: OutboundTestSession? = null

    private val dtmfPath = mutableListOf<String>()
    private var fallbackJob: Job? = null
    private var outboundTimerJob: Job? = null

    fun onIncomingCall(context: Context, callerNumber: String) {
        val appCtx = context.applicationContext
        if (isCallActive && activeCallUuid != null) return

        scope.launch {
            val api = HubApiClient(appCtx)
            val (code, body) = api.postJson("/api/v1/mobile/calls/incoming", JSONObject().apply {
                put("callerNumber", callerNumber)
                put("timestamp", System.currentTimeMillis())
            })
            if (code !in 200..299) return@launch
            val res = try { JSONObject(body) } catch (_: Exception) { return@launch }

            if (res.optString("decision") == "ANSWER_AND_IVR") {
                activeCallUuid = res.optString("call_uuid", "")
                callStartedAtMs = System.currentTimeMillis()
                dtmfPath.clear()
                isCallActive = true

                val tm = appCtx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                if (appCtx.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
                    try { tm.acceptRingingCall() } catch (_: Exception) {}
                }
                callAnsweredAtMs = System.currentTimeMillis()

                // Critical OPPO A5s Android 8.1 fix: wait 1.5s after acceptRingingCall()
                // so cellular audio routing is established before switching speakerphone & TTS.
                delay(1500L)
                if (!isCallActive) return@launch

                val audioRouter = CallAudioRouter(appCtx).also { router = it }
                audioRouter.setAudioRoute(AudioRoute.SPEAKERPHONE)

                val prompt = res.optString(
                    "root_prompt",
                    "مرحباً بك في منظومة سولي، اضغط 1 للمبيعات أو 2 للدعم الفني أو 0 للتحدث مع هدرا"
                )
                speakPrompt(appCtx, prompt) {
                    if (isCallActive && !activeCallUuid.isNullOrBlank()) {
                        startDtmfAndSpeechListening(appCtx)
                    }
                }
            }
        }
    }

    fun onCallOffhook(context: Context) {
        val appCtx = context.applicationContext
        val outbound = pendingOutboundTest
        if (outbound != null && !outbound.spoken) {
            isCallActive = true
            callAnsweredAtMs = System.currentTimeMillis()
            scheduleOutboundPlayback(appCtx, outbound)
        } else if (isCallActive && callAnsweredAtMs == 0L) {
            callAnsweredAtMs = System.currentTimeMillis()
        }
    }

    fun startOutboundTestCall(
        context: Context,
        phoneNumber: String,
        messageText: String,
        delayBeforeSpeakMs: Long = 4500L,
        autoHangup: Boolean = false
    ): JSONObject {
        val appCtx = context.applicationContext
        if (phoneNumber.isBlank()) {
            return JSONObject().put("ok", false).put("error", "missing_phone_number")
        }
        if (appCtx.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            return JSONObject().put("ok", false).put("error", "call_phone_permission_denied")
        }

        val cleanMessage = messageText.ifBlank {
            "مرحباً، هذا اتصال تجريبي حي من منظومة سولي للتحقق من وضوح الصوت على مكبر الصوت."
        }
        val session = OutboundTestSession(
            phoneNumber = phoneNumber.trim(),
            messageText = cleanMessage,
            delayBeforeSpeakMs = delayBeforeSpeakMs.coerceIn(1500L, 20000L),
            autoHangup = autoHangup
        )
        pendingOutboundTest = session
        isCallActive = true
        callStartedAtMs = System.currentTimeMillis()

        try {
            val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(session.phoneNumber)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appCtx.startActivity(callIntent)
        } catch (e: Exception) {
            pendingOutboundTest = null
            isCallActive = false
            return JSONObject().put("ok", false).put("error", "dial_failed: ${e.message}")
        }

        // Safety fallback in case ColorOS delays OFFHOOK broadcast
        scheduleOutboundPlayback(appCtx, session)

        return JSONObject()
            .put("ok", true)
            .put("action", "test_outbound_call")
            .put("phone_number", session.phoneNumber)
            .put("message_text", session.messageText)
            .put("delay_before_speak_ms", session.delayBeforeSpeakMs)
            .put("speakerphone", true)
            .put("status", "dialed_and_tts_scheduled")
    }

    private fun scheduleOutboundPlayback(appCtx: Context, session: OutboundTestSession) {
        outboundTimerJob?.cancel()
        outboundTimerJob = scope.launch {
            delay(session.delayBeforeSpeakMs)
            if (session.spoken || pendingOutboundTest !== session || !isCallActive) return@launch
            session.spoken = true

            val audioRouter = CallAudioRouter(appCtx).also { router = it }
            audioRouter.setAudioRoute(AudioRoute.SPEAKERPHONE)
            delay(1500L)
            if (!isCallActive) return@launch

            speakPrompt(appCtx, session.messageText) {
                try {
                    SoulyRichNotificationManager(appCtx).showRichNotification(
                        JSONObject()
                            .put("title", "اكتمل الاتصال التجريبي ✓")
                            .put("short_body", "تم الاتصال بـ ${session.phoneNumber} وتشغيل رسالة TTS على السبيكر.")
                            .put("account", "Account-2")
                            .put("task_code", "FIX-IVR-AUDIO-DTMF-TEST")
                            .put("progress_percent", 100)
                    )
                } catch (_: Exception) {}

                if (session.autoHangup) {
                    val tm = appCtx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                    if (appCtx.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
                        try {
                            val endCallMethod = tm.javaClass.getMethod("endCall")
                            endCallMethod.invoke(tm)
                        } catch (_: Exception) {}
                    }
                }
            }
        }
    }

    private fun startDtmfAndSpeechListening(appCtx: Context) {
        stopListeners()
        val detector = DtmfGoertzelDetector(appCtx).also { dtmfDetector = it }
        var receivedAnyInput = false

        detector.start(
            scope = scope,
            onDigit = { digit ->
                if (!receivedAnyInput && isCallActive) {
                    receivedAnyInput = true
                    fallbackJob?.cancel()
                    handleDetectedInput(appCtx, digit, "goertzel")
                }
            },
            onInitFailed = {
                if (!receivedAnyInput && isCallActive) {
                    startSpeechFallback(appCtx)
                }
            }
        )

        // If no DTMF tone is heard within 6 seconds, activate SpeechRecognizer fallback
        fallbackJob?.cancel()
        fallbackJob = scope.launch {
            delay(6000L)
            if (!receivedAnyInput && isCallActive) {
                detector.stop()
                startSpeechFallback(appCtx)
            }
        }
    }

    private fun startSpeechFallback(appCtx: Context) {
        mainHandler.post {
            if (!isCallActive) return@post
            if (!SpeechRecognizer.isRecognitionAvailable(appCtx)) return@post
            try {
                speechRecognizer?.destroy()
                val sr = SpeechRecognizer.createSpeechRecognizer(appCtx)
                speechRecognizer = sr
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        // Resume Goertzel listening if speech timed out and call still active
                        if (isCallActive && !activeCallUuid.isNullOrBlank()) {
                            scope.launch {
                                delay(500L)
                                if (isCallActive) startDtmfAndSpeechListening(appCtx)
                            }
                        }
                    }
                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val spoken = matches?.firstOrNull().orEmpty()
                        val mapped = mapSpokenToDigit(spoken)
                        if (mapped != null && isCallActive) {
                            handleDetectedInput(appCtx, mapped, "speech_fallback")
                        } else if (isCallActive) {
                            startDtmfAndSpeechListening(appCtx)
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                }
                sr.startListening(intent)
            } catch (_: Exception) {}
        }
    }

    private fun mapSpokenToDigit(text: String): String? {
        val t = text.lowercase(Locale.ROOT).trim()
        return when {
            t.contains("1") || t.contains("١") || t.contains("واحد") || t.contains("مبيعات") || t.contains("one") -> "1"
            t.contains("2") || t.contains("٢") || t.contains("اتنين") || t.contains("اثنين") || t.contains("دعم") || t.contains("two") -> "2"
            t.contains("0") || t.contains("٠") || t.contains("صفر") || t.contains("هدرا") || t.contains("zero") -> "0"
            t.contains("3") || t.contains("٣") || t.contains("تلاتة") || t.contains("ثلاثة") || t.contains("three") -> "3"
            t.contains("4") || t.contains("٤") || t.contains("اربعة") || t.contains("أربعة") -> "4"
            t.contains("5") || t.contains("٥") || t.contains("خمسة") -> "5"
            t.contains("6") || t.contains("٦") || t.contains("ستة") -> "6"
            t.contains("7") || t.contains("٧") || t.contains("سبعة") -> "7"
            t.contains("8") || t.contains("٨") || t.contains("تمانية") || t.contains("ثمانية") -> "8"
            t.contains("9") || t.contains("٩") || t.contains("تسعة") -> "9"
            else -> null
        }
    }

    private fun handleDetectedInput(appCtx: Context, digit: String, source: String) {
        val uuid = activeCallUuid ?: return
        stopListeners()
        dtmfPath.add(digit)

        scope.launch {
            val api = HubApiClient(appCtx)
            val payload = JSONObject().apply {
                put("dtmf", digit)
                put("digit", digit)
                put("source", source)
                put("call_uuid", uuid)
                put("timestamp", System.currentTimeMillis())
            }
            // Primary route requested by FIX-IVR-AUDIO-DTMF-TEST, with automatic fallback to existing /input route
            var (code, body) = api.postJson("/api/v1/mobile/calls/$uuid/dtmf", payload)
            if (code == 404 || code == 405) {
                val fallback = api.postJson("/api/v1/mobile/calls/$uuid/input", payload)
                code = fallback.first
                body = fallback.second
            }

            if (code in 200..299 && isCallActive) {
                val res = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
                val nextSpeech = res.optString("tts_text").ifBlank { res.optString("title") }
                val action = res.optString("action", "")
                if (nextSpeech.isNotBlank()) {
                    speakPrompt(appCtx, nextSpeech) {
                        if (isCallActive && action != "hangup") {
                            startDtmfAndSpeechListening(appCtx)
                        }
                    }
                } else if (action != "hangup") {
                    startDtmfAndSpeechListening(appCtx)
                }
            }
        }
    }

    fun speakPrompt(context: Context, text: String, onDone: (() -> Unit)? = null) {
        val appCtx = context.applicationContext
        val utteranceId = "IVR_${System.currentTimeMillis()}"

        val speakNow: (TextToSpeech) -> Unit = { engine ->
            try {
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
            } catch (_: Exception) {}

            val egRes = engine.setLanguage(Locale("ar", "EG"))
            if (egRes == TextToSpeech.LANG_MISSING_DATA || egRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale("ar"))
            }
            engine.setSpeechRate(0.95f)
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    if (id == utteranceId) onDone?.invoke()
                }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id == utteranceId) onDone?.invoke()
                }
                override fun onError(id: String?, errorCode: Int) {
                    if (id == utteranceId) onDone?.invoke()
                }
            })
            val params = Bundle().apply {
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        }

        val existing = tts
        if (existing != null && ttsReady.get()) {
            speakNow(existing)
        } else {
            ttsReady.set(false)
            try { tts?.shutdown() } catch (_: Exception) {}
            tts = TextToSpeech(appCtx) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady.set(true)
                    tts?.let(speakNow)
                } else {
                    onDone?.invoke()
                }
            }
        }
    }

    private fun stopListeners() {
        fallbackJob?.cancel()
        fallbackJob = null
        dtmfDetector?.stop()
        dtmfDetector = null
        mainHandler.post {
            try { speechRecognizer?.stopListening() } catch (_: Exception) {}
            try { speechRecognizer?.destroy() } catch (_: Exception) {}
            speechRecognizer = null
        }
    }

    fun onCallEnded(context: Context) {
        val appCtx = context.applicationContext
        val uuid = activeCallUuid
        val refStart = if (callAnsweredAtMs > 0L) callAnsweredAtMs else callStartedAtMs
        val durationSec = if (refStart > 0L) ((System.currentTimeMillis() - refStart) / 1000L).coerceAtLeast(0L) else 0L
        val pathCopy = dtmfPath.toList()

        isCallActive = false
        activeCallUuid = null
        callStartedAtMs = 0L
        callAnsweredAtMs = 0L
        pendingOutboundTest = null
        dtmfPath.clear()

        outboundTimerJob?.cancel()
        outboundTimerJob = null
        stopListeners()

        try { tts?.stop() } catch (_: Exception) {}
        router?.resetAudioRoute()
        router = null

        if (!uuid.isNullOrBlank()) {
            val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val endedAtIso = isoFormat.format(Date())
            scope.launch {
                val api = HubApiClient(appCtx)
                val payload = JSONObject().apply {
                    put("event", "call_ended")
                    put("status", "completed")
                    put("ended_at", endedAtIso)
                    put("duration_sec", durationSec)
                    put("dtmf_path", JSONArray(pathCopy))
                }
                val (code, _) = api.postJson("/api/v1/mobile/calls/$uuid/end", payload)
                if (code == 404 || code == 405) {
                    api.postJson("/api/v1/mobile/calls/$uuid/input", payload)
                }
            }
        }
    }
}
