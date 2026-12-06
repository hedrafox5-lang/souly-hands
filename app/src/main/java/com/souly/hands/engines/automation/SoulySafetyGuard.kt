package com.souly.hands.engines.automation

import android.content.Context
import com.souly.hands.engines.notifications.SoulyRichNotificationManager
import org.json.JSONObject

object SoulySafetyGuard {
    @Volatile var killSwitchActive: Boolean = false
    @Volatile var humanPausedUntilMs: Long = 0L
    @Volatile var isAutomationActing: Boolean = false
    @Volatile var screenLockActive: Boolean = false

    private val SENSITIVE_KEYWORDS = listOf(
        "تحويل", "دفع", "سداد", "شراء", "حذف", "مسح نهائي", "إرسال حملة", "تأكيد الدفع",
        "transfer", "pay now", "purchase", "delete", "send money", "confirm payment", "remove account"
    )

    fun triggerKillSwitch() {
        killSwitchActive = true
        screenLockActive = false
    }

    fun resetKillSwitch() {
        killSwitchActive = false
    }

    fun markHumanTouch() {
        if (!isAutomationActing && !screenLockActive) {
            humanPausedUntilMs = System.currentTimeMillis() + 15_000L
        }
    }

    fun remainingHumanPauseMs(): Long {
        if (screenLockActive) return 0L
        val rem = humanPausedUntilMs - System.currentTimeMillis()
        return if (rem > 0) rem else 0L
    }

    fun isHumanPaused(): Boolean = !screenLockActive && remainingHumanPauseMs() > 0L

    fun matchedSensitiveKeyword(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val low = text.lowercase()
        return SENSITIVE_KEYWORDS.firstOrNull { low.contains(it.lowercase()) }
    }

    fun blockWithHitl(context: Context, action: String, target: String, keyword: String): JSONObject {
        SoulyRichNotificationManager(context).showRichNotification(JSONObject().apply {
            put("uuid", "guardrail_${System.currentTimeMillis()}")
            put("account", "Account-2")
            put("type", "permission")
            put("title", "🔐 حارس الأمان أوقف إجراءً حساساً!")
            put("short_body", "تم إيقاف ($action) على ($target) لتطابقه مع ($keyword)")
            put("full_details", "أوقف نظام Action Guardrails التنفيذ التلقائي قبل لمس عنصر حساس:\n• الإجراء: $action\n• العنصر: $target\n• الكلمة المحمية: $keyword\n\nاضغط موافقة إذا أردت السماح به أو رفض للإلغاء.")
            put("sticky", true)
            put("allow_text_input", true)
        })
        return JSONObject()
            .put("ok", false)
            .put("blocked_by_guardrail", true)
            .put("matched_keyword", keyword)
            .put("reason", "sensitive_action_requires_hitl")
    }
}
