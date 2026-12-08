package com.souly.hands.core.service

import android.app.*
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.souly.hands.core.network.CommandPoller
import com.souly.hands.core.network.HubApiClient
import com.souly.hands.engines.automation.KillSwitchReceiver
import com.souly.hands.engines.hardware.RamGuardianService
import com.souly.hands.engines.notifications.SoulyRichNotificationManager
import kotlinx.coroutines.*

class SoulyCoreForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var poller: CommandPoller

    override fun onCreate() {
        super.onCreate()
        createChannel()
        SoulyRichNotificationManager(this).ensureChannels()
        val notif = NotificationCompat.Builder(this, "souly_core")
            .setContentTitle("Souly OS v2.7.0 Pro نشط · M13 حارس الرام + TWTE 24/7")
            .setContentText("متصل بـ Souly Hub — مراقبة حية 24/7")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .addAction(
                android.R.drawable.ic_delete,
                "🛑 إيقاف طارئ (Kill Switch)",
                PendingIntent.getBroadcast(
                    this, 9991,
                    Intent(this, KillSwitchReceiver::class.java).apply { action = KillSwitchReceiver.ACTION_KILL_SWITCH },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
        startForeground(1001, notif)
        poller = CommandPoller(this, HubApiClient(this))
        poller.start(scope)
        scope.launch(Dispatchers.IO) {
            delay(20_000L)
            while (isActive) {
                try { RamGuardianService.runPeriodicTick(this@SoulyCoreForegroundService) } catch (_: Exception) {}
                delay(60_000L)
            }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel("souly_core", "Souly Hands Core", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onDestroy() { poller.stop(); scope.cancel(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
