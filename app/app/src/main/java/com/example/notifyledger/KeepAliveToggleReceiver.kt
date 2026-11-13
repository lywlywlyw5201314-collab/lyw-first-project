package com.example.notifyledger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 0.5.5: 常驻通知上的「停止保活」按钮(由 [KeepAliveService] 的 PendingIntent 显式送达, 不声明 intent-filter) */
class KeepAliveToggleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        KeepAliveService.setEnabled(context, false)
    }
}
