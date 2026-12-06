# Souly OS v2.6.0 — SOULY-OS-CONTROL-PRO + Critical `BUS-010854` Bug Fix

**Author:** Account-2 (`hedrafox5@gmail.com`) — Android & MaaS Engineer  
**Task Code:** `SOULY-OS-CONTROL-PRO` (includes all `FIX-IVR-AUDIO-DTMF-TEST` v2.5.1 fixes)  
**Target Device:** OPPO A5s (Android 8.1 / API 27, 3GB RAM, ColorOS)

## 1. Critical Bug Fix (`BUS-010854` — Infinite Command Replay & Row Overwrite)
- **Root Cause:** `CommandPoller.kt` posted command responses to `/api/v1/mobile/commands/{uuid}/response`, which triggered MariaDB implicit BIGINT coercion (`WHERE id = $ident OR uuid = $ident`) when a UUID started with digits (e.g., `5dfc...` overwrote row `#5` and left row `#54` stuck `queued` forever, replaying infinitely).
- **Android-Side Permanent Fix (`CommandPoller.kt`):**
  1. Prefers the exact numeric primary key `id` (`/api/v1/mobile/commands/{id}/response`) whenever `id > 0` AND sends both `command_id` and `command_uuid` in the JSON body (works safely both BEFORE and AFTER Account-4's server patch is deployed!).
  2. Added an in-memory 250-entry **anti-replay deduplication cache** (`executedCache`) so any command already executed on-device is NEVER re-executed in an infinite loop (only safely re-acknowledged at most once per 60s).
  3. Hardened `extractPayload()` to parse `payload_json` safely whether delivered as a JSON object, JSON string, or empty array `[]`.

## 2. New v2.6.0 Capabilities
- **`screen_lock` / `screen_unlock` (`ScreenLockOverlayManager.kt`):**
  - Full-screen transparent touch-blocking shield (`WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY`) with top banner (`🔒 سولي يتحكم في الهاتف الآن — يرجى عدم اللمس`) and a separate always-clickable **floating red emergency cancel button** (`🛑 إلغاء التحكم`) that unlocks immediately and activates `SoulySafetyGuard.triggerKillSwitch()`.
  - Auto-unlock safety watchdog (default 180s, configurable `auto_unlock_sec`).
  - Automatically bypasses `human_priority_pause_active` in `SoulySafetyGuard` while locked.
  - Dynamically toggles `FLAG_NOT_TOUCHABLE` on the shield during `click_coords`/`swipe` `dispatchGesture` calls so AI gestures hit the target app while keeping the red emergency button clickable.
- **`running_apps` (`SoulyAccessibilityService.collectRunningApps`):**
  - Returns `foreground_package`, `foreground_app_name`, and up to 20 recent/running apps via `AccessibilityService` + `UsageStatsManager` (last 30 min) with `ActivityManager.runningAppProcesses` fallback.
- **All 9 Core Tools Hardened & Normalized (lowercase):**
  1. `running_apps`
  2. `list_apps`
  3. `open_app` (`package` / `package_name` / `pkg`)
  4. `switch_app` / `recents` / `home` / `back` / `global_action`
  5. `screen_lock` / `screen_unlock`
  6. `task_progress` / `show_notification` / `notify` (create & in-place update)
  7. `dump_tree` / `get_ui_tree`
  8. `click_text` / `click_coords` / `click_xy` / `click_id`
  9. `swipe` / `type_text`
  - Plus `verify_9tools` (live readiness self-check), `test_outbound_call`, `ivr_test_dtmf`, `emergency_kill`, `resume_automation`, `run_macro`.

## 3. Build & Deploy Notes
This ZIP is a unified bundle containing **both v2.5.1 (IVR/DTMF/Outbound Test Call) and v2.6.0 (Control Pro + `BUS-010854` fix)**. Extract over `hedrafox5-lang/souly-hands` and push to `main` via Termux (`~/.config/souly/gh_token`) to trigger `.github/workflows/build-apk.yml` and build `app-debug.apk` (version `2.6.0` / `versionCode 260`).
