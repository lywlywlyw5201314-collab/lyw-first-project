package com.example.notifyledger.util

import android.content.Context
import java.io.File

/**
 * 0.5.7: 自检开关(用户主动关闭后, 需手动再开才恢复自检能力)。
 *
 * 标志写「filesDir/selftest.flag」(每读新鲜, 跨进程一致, 与 keepalive.flag 同模式),
 * 不用 SharedPreferences(主进程与 :monitor 进程各自缓存会不一致)。
 * 文件不存在 = 默认「开」。
 *
 * 用法: MainActivity 监控区「开/关 自检」按钮 — 点一下自动关闭自检(结果行清除),
 * 再点一下重新开启; 关闭期间点「自检」只显示提示、不执行。
 */
object SelfTestFlag {

    private const val FLAG_FILE = "selftest.flag"

    /** 标志文件(不存在 = 默认开) */
    private fun flagFile(ctx: Context) = File(ctx.filesDir, FLAG_FILE)

    /** 自检是否开启(默认开: 无文件时返回 true) */
    fun isOn(ctx: Context): Boolean = try {
        val f = flagFile(ctx)
        if (!f.exists()) true else f.readText().trim() == "on"
    } catch (_: Exception) {
        true
    }

    /** 0.5.7: 开/关 自检开关(设置页与首页共用, 纯文件写入, 无副作用) */
    fun setOn(ctx: Context, on: Boolean) {
        val f = flagFile(ctx)
        f.writeText(if (on) "on" else "off")
    }
}
