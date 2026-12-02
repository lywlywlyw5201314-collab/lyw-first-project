package com.example.notifyledger.util

import android.content.Context
import java.io.File

/**
 * 0.7.6: 新手引导的「已完成」状态(用户反馈: 设置页东西太多, 教用户那步更新后没必要一直占位置)。
 *
 * 与 selftest.flag 同模式, 用 filesDir 下的标志文件(主进程读写, 无需跨进程共享):
 *  - setup.flag 内容 "done" = 引导已完成, 设置页收起「新手引导 / 使用方法」两节, 只留一行重新查看入口。
 *  - setup.checked 存在 = 已做过一次「升级判定」: 本版首次打开时若通知使用权已开启, 视为老用户已完成引导
 *    (升级上来的用户不需要再看一遍教程), 否则保留引导。
 *
 * 完成时机: ① 通知链路自检通过; ② 用户点「已经会用了, 隐藏引导」; ③ 升级用户首次打开自动判定。
 */
object SetupState {

    private const val FLAG_FILE = "setup.flag"
    private const val CHECKED_FILE = "setup.checked"

    private fun flagFile(ctx: Context) = File(ctx.filesDir, FLAG_FILE)
    private fun checkedFile(ctx: Context) = File(ctx.filesDir, CHECKED_FILE)

    /** 引导是否已完成(文件不存在 = 未完成) */
    fun isDone(ctx: Context): Boolean = try {
        val f = flagFile(ctx)
        f.exists() && f.readText().trim() == "done"
    } catch (_: Exception) {
        false
    }

    /** 标记引导完成 / 清除(清除后引导重新显示) */
    fun setDone(ctx: Context, done: Boolean) {
        try {
            val f = flagFile(ctx)
            if (done) f.writeText("done") else if (f.exists()) f.delete()
        } catch (_: Exception) {
            // 标志写失败不影响主流程, 下次进入顶多再显示一次引导
        }
    }

    /** 是否已做过升级判定 */
    fun isChecked(ctx: Context): Boolean = try {
        checkedFile(ctx).exists()
    } catch (_: Exception) {
        false
    }

    fun markChecked(ctx: Context) {
        try {
            checkedFile(ctx).writeText("1")
        } catch (_: Exception) {
            // 忽略
        }
    }
}