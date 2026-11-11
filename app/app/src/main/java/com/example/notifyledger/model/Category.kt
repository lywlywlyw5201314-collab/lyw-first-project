package com.example.notifyledger.model

/** 支出分类(与 web 端 parser.js 的 CATEGORIES 对应)。
 *  注: LearnedRule / ClassifyResult 存的是「标签字符串」, 不再限定为本枚举 ——
 *  用户自定义分类(≤10 个, [CustomCategories])与「娱乐」之外的新标签也能安全流通。
 */
enum class Category(val label: String) {
    DINING("餐饮"),
    SHOPPING("购物"),
    TRANSPORT("交通"),
    LIFE("生活"),
    ENTERTAINMENT("娱乐"),
    OTHER("其他");

    companion object {
        /** 分类中文标签(与枚举序一致), 供弹窗选择器/规则页/账单筛选共用。 */
        val CAT_LABELS: List<String> = entries.map { it.label }

        /** 按中文标签解析, 找不到返回 OTHER(仅用于内置默认规则匹配; 自定义分类不走这里)。 */
        fun fromLabel(label: String?): Category =
            entries.firstOrNull { it.label == label } ?: OTHER

        /** 全部可选分类标签 = 内置 6 个 + 用户自定义(SharedPreferences, 上限 10)。 */
        fun allLabels(ctx: android.content.Context): List<String> =
            CAT_LABELS + CustomCategories.all(ctx)
    }
}
