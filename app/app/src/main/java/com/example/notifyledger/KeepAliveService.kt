package com.example.notifyledger

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Process
import androidx.core.app.NotificationCompat
import com.example.notifyledger.util.MonitorLog
import java.io.File

/**
 * 0.5.6: 常驻监控前台服务(前台类型 dataSync) — 与通知监听器同处独立 `:monitor` 进程。
 *
 * 用户选择权(设置页「常驻监控」卡):
 * - 开 = 常驻: 监听服务与保活服务都在 `:monitor` 进程。从最近任务划掉本应用(删后台)
 *   只杀主进程, `:monitor` 不受影响, 通知弹窗继续被识别;
 * - 关 = 自动断开: 杀掉 `:monitor` 进程(Process.killProcess) + 常驻通知消失。
 *   注意: NotificationListenerService 是系统托管的绑定服务, 进程被杀后系统会**重新拉起**
 *   `:monitor` 并重新绑定监听(只要「通知使用权」仍授予), 所以「杀进程」本身停不掉监听。
 *   真正的「关 = 不再识别」由 [NotificationLedgerService.onNotificationPosted] 顶部的
 *   开关门实现: 关态时监听器待机, 所有弹窗不记录/不判定/不写库(等效断开)。
 *
 * 开关联动:
 * - 打开 app 时自动拉起(仅「开关开」且「通知使用权已授予」);
 * - 设备重启 / 本应用更新完成后由 [BootReceiver] 重新拉起;
 * - 常驻通知「神迹账后台监控」(低重要度, 不响不震动), 点通知回 app, 点「停止监控」按钮关闭。
 *
 * 0.5.6 起开关状态写「filesDir 标志文件」(每读新鲜, 跨进程一致), 不再用 SharedPreferences
 * (主进程与 :monitor 进程各自缓存会不一致)。
 * 注意: Android 15+ 对 dataSync 前台服务有 6 小时限额, 到期后下次打开 app 会自动重新拉起。
 */
class KeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 0.5.6: 开关标志文件为最终依据 — 若已被用户关闭, 任何迟到的拉起都停止并自杀,
        // 防止 setEnabled(false) 与旧 start 请求竞争时进程「复活」。
        if (!isOn(this)) {
            stopSelf()
            Process.killProcess(Process.myPid())
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            // 0.5.6: 「关闭 = 自动断开服务连接」— 先落状态文件, 再杀掉整个 :monitor 进程
            // (监听服务 NotificationLedgerService 与本服务同进程, 随进程一起消亡,
            //  系统随即解绑通知监听 → 弹窗不再被识别)。
            MonitorLog.setStatus(this, MonitorLog.S_DISCONNECTED)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            Process.killProcess(Process.myPid())
        } else {
            startForeground(NOTIF_ID, buildNotification())
            // 0.5.6: 开关开 → 监听常驻, 状态标「已连接」+ 广播。
            // (修复: 开关由关切到开时, 监听服务早已随系统重绑而连接、onListenerConnected 不会重发,
            //  若不在此显式置位, 小窗/设置页状态会滞留「已断开」。)
            MonitorLog.setStatus(this, MonitorLog.S_CONNECTED)
            sendBroadcast(Intent(NotificationLedgerService.ACTION_MONITOR_UPDATED))
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL, "神迹账常驻监控", NotificationManager.IMPORTANCE_LOW).apply {
            description = "常驻监控进程 (:monitor, 不响不震动)"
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
            .setContentTitle("神迹账常驻监控")
            .setContentText("删后台仍在 · 支付弹窗自动入账")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .addAction(0, "停止监控", stop)
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.example.notifyledger.KEEPALIVE_STOP"
        private const val CHANNEL = "keepalive"
        private const val NOTIF_ID = 4242
        private const val FLAG_FILE = "keepalive.flag"

        /** 0.5.6: 开关标志文件(on/off), 跨进程每读新鲜; 不存在 = 默认开 */
        private fun flagFile(ctx: Context) = File(ctx.filesDir, FLAG_FILE)

        /** 常驻监控开关(默认开: 打开 app 时自动拉起; 用户可在设置页关闭 = 自动断开服务) */
        fun isOn(ctx: Context): Boolean = try {
            val f = flagFile(ctx)
            if (!f.exists()) true else f.readText().trim() == "on"
        } catch (_: Exception) {
            true
        }

        /** 0.5.6: 常驻进程是否真的活着 — 活查 `:monitor` 进程(而非旧 prefs 标志), 设置页展示用 */
        fun isRunning(ctx: Context): Boolean {
            val target = ctx.packageName + ":monitor"
            val procs = (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
                .runningAppProcesses ?: return false
            return procs.any { it.processName == target }
        }

        /** 0.5.5: 打开 app / 重启时自动拉起常驻监控 — 仅在「开关开」且「通知使用权已授予」时执行 */
        fun ensureStarted(ctx: Context) {
            if (!isOn(ctx)) return
            if (!MonitorLog.isListenerGranted(ctx)) return
            ctx.startForegroundService(Intent(ctx, KeepAliveService::class.java))
        }

        /** 0.5.6: 设置页开关: 开=写标志 on 并拉起 :monitor 常驻; 关=写标志 off 并杀掉 :monitor。
         *  关态「不再识别」的真正保证在 [NotificationLedgerService.onNotificationPosted] 顶部的
         *  开关门(系统会重绑监听、杀进程停不掉), 杀进程只是顺带清掉常驻通知。 */
        fun setEnabled(ctx: Context, on: Boolean) {
            val f = flagFile(ctx)
            f.writeText(if (on) "on" else "off")
            if (on) {
                ensureStarted(ctx)
            } else {
                ctx.startService(Intent(ctx, KeepAliveService::class.java).setAction(ACTION_STOP))
            }
        }
    }
}
