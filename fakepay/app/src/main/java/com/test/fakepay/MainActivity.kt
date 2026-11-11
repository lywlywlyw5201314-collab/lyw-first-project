package com.test.fakepay

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import androidx.core.app.NotificationCompat

class MainActivity : Activity() {

    private data class Preset(val tag: String, val channel: String, val label: String, val title: String, val text: String)

    private val presets = listOf(
        Preset("wechat", "wechat_ch", "微信", "微信支付", "支付成功 ¥23.50 瑞幸咖啡 12:47"),
        Preset("alipay", "alipay_ch", "支付宝", "支付宝", "支付成功 ¥27.89 星巴克咖啡 12:52"),
        Preset("didipay", "didipay_ch", "滴滴出行", "滴滴出行", "车费已支付 ¥35.50 高德打车"),
        Preset("diditext", "diditext_ch", "滴滴出行", "滴滴出行", "行程结束，车费10块钱"),
        Preset("wechatblock", "wechatblock_ch", "微信", "微信", "支付成功 高德打车 10块钱"),
        Preset("unknown", "unknown_ch", "天气", "天气", "今日晴朗 28°C 东南风3级"),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 支持 adb 直接指定: am start -n com.test.fakepay/.MainActivity --es which wechat|alipay|...
        val which = intent?.getStringExtra("which")
        if (which != null) {
            if (which == "custom") {
                // adb 自定义: --es ntitle '微信支付' --es ntext '20元'
                val t = intent.getStringExtra("ntitle") ?: "微信支付"
                val x = intent.getStringExtra("ntext") ?: "20元"
                post(Preset("custom", "wechat_ch", "微信", t, x))
            } else {
                presets.firstOrNull { it.tag == which }?.let { post(it) }
            }
            finish()
            return
        }
        val column = android.widget.LinearLayout(this)
        column.orientation = android.widget.LinearLayout.VERTICAL
        column.setPadding(32, 32, 32, 32)
        for (p in presets) {
            val b = Button(this)
            b.text = p.tag
            b.setOnClickListener { post(p) }
            column.addView(b, android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        setContentView(column)
    }

    private fun post(p: Preset) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(p.channel, p.label, NotificationManager.IMPORTANCE_HIGH))
        }
        val n = NotificationCompat.Builder(this, p.channel)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(p.title)
            .setContentText(p.text)
            .setAutoCancel(true)
            .build()
        nm.notify((System.currentTimeMillis() % 9000).toInt(), n)
    }
}
