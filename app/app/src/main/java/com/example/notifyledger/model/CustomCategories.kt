package com.example.notifyledger.model

import android.content.Context

/** 用户自定义分类(账本页「常用分类」可增删): 存 SharedPreferences, 上限 [MAX_SIZE] 个。
 *  与内置标签([Category.CAT_LABELS])查重: 重名拒绝, 避免 账本/账单/规则/分析 各处筛选错乱。
 *  存储: "names" 集合(当前全部) + "order" 分隔串(保添加顺序, all() 顺序即界面顺序)。
 */
object CustomCategories {
    private const val PREFS = "custom_categories"
    const val MAX_SIZE = 10
    private const val KEY_NAMES = "names"
    private const val KEY_ORDER = "order"
    private const val SEP = '\u0001'

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 按添加顺序返回全部自定义分类名 */
    fun all(ctx: Context): List<String> {
        val p = prefs(ctx)
        val names = p.getStringSet(KEY_NAMES, emptySet()) ?: emptySet()
        val order = p.getString(KEY_ORDER, "") ?: ""
        return if (order.isEmpty()) names.toList()
        else order.split(SEP).filter { it.isNotEmpty() && it in names }
    }

    /** 新增。返回 null 成功; 否则返回拒绝原因(已存在 / 已达上限 / 空名 / 太长)。 */
    fun add(ctx: Context, name: String): String? {
        val n = name.trim()
        if (n.isEmpty()) return "名称不能为空"
        if (n.length > 12) return "名称太长(≤12 字)"
        val existing = all(ctx).toSet()
        if (n in Category.CAT_LABELS || n in existing) return "分类「$n」已存在"
        if (existing.size >= MAX_SIZE) return "最多 ${MAX_SIZE} 个自定义分类"
        val p = prefs(ctx)
        p.edit()
            .putStringSet(KEY_NAMES, existing + n)
            .putString(KEY_ORDER, (p.getString(KEY_ORDER, "") ?: "").let {
                if (it.isEmpty()) n else it + SEP + n
            })
            .apply()
        return null
    }

    /** 删除。返回 true 表示确实删掉了。 */
    fun remove(ctx: Context, name: String): Boolean {
        val p = prefs(ctx)
        val original = p.getStringSet(KEY_NAMES, emptySet()) ?: emptySet()
        if (name !in original) return false
        val names = original - name
        val order = (p.getString(KEY_ORDER, "") ?: "")
            .split(SEP).filter { it.isNotEmpty() && it in names }.joinToString(SEP.toString())
        p.edit().putStringSet(KEY_NAMES, names).putString(KEY_ORDER, order).apply()
        return true
    }
}
