package com.example.notifyledger

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.notifyledger.util.MonitorLog

/**
 * 0.5.5: 后台保活前台服务 (foregroundServiceType=dataSync) —
 * 让通知监听器进程常驻, 修复手机侧 ROM 后台杀进程导致的「服务未启动 / 服务已断开」。
 *
 * - 打开 app 时自动拉起 (MainActivity.onCreate), 即「打开 app 自愈」;
 * - 常驻通知「神迹账后台监控」(低重要度, 不响不震动), 点通知回 app, 点「停止保活」按钮关闭;
 * - 设备重启 / 本应用更新完成后由 [BootReceiver] 重新拉起;
 * - 开关在设置页「后台保活」卡, 默认开。
 * 注意: Android 15+ 对 dataSync 前台服务有 6 小时限额, 到期后下次打开 app 会自动重新拉起。
 */
class KeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            startForeground(NOTIF_ID, buildNotification())
            markRunning(true)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        markRunning(false)
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL, "神迹账后台保活", NotificationManager.IMPORTANCE_LOW).apply {
            description = "通知监听器常驻进程 (不响不震动)"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getBroadcast(
            this, 1, Intent(this, KeepAliveToggleReceiver::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("神迹账后台监控")
            .setContentText("通知监听器常驻 · 支付弹窗自动入账")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .addAction(0, "停止保活", stop)
            .build()
    }

    private fun markRunning(running: Boolean) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_RUNNING, running)
            .apply()
    }

    companion object {
        const val ACTION_STOP = "com.example.notifyledger.KEEPALIVE_STOP"
        private const val CHANNEL = "keepalive"
        private const val NOTIF_ID = 4242
        private const val PREFS = "notifyledger_settings"
        private const val KEY_ENABLED = "keepalive_enabled"
        private const val KEY_RUNNING = "keepalive_running"

        /** 保活开关(默认开: 打开 app 时自动拉起) */
        fun isOn(ctx: Context): Boolean =
            ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_ENABLED, true)

        /** 保活服务是否正在运行(由服务自身写入, 设置页展示用) */
        fun isRunning(ctx: Context): Boolean =
            ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_RUNNING, false)

        /** 0.5.5: 打开 app / 重启时自动拉起保活服务 — 仅在「开关开」且「通知使用权已授予」时执行 */
        fun ensureStarted(ctx: Context) {
            if (!isOn(ctx)) return
            if (!MonitorLog.isListenerGranted(ctx)) return
            ctx.startForegroundService(Intent(ctx, KeepAliveService::class.java))
        }

        /** 设置页开关: 开=拉起保活; 关=停止并移除常驻通知 */
        fun setEnabled(ctx: Context, on: Boolean) {
            ctx.getSharedPreferences(PREFS, 0).edit()
                .putBoolean(KEY_ENABLED, on)
                .apply()
            if (on) {
                ensureStarted(ctx)
            } else {
                ctx.startService(Intent(ctx, KeepAliveService::class.java).setAction(ACTION_STOP))
                ctx.getSharedPreferences(PREFS, 0).edit()
                    .putBoolean(KEY_RUNNING, false)
                    .apply()
            }
        }
    }
}
