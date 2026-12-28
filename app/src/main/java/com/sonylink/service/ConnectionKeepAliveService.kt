package com.sonylink.service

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
import com.sonylink.MainActivity
import com.sonylink.R

/**
 * Lightweight, compliant Android ForegroundService active ONLY while connected to the camera.
 * Prevents short app switches (e.g., replying on WeChat / checking maps) from severing the
 * active USB MTP handle or FTP socket, and stops immediately upon disconnect or 3-min idle sleep.
 */
class ConnectionKeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val subtitle = intent?.getStringExtra(EXTRA_SUBTITLE) ?: "保持相机连接就绪（后台暂停刷新）"
        val notification = buildNotification(subtitle)

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }

        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "相机连接维持",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "仅在已连接 A7C2 期间维持短时后台连接"
                setShowBadge(false)
            }
            mgr.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(subtitle: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingOpen = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("SonyLink · 已连接 A7C2")
            .setContentText(subtitle)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pendingOpen)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "sonylink_active_connection"
        private const val NOTIFICATION_ID = 7002
        private const val ACTION_STOP = "com.sonylink.action.STOP_KEEP_ALIVE"
        private const val EXTRA_SUBTITLE = "extra_subtitle"

        fun startOrUpdate(context: Context, subtitle: String) {
            runCatching {
                val intent = Intent(context, ConnectionKeepAliveService::class.java).apply {
                    putExtra(EXTRA_SUBTITLE, subtitle)
                }
                context.startForegroundService(intent)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, ConnectionKeepAliveService::class.java))
            }
        }
    }
}
