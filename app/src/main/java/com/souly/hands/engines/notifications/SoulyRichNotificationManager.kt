package com.souly.hands.engines.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.souly.hands.ui.NotificationDetailActivity
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

class SoulyRichNotificationManager(private val context: Context) {

    companion object {
        const val KEY_TEXT_REPLY = "souly_reply_text"
        const val ACTION_NOTIF_BTN = "com.souly.hands.ACTION_NOTIF_BTN"
        const val ACTION_NOTIF_REPLY = "com.souly.hands.ACTION_NOTIF_REPLY"

        private val CHANNEL_SPECS = listOf(
            Triple("souly_info", "معلومات سولي (Info)", NotificationManager.IMPORTANCE_DEFAULT),
            Triple("souly_success", "نجاح المهام (Success)", NotificationManager.IMPORTANCE_DEFAULT),
            Triple("souly_alert", "تحذيرات (Alert)", NotificationManager.IMPORTANCE_HIGH),
            Triple("souly_urgent", "تنبيهات عاجلة (Urgent)", NotificationManager.IMPORTANCE_HIGH),
            Triple("souly_permission", "طلبات الموافقة (HITL)", NotificationManager.IMPORTANCE_HIGH),
            Triple("souly_suggestion", "اقتراحات ذكية (Suggestion)", NotificationManager.IMPORTANCE_DEFAULT),
            Triple("souly_report", "التقارير التنفيذية (Report)", NotificationManager.IMPORTANCE_DEFAULT),
            Triple("souly_question", "أسئلة سريعة (Question)", NotificationManager.IMPORTANCE_HIGH),
            Triple("souly_task_progress", "تتبع مهام الحسابات الخمسة", NotificationManager.IMPORTANCE_LOW)
        )

        fun colorForType(type: String): Int = when (type.lowercase()) {
            "info" -> Color.parseColor("#38BDF8")
            "success" -> Color.parseColor("#10B981")
            "alert", "warning" -> Color.parseColor("#F59E0B")
            "urgent" -> Color.parseColor("#EF4444")
            "permission", "hitl" -> Color.parseColor("#8B5CF6")
            "suggestion" -> Color.parseColor("#14B8A6")
            "report" -> Color.parseColor("#3B82F6")
            "question" -> Color.parseColor("#F97316")
            else -> Color.parseColor("#38BDF8")
        }

        fun colorForAccount(account: String): Int = when {
            account.contains("1") || account.contains("hedra.adel", true) -> Color.parseColor("#F59E0B")
            account.contains("2") || account.contains("hedrafox5", true) -> Color.parseColor("#38BDF8")
            account.contains("3") || account.contains("mrhedraadel", true) -> Color.parseColor("#10B981")
            account.contains("4") -> Color.parseColor("#A855F7")
            account.contains("5") -> Color.parseColor("#F43F5E")
            else -> Color.parseColor("#38BDF8")
        }

        fun iconForType(type: String): Int = when (type.lowercase()) {
            "urgent", "alert", "warning" -> android.R.drawable.ic_dialog_alert
            "permission", "hitl" -> android.R.drawable.ic_lock_lock
            "report" -> android.R.drawable.ic_menu_agenda
            "question" -> android.R.drawable.ic_menu_help
            "suggestion" -> android.R.drawable.ic_menu_compass
            "success" -> android.R.drawable.checkbox_on_background
            else -> android.R.drawable.ic_dialog_info
        }
    }

    private val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        for ((id, name, importance) in CHANNEL_SPECS) {
            val ch = NotificationChannel(id, name, importance).apply {
                enableLights(true)
                lightColor = colorForType(id.removePrefix("souly_"))
                enableVibration(id in listOf("souly_urgent", "souly_alert", "souly_permission", "souly_question"))
            }
            nm.createNotificationChannel(ch)
        }
    }

    fun showRichNotification(payload: JSONObject): Int {
        ensureChannels()
        val uuid = payload.optString("uuid", "notif_${System.currentTimeMillis()}")
        val type = payload.optString("type", "info").lowercase()
        val account = payload.optString("account", "Account-2")
        val title = payload.optString("title", "إشعار سولي")
        val shortBody = payload.optString("short_body", payload.optString("body", ""))
        val fullDetails = payload.optString("full_details", shortBody)
        val groupKey = payload.optString("group_key", account)
        val percent = payload.optInt("progress_percent", -1)
        val isProgress = percent in 0..100 || type == "task_progress"
        val sticky = payload.optBoolean("sticky", isProgress || type in listOf("urgent", "permission", "question", "report"))
        val allowInput = payload.optBoolean("allow_text_input", type == "question" || isProgress)
        val speakTts = payload.optBoolean("speak_tts", type == "urgent")

        val channelId = if (isProgress) "souly_task_progress" else when (type) {
            "info", "success", "alert", "urgent", "permission", "suggestion", "report", "question" -> "souly_$type"
            "warning" -> "souly_alert"
            else -> "souly_info"
        }

        val notifId = abs((payload.optString("task_id", uuid)).hashCode()) % 90000 + 2000
        val accentColor = if (isProgress) colorForAccount(account) else colorForType(type)

        // Persist full notification payload locally for Popup / Inbox (AND-2)
        saveToLocalHistory(uuid, notifId, payload)

        val tapIntent = Intent(context, NotificationDetailActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_notification_uuid", uuid)
        }
        val tapPi = PendingIntent.getActivity(context, notifId, tapIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val headerTitle = if (isProgress && percent >= 0) "[$account] $title ($percent%)" else "[$account] $title"

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(iconForType(type))
            .setContentTitle(headerTitle)
            .setContentText(shortBody)
            .setSubText("$account · ${type.uppercase()}")
            .setStyle(NotificationCompat.BigTextStyle().bigText(if (fullDetails.length > shortBody.length) shortBody + "\n" + fullDetails.take(240) else shortBody))
            .setColor(accentColor)
            .setColorized(true)
            .setOngoing(sticky)
            .setAutoCancel(!sticky)
            .setOnlyAlertOnce(isProgress)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setUsesChronometer(isProgress)
            .setGroup("souly_grp_$groupKey")
            .setContentIntent(tapPi)
            .setPriority(if (type in listOf("urgent", "permission", "alert", "question")) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)

        if (isProgress && percent >= 0) {
            builder.setProgress(100, percent.coerceIn(0, 100), false)
        }

        // Action Buttons (up to 3)
        val buttons = payload.optJSONArray("buttons") ?: defaultButtonsFor(type, isProgress)
        for (i in 0 until minOf(buttons.length(), if (allowInput) 2 else 3)) {
            val btn = buttons.optJSONObject(i) ?: continue
            val actId = btn.optString("id", "btn_$i")
            val label = btn.optString("label", "تنفيذ")
            val actIntent = Intent(context, SoulyNotificationActionReceiver::class.java).apply {
                action = ACTION_NOTIF_BTN
                putExtra("uuid", uuid)
                putExtra("notif_id", notifId)
                putExtra("action_id", actId)
                putExtra("account", account)
            }
            val pi = PendingIntent.getBroadcast(context, notifId * 10 + i, actIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(0, label, pi)
        }

        // Direct Inline Text Input (RemoteInput)
        if (allowInput) {
            val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
                .setLabel("اكتب ردك أو توجيهك هنا...")
                .build()
            val replyIntent = Intent(context, SoulyNotificationActionReceiver::class.java).apply {
                action = ACTION_NOTIF_REPLY
                putExtra("uuid", uuid)
                putExtra("notif_id", notifId)
                putExtra("account", account)
            }
            val replyFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val replyPi = PendingIntent.getBroadcast(context, notifId * 10 + 9, replyIntent, replyFlags)
            val replyAction = NotificationCompat.Action.Builder(android.R.drawable.ic_menu_send, "رد سريع ✏️", replyPi)
                .addRemoteInput(remoteInput)
                .build()
            builder.addAction(replyAction)
        }

        nm.notify(notifId, builder.build())

        if (speakTts) {
            speakArabic("$title. $shortBody")
        }
        return notifId
    }

    private fun defaultButtonsFor(type: String, isProgress: Boolean): JSONArray {
        val arr = JSONArray()
        when {
            isProgress -> {
                arr.put(JSONObject().put("id", "pause").put("label", "إيقاف مؤقت"))
                arr.put(JSONObject().put("id", "cancel").put("label", "إلغاء"))
            }
            type == "permission" -> {
                arr.put(JSONObject().put("id", "approve").put("label", "موافقة ✓"))
                arr.put(JSONObject().put("id", "reject").put("label", "رفض ✕"))
            }
            type == "suggestion" -> {
                arr.put(JSONObject().put("id", "execute").put("label", "نفّذ الآن"))
                arr.put(JSONObject().put("id", "dismiss").put("label", "تجاهل"))
            }
            else -> {
                arr.put(JSONObject().put("id", "ack").put("label", "تمت القراءة ✓"))
            }
        }
        return arr
    }

    private fun saveToLocalHistory(uuid: String, notifId: Int, payload: JSONObject) {
        try {
            val prefs = context.getSharedPreferences("souly_notifications_inbox", Context.MODE_PRIVATE)
            val arr = JSONArray(prefs.getString("items", "[]"))
            val entry = JSONObject(payload.toString()).apply {
                put("uuid", uuid)
                put("notif_id", notifId)
                put("received_at_ms", System.currentTimeMillis())
            }
            val next = JSONArray().put(entry)
            for (i in 0 until minOf(arr.length(), 49)) {
                val old = arr.optJSONObject(i) ?: continue
                if (old.optString("uuid") != uuid) next.put(old)
            }
            prefs.edit().putString("items", next.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun speakArabic(text: String) {
        var tts: TextToSpeech? = null
        tts = TextToSpeech(context.applicationContext) { st ->
            if (st == TextToSpeech.SUCCESS) {
                tts?.language = Locale("ar")
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "SOULY_NOTIF_TTS")
            }
        }
    }
}
