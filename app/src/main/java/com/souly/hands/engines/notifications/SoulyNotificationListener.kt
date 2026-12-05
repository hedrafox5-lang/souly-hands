package com.souly.hands.engines.notifications

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.souly.hands.core.network.HubApiClient
import kotlinx.coroutines.*
import org.json.JSONObject

class SoulyNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val extras = sbn.notification.extras
        val title = extras.getCharSequence("android.title")?.toString() ?: ""
        val text = extras.getCharSequence("android.text")?.toString() ?: ""
        if (text.isBlank()) return
        val isDeletedMarker = text.contains("This message was deleted", true) || text.contains("تم حذف هذه الرسالة")
        scope.launch {
            HubApiClient(applicationContext).postJson("/api/v1/mobile/notifications/listener", JSONObject().apply {
                put("package_name", sbn.packageName)
                put("title", title)
                put("content", text)
                put("is_deleted_recovered", isDeletedMarker)
            })
        }
    }
}
