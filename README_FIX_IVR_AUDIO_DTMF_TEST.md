# Souly OS v2.5.1 — FIX-IVR-AUDIO-DTMF-TEST Hotfix

**Author:** Account-2 (`hedrafox5@gmail.com`) — Android & MaaS Engineer  
**Task Code:** `FIX-IVR-AUDIO-DTMF-TEST`  
**Target Device:** OPPO A5s (Android 8.1 / API 27, 3GB RAM, ColorOS)

## 1. Root Causes Identified in v2.5.0
1. **Lost Call State Across Broadcasts:** `IncomingCallReceiver` instantiated a new `IvrCallClientEngine(context)` on every `PHONE_STATE` broadcast, so `EXTRA_STATE_IDLE` never stopped the active TTS/recorder and never reported `ended_at` or `duration_sec`.
2. **Broken OPPO A5s Audio Routing:** `CallAudioRouter` used `MODE_IN_CALL` and only adjusted `STREAM_VOICE_CALL` (not `STREAM_MUSIC`, where Android TTS plays), and `IvrCallClientEngine` spoke immediately after `acceptRingingCall()` with 0ms delay before the cellular audio channel settled.
3. **Missing DTMF Decoder:** Zero DTMF detection existed in v2.5.0; pressing `1` or `2` was never decoded or posted to Souly Hub.
4. **Missing Outbound Test Call:** No `test_outbound_call` command existed to verify live speakerphone TTS audibility from OPPO A5s.

## 2. Changes Delivered in v2.5.1
- `CallAudioRouter.kt`:
  - Saves/restores previous audio mode, speakerphone, mic mute, `STREAM_MUSIC`, and `STREAM_VOICE_CALL`.
  - Requests `AUDIOFOCUS_GAIN_TRANSIENT` (`USAGE_VOICE_COMMUNICATION`), switches to `AudioManager.MODE_IN_COMMUNICATION`, unmutes mic, turns speakerphone ON, and sets both `STREAM_MUSIC` and `STREAM_VOICE_CALL` to max volume.
- `DtmfGoertzelDetector.kt` (NEW):
  - Real-time 8 kHz 16-bit PCM Goertzel DTMF decoder (`N = 205` samples, full 16-key ITU-T frequency matrix, twist + dominance + 2-frame consecutive + 350ms debounce validation).
  - Safe `AudioSource` fallback for OPPO A5s Android 8.1: `VOICE_DOWNLINK` -> `VOICE_CALL` -> `VOICE_COMMUNICATION` -> `MIC`.
  - Includes `synthesizeToneFrame(digit)` for deterministic on-device verification (`ivr_test_dtmf`).
- `IvrCallClientEngine.kt`:
  - Refactored to shared thread-safe singleton (`object IvrCallClientEngine`) tracking `activeCallUuid`, `callStartedAtMs`, `callAnsweredAtMs`, `dtmfPath`, and `pendingOutboundTest`.
  - Adds **1.5s delay (`delay(1500L)`)** after `acceptRingingCall()` before routing audio & speaking Arabic TTS (`ar-EG` / `ar` on `STREAM_MUSIC` with `UtteranceProgressListener`).
  - Launches `DtmfGoertzelDetector` after TTS finishes + 6s `SpeechRecognizer` (`ar-EG`) fallback mapping Arabic/English digits & department words (`واحد/مبيعات` -> `1`, `اتنين/دعم` -> `2`, `صفر/هدرا` -> `0`).
  - Posts detected digits to `POST /hub/api/v1/mobile/calls/{uuid}/dtmf` with automatic fallback to existing `POST /hub/api/v1/mobile/calls/{uuid}/input` on HTTP 404.
  - On `IDLE`, computes real `duration_sec` + UTC `ended_at` and posts to `/api/v1/mobile/calls/{uuid}/end` (fallback `/input`).
  - Implements `startOutboundTestCall(phoneNumber, messageText, delayBeforeSpeakMs, autoHangup)` for live speakerphone TTS verification.
- `IncomingCallReceiver.kt`: Routes `RINGING`, `OFFHOOK`, and `IDLE` to singleton `IvrCallClientEngine`.
- `CommandPoller.kt`: Wires `test_outbound_call` and `ivr_test_dtmf` (bypassing human priority pause) plus lowercase action normalization (`click_coords`, `home`, `back`).
- `MainActivity.kt` & `app/build.gradle.kts`: Updated singleton call and bumped version to `2.5.1` (`versionCode = 251`).

## 3. Optional Laravel 12 Backend Companion Patch (`laravel-patch/`)
Because live `souly-hub/routes/api.php` currently exposes `/calls/{uuid}/input` (and not `/dtmf` or `/end` yet), this bundle includes a standalone Laravel 12 controller (`IvrCallDtmfEndController.php`, zero `extends Controller`) so Account-3 can wire `/api/v1/mobile/calls/{uuid}/dtmf` and `/api/v1/mobile/calls/{uuid}/end` cleanly. Meanwhile, the Android APK already falls back automatically to `/input` if `/dtmf` or `/end` returns 404.
