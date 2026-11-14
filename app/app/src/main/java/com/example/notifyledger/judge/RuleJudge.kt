package com.example.notifyledger.judge

import com.example.notifyledger.model.LedgerEntry
import com.example.notifyledger.model.LearnedRule
import com.example.notifyledger.model.ParseResult
import com.example.notifyledger.parser.PayNotifyParser
import com.example.notifyledger.util.TimeUtil

/**
 * 规则判断器(方向 B 判断层的确定性兜底): 完全用 [PayNotifyParser] 的本地规则判定, 零依赖。
 *
 * 语义:
 *  - 解析失败且是「定论」(空输入 / 收入退款 / 非支付 / 无法确认金额) → [Verdict.Discard]
 *  - 解析成功 → 分类(学习规则优先, 再默认关键词, 否则归 其他) → 构造 [LedgerEntry] → [Verdict.Keep]
 *
 * 注意: 缺金额(NO_AMOUNT)对本地规则同样是「解析失败」, 按定论放弃(隐私红线: 不记录读不全的信息)。
 *
 * [learnedRules] 为惰性 provider: 每次判定都取最新学习规则(用户改分类后立刻生效)。
 */
class RuleJudge(private val learnedRules: () -> List<LearnedRule> = { emptyList() }) : Judge {

    override fun name(): String = "rule"

    override fun judge(text: String, source: String?): Verdict {
        // 0.5.9(用户要求): 纯数字通知(正文只有数字, 如「123」「12345」「321」)一律不入账。
        // 服务层已有一道门, 这里再挡一次, 保证直接走判断链(粘贴框/单测)也不会误记账。
        if (PayNotifyParser.isBareNumberText(text)) {
            return Verdict.Discard("纯数字内容, 不是支付通知", text, "rule")
        }
        when (val p = PayNotifyParser.parse(text)) {
            is ParseResult.Failure -> {
                // 定论: 不是支出(空 / 收入退款 / 非支付 / 未识别到金额) → 直接放弃
                // 例外: 学习规则兜底 —— 用户在「规则」页把某商户名(如「高德」)记为自动识别,
                // 原文只要含该商户名(忽略大小写)就入账, 金额可缺省为 0; 忽略型规则(@ignore:)不参与兜底。
                val hit = learnedRules().asSequence().filter {
                    !it.merchant.startsWith("@ignore:") &&
                        it.merchant.trim().length >= 2 &&
                        text.contains(it.merchant.trim(), ignoreCase = true)
                }.maxByOrNull { it.merchant.trim().length }
                if (hit != null) {
                    val m = hit.merchant.trim()
                    // 0.5.9: 「发送者/商户名 + 一串数字」也按纯数字处理 —— 去掉命中的商户名后若只剩数字,
                    // 说明原文没有任何支付语义(例: 学过「张三」, 对方发「张三 123」), 学习规则兜底也不能入账。
                    if (PayNotifyParser.isBareNumberText(text.replace(m, " "))) {
                        return Verdict.Discard("纯数字内容, 不是支付通知", text, "rule")
                    }
                    return Verdict.Keep(
                        LedgerEntry(
                            day = TimeUtil.todayDay(),
                            source = source ?: PayNotifyParser.detectSource(text),
                            amount = PayNotifyParser.extractAmount(text) ?: 0.0,
                            merchant = m,
                            category = hit.category,
                            raw = text
                        ),
                        "rule:learned-fallback"
                    )
                }
                return Verdict.Discard(p.reason, text, "rule")
            }
            is ParseResult.Success -> {
                val cr = PayNotifyParser.classify(p.merchant, learnedRules())
                return Verdict.Keep(
                    LedgerEntry(
                        day = TimeUtil.todayDay(),
                        source = source ?: p.source,
                        amount = p.amount,
                        merchant = p.merchant,
                        category = cr.category, // 分类标签字符串(含用户自定义)
                        raw = text
                    ),
                    "rule:${cr.via}"
                )
            }
        }
    }
}
