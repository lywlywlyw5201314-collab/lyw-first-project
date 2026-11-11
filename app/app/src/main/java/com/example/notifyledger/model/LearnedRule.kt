package com.example.notifyledger.model

/** 用户纠正后学到的分类规则(镜像 parser.js 的 {merchant, category})。
 *  category 是「分类标签字符串」: 内置标签(餐饮/购物/交通/生活/娱乐/其他)或用户自定义分类 ——
 *  存字符串而非 [Category] 枚举, 自定义分类不会在落库/读库时被冲掉。
 */
data class LearnedRule(
    val merchant: String,
    val category: String
)
