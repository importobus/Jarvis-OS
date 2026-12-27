package com.jarvis.os

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings Tile: launches JarvisAssistActivity directly over any app
 * (Instagram, Alibaba, WhatsApp, etc.) with live status subtitle reflection.
 */
class JarvisTileService : TileService() {

    companion object {
        fun requestSync(context: Context) {
            try {
                val appCtx = context.applicationContext
                requestListeningState(appCtx, ComponentName(appCtx, JarvisTileService::class.java))
            } catch (_: Throwable) {
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val liveActive = GeminiLiveClient.isActive()
        val skydiveActive = SkydiveEngine.isSessionActive()
        tile.state = if (liveActive || skydiveActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                liveActive -> "بث حي نشط"
                skydiveActive -> "Skydive نشط"
                JarvisState.fgsRunning -> "الحارس نشط"
                else -> "اضغط للتنفيذ"
            }
        }
        try {
            tile.updateTile()
        } catch (_: Throwable) {
        }
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, JarvisAssistActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("from_qs_tile", true)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    4401,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (_: Throwable) {
            try { startActivity(intent) } catch (_: Throwable) {}
        }
    }
}
