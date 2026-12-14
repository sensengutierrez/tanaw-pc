package com.bench.tanaw.net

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
import com.bench.tanaw.MainActivity
import com.bench.tanaw.R
import com.bench.tanaw.ui.tr

/**
 * A tiny foreground service that keeps the app's process alive — and so the
 * live connection to the PC running — while the viewer is open but minimized.
 * It shows an ongoing notification the whole time; tapping it returns to the
 * app. It owns no connection of its own; it only stops Android from suspending
 * the process in the background.
 */
class ConnectionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pc = intent?.getStringExtra(EXTRA_PC) ?: "PC"
        startForegroundCompat(buildNotification(pc))
        return START_STICKY
    }

    private fun buildNotification(pc: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL, "TanawPC", NotificationManager.IMPORTANCE_LOW,
            ).apply { description = tr("Aktibong koneksyon sa PC", "Active PC connection") }
            nm.createNotificationChannel(ch)
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder
            .setContentTitle(tr("TanawPC — konektado", "TanawPC — connected"))
            .setContentText(tr("Nakatingin sa ", "Watching ") + pc + tr(" · i-tap para buksan", " · tap to open"))
            .setSmallIcon(R.drawable.ic_stat_tanaw)
            .setContentIntent(open)
            .setOngoing(true)
            .setPriority(Notification.PRIORITY_LOW)
            .build()
    }

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(ID, n)
        }
    }

    companion object {
        private const val CHANNEL = "tanaw_connection"
        private const val ID = 42
        private const val EXTRA_PC = "pc"

        /** Keep the connection alive in the background, showing an ongoing notification. */
        fun start(context: Context, pcName: String) {
            val i = Intent(context, ConnectionService::class.java).putExtra(EXTRA_PC, pcName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ConnectionService::class.java))
        }
    }
}
