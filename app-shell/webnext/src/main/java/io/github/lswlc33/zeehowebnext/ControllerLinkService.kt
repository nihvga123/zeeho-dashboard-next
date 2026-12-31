package io.github.lswlc33.zeehowebnext

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * 只负责把控制器连接留在后台：真正的 GATT 仍由 [ExternalDeviceLinkStore] 持有的
 * [ExternalDeviceLink] 管理。控制器断开/忘记/换车后 stop()，通知随之消失。
 * 其它三个外设模块不走这个服务，保持原来的行为。
 */
class ControllerLinkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        active = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promote()
        return START_NOT_STICKY
    }

    private fun promote() {
        try {
            Notify.ensureChannels(this)
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (error: Exception) {
            android.util.Log.w("ControllerLink", "startForeground failed", error)
            stopSelf()
        }
    }

    private fun buildNotification(): Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val content = launch?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val builder = Notification.Builder(this, Notify.CH_SERVICE)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("控制器连接保持中")
            .setContentText("几何面板正在保持甲胄控制器的蓝牙连接")
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
        if (content != null) builder.setContentIntent(content)
        return builder.build()
    }

    override fun onDestroy() {
        active = false
        super.onDestroy()
    }

    companion object {
        /** 避开充电、后台同步、骑行录制等已有通知 ID。 */
        private const val NOTIFICATION_ID = 1018

        @Volatile
        private var active = false

        fun ensureStarted(context: Context) {
            if (active) return
            val app = context.applicationContext
            try {
                val intent = Intent(app, ControllerLinkService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) app.startForegroundService(intent)
                else app.startService(intent)
            } catch (error: Exception) {
                // 后台/权限限制下系统可以拒绝启动，不能因此让蓝牙流程崩溃。
                android.util.Log.w("ControllerLink", "startForegroundService rejected", error)
            }
        }

        fun stop(context: Context) {
            active = false
            val app = context.applicationContext
            runCatching { app.stopService(Intent(app, ControllerLinkService::class.java)) }
        }

        fun isRunning(): Boolean = active
    }
}
