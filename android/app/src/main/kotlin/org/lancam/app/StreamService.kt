package org.lancam.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import org.lancam.stream.LanCamEngine

/**
 * 推流前台服务（camera 类型）：
 * - 前台通知渠道"推流中" + 停止 action；
 * - WakeLock 防息屏断流；
 * - **引擎实例放 Service companion 持有**：随进程存活，Activity 旋转/销毁不影响推流，
 *   MainActivity 经静态获取（bind 可选，演示壳从简）。
 */
class StreamService : Service() {

    companion object {
        /** 全局唯一引擎实例（companion 持有，防止旋转销毁） */
        @Volatile
        var engine: LanCamEngine? = null
            private set

        /** 获取或创建引擎（幂等） */
        fun obtainEngine(context: Context): LanCamEngine =
            engine ?: synchronized(this) {
                engine ?: LanCamEngine(context.applicationContext).also { engine = it }
            }

        /** 释放并清空引擎（进程退出/用户显式重置时调用） */
        fun releaseEngine() {
            synchronized(this) {
                engine?.release()
                engine = null
            }
        }

        const val CHANNEL_ID = "lancam_stream"
        const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "org.lancam.app.STOP_STREAM"
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // 通知栏"停止推流"：停流 + 结束服务
            engine?.stopStreaming()
            stopSelf()
            return START_NOT_STICKY
        }

        // API 29+ 指定 camera 前台服务类型；26~28 无类型参数
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        acquireWakeLock()
        return START_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ───────────────────────── 通知 ─────────────────────────

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_stream),
                NotificationManager.IMPORTANCE_LOW,
            )
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, StreamService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(getString(R.string.notif_streaming))
            .setContentText("${getString(R.string.app_name)} · ${getString(R.string.notif_channel_stream)}")
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.notif_stop), stopIntent).build())
            .build()
    }

    // ───────────────────────── WakeLock ─────────────────────────

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, "lancam:stream")
            .also { it.acquire(8 * 60 * 60 * 1000L) } // 长推流上限 8h
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
    }
}
