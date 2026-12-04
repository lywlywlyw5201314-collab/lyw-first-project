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
        // 0.7.1(用户要求): 新闻/资讯/运营商推广(「女子打车8元车费变成230元 平台进行回应」「套餐优化30元」)
        // 即使带商户名和金额也不是支出; 学习规则兜底也必须先过这一关。
        if (PayNotifyParser.isNoiseText(text)) {
            return Verdict.Discard("资讯/推广类信息, 不是支付通知", text, "rule")
        }
        // 0.7.8(用户实测): 「钱变多」类通知(收入/存入/转入/入账/退款…, 如银行卡「突然多了 289 块钱」)
        // 即使文本里带「交易」「转账」等支付词、甚至命中用户学习过的商户名, 也不能记成支出。
        // 这道门必须在学习规则兜底之前 —— 兜底只看金额, 会绕过 parse() 的收入判定。
        if (PayNotifyParser.isIncomeText(text)) {
            return Verdict.Discard("收入/入账类通知(钱变多), 不计入支出账本", text, "rule")
        }
        when (val p = PayNotifyParser.parse(text)) {
            is ParseResult.Failure -> {
                // 定论: 不是支出(空 / 收入退款 / 非支付 / 未识别到金额) → 直接放弃
                // 例外: 学习规则兜底 —— 用户在「规则」页把某商户名(如「高德」)记为自动识别,
                // 原文只要含该商户名(忽略大小写)且能解析出 > 0 的金额就入账; 金额为 0 / 识别不到金额一律不入账(0.6.6)。
                // 忽略型规则(@ignore:)不参与兜底。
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
                    // 0.6.6(用户要求): 金额为 0 / 没识别到金额一律不入账 —— 原来这里缺金额时用 0.0 兜底,
                    // 结果「高德打车 行程结束」这类通知被记成一笔 ¥0.00 的账, 还占一条记录、计入笔数。
                    // 现在没有有效金额就直接放弃, 不写库、不计数。
                    val amt = PayNotifyParser.extractAmount(text)
                    if (amt == null || amt <= 0.0) {
                        return Verdict.Discard("未识别到有效金额(金额为 0), 不入账", text, "rule")
                    }
                    return Verdict.Keep(
                        LedgerEntry(
                            day = TimeUtil.todayDay(),
                            source = source ?: PayNotifyParser.detectSource(text),
                            amount = amt,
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
