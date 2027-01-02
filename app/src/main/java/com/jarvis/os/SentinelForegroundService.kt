package com.jarvis.os

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

class SentinelForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "jarvis_os_sentinel"
        const val NOTIF_ID = 4001
        const val ACTION_START = "com.jarvis.os.START_SENTINEL"
        const val ACTION_STOP = "com.jarvis.os.STOP_SENTINEL"

        fun start(context: Context): Boolean {
            val i = Intent(context, SentinelForegroundService::class.java).apply { action = ACTION_START }
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i)
                else context.startService(i)
                true
            } catch (t: Throwable) {
                JarvisState.fgsRunning = false
                JarvisState.lastKillEvent = "تعذر تشغيل FGS: ${t.javaClass.simpleName}"
                false
            }
        }

        fun stop(context: Context) {
            JarvisState.fgsRunning = false
            try {
                context.stopService(Intent(context, SentinelForegroundService::class.java))
            } catch (_: Throwable) {
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            JarvisState.fgsRunning = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        val n = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, n)
            }
            JarvisState.fgsRunning = true
            JarvisTileService.requestSync(this)
        } catch (_: Throwable) {
            JarvisState.fgsRunning = false
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        JarvisState.fgsRunning = false
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "JARVIS Silent Sentinel", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val openPi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, SentinelForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_jarvis)
            .setContentTitle("JARVIS OS نشط (صامت)")
            .setContentText("يلتقط الرسائل غير المقروءة بدون صحّين زرقاء")
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(0, "إيقاف فوري", stopPi)
            .build()
    }
}
