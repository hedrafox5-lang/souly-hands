package com.souly.hands.engines.automation

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/**
 * Full-screen transparent touch-blocking overlay (TYPE_APPLICATION_OVERLAY) for OPPO A5s (Android 8.1 / API 27).
 * Prevents accidental human touches while AI executes UI automation, while keeping a floating red
 * Emergency Cancel button always clickable on top.
 */
object ScreenLockOverlayManager {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var shieldView: View? = null
    private var shieldParams: WindowManager.LayoutParams? = null
    private var cancelButtonView: View? = null
    private var topPillView: TextView? = null
    private var autoUnlockRunnable: Runnable? = null

    @Volatile
    var isLocked: Boolean = false
        private set

    fun lock(
        context: Context,
        bannerText: String = "🔒 سولي يتحكم في الهاتف الآن — يرجى عدم اللمس",
        autoUnlockSec: Long = 180L
    ): JSONObject {
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(appCtx)) {
            return JSONObject()
                .put("ok", false)
                .put("error", "overlay_permission_required")
                .put("hint", "Enable SYSTEM_ALERT_WINDOW (Draw over other apps) for Souly OS")
        }

        val timeoutSec = autoUnlockSec.coerceIn(15L, 600L)
        mainHandler.post {
            removeViewsLocked(appCtx)
            val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            // 1) Full-screen transparent shield that swallows human touches
            val shield = FrameLayout(appCtx).apply {
                setBackgroundColor(Color.parseColor("#260B1120"))
                isClickable = true
                isFocusable = false
                setOnTouchListener { _, _ -> true }
            }

            val topPill = TextView(appCtx).apply {
                text = bannerText
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(28, 14, 28, 14)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#DD0F172A"))
                    cornerRadius = 40f
                    setStroke(2, Color.parseColor("#38BDF8"))
                }
            }
            val pillLp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = 72
            }
            shield.addView(topPill, pillLp)

            val sParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )

            // 2) Always-clickable floating red emergency cancel button on top
            val cancelBtn = TextView(appCtx).apply {
                text = "🛑 إلغاء التحكم"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(32, 20, 32, 20)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#EF4444"))
                    cornerRadius = 48f
                    setStroke(3, Color.WHITE)
                }
                elevation = 16f
                setOnClickListener {
                    SoulySafetyGuard.triggerKillSwitch()
                    unlock(appCtx)
                    Toast.makeText(appCtx, "🛑 تم إلغاء تحكم AI وإيقاف الأتمتة فوراً", Toast.LENGTH_LONG).show()
                }
            }

            val btnParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                x = 24
                y = 96
            }

            try {
                wm.addView(shield, sParams)
                wm.addView(cancelBtn, btnParams)
                shieldView = shield
                shieldParams = sParams
                cancelButtonView = cancelBtn
                topPillView = topPill
                isLocked = true
                SoulySafetyGuard.screenLockActive = true
                SoulySafetyGuard.humanPausedUntilMs = 0L

                val autoUnlock = Runnable { unlock(appCtx) }
                autoUnlockRunnable = autoUnlock
                mainHandler.postDelayed(autoUnlock, timeoutSec * 1000L)
            } catch (_: Exception) {
                removeViewsLocked(appCtx)
            }
        }

        // Optimistically set active flag immediately so chained commands bypass human pause right away
        isLocked = true
        SoulySafetyGuard.screenLockActive = true
        SoulySafetyGuard.humanPausedUntilMs = 0L

        return JSONObject()
            .put("ok", true)
            .put("screen_locked", true)
            .put("bypass_human_pause", true)
            .put("auto_unlock_sec", timeoutSec)
    }

    fun updateBanner(bannerText: String) {
        if (!isLocked) return
        mainHandler.post {
            topPillView?.text = bannerText
        }
    }

    fun unlock(context: Context): JSONObject {
        val appCtx = context.applicationContext
        isLocked = false
        SoulySafetyGuard.screenLockActive = false
        mainHandler.post {
            removeViewsLocked(appCtx)
        }
        return JSONObject()
            .put("ok", true)
            .put("screen_locked", false)
    }

    /**
     * Temporarily toggles FLAG_NOT_TOUCHABLE on the full-screen shield so Accessibility
     * dispatchGesture (click_coords / swipe) hits the target app while keeping the red cancel button live.
     */
    fun setTouchPassThrough(context: Context, passThrough: Boolean) {
        if (!isLocked) return
        val appCtx = context.applicationContext
        mainHandler.post {
            val view = shieldView ?: return@post
            val params = shieldParams ?: return@post
            val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            if (passThrough) {
                params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            } else {
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            }
            try {
                wm.updateViewLayout(view, params)
            } catch (_: Exception) {}
        }
    }

    private fun removeViewsLocked(appCtx: Context) {
        autoUnlockRunnable?.let { mainHandler.removeCallbacks(it) }
        autoUnlockRunnable = null
        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        cancelButtonView?.let {
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        shieldView?.let {
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        cancelButtonView = null
        topPillView = null
        shieldView = null
        shieldParams = null
        isLocked = false
        SoulySafetyGuard.screenLockActive = false
    }
}
