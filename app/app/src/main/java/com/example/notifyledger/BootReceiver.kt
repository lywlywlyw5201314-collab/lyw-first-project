package com.example.notifyledger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 0.5.5: 设备重启 / 本应用更新完成后重新拉起保活 —
 * BOOT_COMPLETED(开机)、QUICKBOOT_POWERON(HTC 部分 ROM 开机)、MY_PACKAGE_REPLACED(更新安装后)。
 * 实际是否拉起由 [KeepAliveService.ensureStarted] 决定: 需「保活开关开」且「通知使用权已授予」,
 * 未授权时静默跳过(不弹任何请求)。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_MY_PACKAGE_REPLACED -> KeepAliveService.ensureStarted(context)
        }
    }
}
