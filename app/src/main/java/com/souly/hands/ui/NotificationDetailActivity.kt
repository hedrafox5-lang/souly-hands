package com.souly.hands.ui

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.souly.hands.R
import com.souly.hands.core.network.HubApiClient
import com.souly.hands.engines.notifications.SoulyRichNotificationManager
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

class NotificationDetailActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uuid = intent.getStringExtra("open_notification_uuid") ?: ""
        val item = findNotification(uuid)

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B1324"))
            layoutDirection = android.view.View.LAYOUT_DIRECTION_RTL
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(42, 42, 42, 42)
        }
        root.addView(box)

        val account = item?.optString("account", "Account-2") ?: "Souly OS"
        val type = item?.optString("type", "info") ?: "info"
        val title = item?.optString("title", "تفاصيل الإشعار") ?: "تفاصيل الإشعار"
        val body = item?.optString("full_details", item.optString("short_body", "لا توجد تفاصيل إضافية")) ?: ""
        val percent = item?.optInt("progress_percent", -1) ?: -1
        val notifId = item?.optInt("notif_id", 0) ?: 0

        box.addView(TextView(this).apply {
            text = "● $account  ·  ${type.uppercase()}"
            setTextColor(SoulyRichNotificationManager.colorForAccount(account))
            textSize = 13f
            setPadding(0, 0, 0, 12)
        })

        box.addView(TextView(this).apply {
            text = title
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 19f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, 16)
        })

        if (percent in 0..100) {
            box.addView(TextView(this).apply {
                text = "نسبة الإنجاز: $percent%"
                setTextColor(Color.parseColor("#38BDF8"))
                textSize = 13f
            })
            box.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = percent
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 30).apply { bottomMargin = 20 }
            })
        }

        box.addView(TextView(this).apply {
            text = body
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 14f
            setBackgroundResource(R.drawable.bg_glass_3d_card)
            setPadding(28, 28, 28, 28)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 22 }
        })

        val etReply = EditText(this).apply {
            hint = "اكتب ردك أو توجيهك للحساب..."
            setTextColor(Color.parseColor("#F8FAFC"))
            setHintTextColor(Color.parseColor("#64748B"))
            setBackgroundResource(R.drawable.bg_input)
            setPadding(24, 20, 24, 20)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 20 }
        }
        box.addView(etReply)

        val sendDecision = { actionId: String ->
            CoroutineScope(Dispatchers.IO).launch {
                HubApiClient(applicationContext).postJson("/api/v1/notifications/$uuid/action", JSONObject().apply {
                    put("uuid", uuid)
                    put("account", account)
                    put("action_id", actionId)
                    put("reply_text", etReply.text.toString().trim())
                })
            }
            if (notifId > 0) {
                (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(notifId)
            }
            Toast.makeText(this, "تم إرسال قرارك ($actionId) إلى Souly Hub", Toast.LENGTH_SHORT).show()
            finish()
        }

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(Button(this).apply {
            text = "اعتماد / إرسال ✓"
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.bg_btn_primary)
            layoutParams = LinearLayout.LayoutParams(0, 120, 1f).apply { marginEnd = 10 }
            setOnClickListener { sendDecision("approve") }
        })
        btnRow.addView(Button(this).apply {
            text = "نسخ"
            setTextColor(Color.parseColor("#38BDF8"))
            setBackgroundResource(R.drawable.bg_btn_outline)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 120).apply { marginEnd = 10 }
            setOnClickListener {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("SoulyReport", "$title\n$body"))
                Toast.makeText(this@NotificationDetailActivity, "تم نسخ التفاصيل", Toast.LENGTH_SHORT).show()
            }
        })
        btnRow.addView(Button(this).apply {
            text = "أرشفة"
            setTextColor(Color.parseColor("#F59E0B"))
            setBackgroundResource(R.drawable.bg_btn_outline)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 120)
            setOnClickListener { sendDecision("ack") }
        })
        box.addView(btnRow)
        setContentView(root)
    }

    private fun findNotification(uuid: String): JSONObject? {
        val prefs = getSharedPreferences("souly_notifications_inbox", Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString("items", "[]"))
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("uuid") == uuid) return o
        }
        return if (arr.length() > 0) arr.optJSONObject(0) else null
    }
}
