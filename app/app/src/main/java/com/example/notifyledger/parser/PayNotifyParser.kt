package com.example.notifyledger.parser

import com.example.notifyledger.model.Category
import com.example.notifyledger.model.ClassifyResult
import com.example.notifyledger.model.LearnedRule
import com.example.notifyledger.model.ParseResult
import kotlin.math.round

/**
 * PayNotifyParser — 支付通知解析 / 自动分类 / 规则学习
 *
 * Kotlin 镜像, 与 web 端 web\parser.js 保持逐行一致(同一套正则与语义):
 *  - [detectSource]    识别来源: 微信 / 支付宝 / 银联 / 银行卡(建行/工行等) / 滴滴
 *  - [isPayment]       判断是否为"支出"类支付通知(收入/退款/非支付 → false)
 *  - [extractAmount]   金额提取(带"优惠/立减/减免/抵扣"前缀的金额不作为实付)
 *  - [extractTime]     时间(无时间则退回日期)
 *  - [extractMerchant] 商户清洗(去来源/金额/状态词/收入句式/日期时间/连接词)
 *  - [parse]           组合解析, 失败返回 [ParseResult.Failure](reason)
 *  - [classify]        先查用户学习规则(精确商户名, 忽略大小写), 再默认关键词, 否则 OTHER
 *  - [learn]           upsert 学习规则(纯函数, 返回新列表, 不修改入参)
 *  - [selfTest]        内置自检(前 9 例与 parser.js selfTest() 对齐, 第 10 例为 Android 裸金额扩展)
 *
 * 修改任一侧正则后, 请同步另一侧, 并跑 web 端 Node 测试 (test/parser.test.js)。
 */
object PayNotifyParser {

    /* ---------------- 分类(与 parser.js DEFAULT_RULES 一一对应) ---------------- */

    private val DEFAULT_RULES: List<Pair<Category, List<String>>> = listOf(
        Category.DINING to listOf(
            "美团", "饿了么", "大众点评", "外卖", "餐厅", "饭店", "火锅", "寿司",
            "咖啡", "瑞幸", "星巴克", "奶茶", "茶饮", "豆浆", "油条", "面馆", "拉面",
            "早餐", "午餐", "晚餐", "零食", "烘焙", "蛋糕"
        ),
        Category.SHOPPING to listOf(
            "便利店", "淘宝", "京东", "拼多多", "超市", "沃尔玛", "永辉", "盒马",
            "苏宁", "得物", "闲鱼", "商场", "商城", "旗舰店", "药房", "药"
        ),
        Category.TRANSPORT to listOf(
            "滴滴", "DiDi", "地铁", "高铁", "12306", "航空", "航班", "打车",
            "出租车", "单车", "骑行", "加油", "加油站", "高速", "过路",
            "高德", "曹操", "哈啰", "出行", "行程"
        ),
        Category.LIFE to listOf(
            "水电", "电费", "水费", "燃气", "话费", "账单", "移动", "联通", "电信",
            "物业", "宽带", "有线电视"
        )
    )

    /* ---------------- 通知识别 ---------------- */

    private val SOURCE_PATTERNS = listOf(
        "微信" to Regex("微信", RegexOption.IGNORE_CASE),
        "支付宝" to Regex("支付宝", RegexOption.IGNORE_CASE),
        // 银行卡组放银联前: 银行转账/消费弹窗(建行/工行…「你有一笔800元的订单」), 全名优先于简称
        "银行卡" to Regex(
            "建设银行|工商银行|农业银行|中国银行|交通银行|招商银行|邮储银行|邮政储蓄|" +
                "建行|工行|农行|中行|交行|招行|" +
                "银行|银行卡|信用卡"
        ),
        "银联" to Regex("银联|云闪付", RegexOption.IGNORE_CASE),
        "滴滴" to Regex("滴滴|DiDi", RegexOption.IGNORE_CASE)
    )

    // 裸动词标记(用了30 / 花了30)带数字门控, 避免"电量用了90%"类误报(无数字不命中)
    private val PAYMENT_MARKERS =
        Regex("支付|付款|扣款|消费|缴费|买单|代付|充值|话费|油费|车费|水费|电费|网费|交易|结算|刷卡|订单|转账|行程" +
            "|用了\\d|花了\\d|消费了\\d|支付了\\d|扣了\\d")

    // 0.7.8(用户实测): 银行卡「突然多了 289 块钱」这类**钱变多**的通知被记成了支出 ——
    // 银行短信常写「收入/存入/转入/他行转入 289.00元, 交易余额…」, 其中「交易」「转账」恰好是支付关键词,
    // 于是旧的收入词(只认 收到/退回/退款/入账/到账)放它进了解析, 金额 289 就成了一笔支出。
    // 判定分两类:
    //   ① 强收入词(自带「钱变多」语义, 出现在任何位置都算):
    //      收到/退回/退款/入账/到账/收入/入金/代发/工资/结息/利息/退汇/贷记/冲正/存入金额;
    //   ② 方向词 + 紧跟金额(单独出现太弱, 免得把「转入 XX 商户」这类支出文案误杀):
    //      存入/转入/汇入 + [人民币] + 金额。
    // 注意: 「转账」「支出」「消费」不在此列 —— 「向张三转账 100 元」是支出, 照常入账。
    private val INCOME_STRONG = Regex(
        "收到|退回|退款|入账|到账|收入|入金|代发|工资|结息|利息|退汇|贷记|冲正|存入金额"
    )
    private val INCOME_VERB_AMOUNT = Regex(
        "(?:存入|转入|汇入)\\s*(?:人民币)?\\s*[¥￥]?\\s*\\d"
    )

    /* ---------------- 0.7.1 资讯 / 推广误报过滤 ---------------- */

    // 用户实测(2026-12-02): 新闻「女子打车8元车费变成230元 平台进行回应」、运营商推广「中国移动 套餐优化30元」
    // 这类文本即使带「打车 / 车费 / 话费」等支付词和金额, 也不是用户自己花的钱, 不能记账。
    // 规则: 资讯类关键词命中 → 一律不是支付; 推广/营销类关键词命中 → 除非同时有强支付语义(支付成功/已支付/实付)。
    private val NEWS_RE = Regex(
        "热搜|热点|热门|头条|突发|回应|报道|记者|网友|评论区|转发|爆料|争议|官方通报|调查|发文|引发|刷屏|新闻|资讯|视频|标题|事件|热议|表示|声称|揭秘|盘点"
    )
    private val PROMO_RE = Regex(
        "优惠券|红包|抽奖|领取|赠送|办理|订购|退订|回复TD|回复T|点击|链接|下载|开通|会员|积分|套餐|流量包|首月|免费|特惠|限时|折扣|返现|返还|广告|推广|升级包|升级|优化|活动|券|礼包|福利|抢购|体验|试用"
    )
    private val STRONG_PAY_RE = Regex(
        "支付成功|付款成功|扣款成功|交易成功|消费成功|已支付|已付款|已扣款|扣费成功|支付了\\d|消费了\\d|扣了\\d|实付"
    )
    // 新闻式价格对比叙事: 「8元车费变成230元」「从100元涨到230元」
    private val PRICE_NARRATIVE_RE = Regex("车费.{0,10}变成|变成\\s*\\d+\\s*元|从\\s*\\d+\\s*元.{0,8}(涨|变|降)")

    // 0.7.10(用户实测): 运营商/App 的**充值营销弹窗**「充100送30话费」「充值100元换30元话费」
    // 「100元充130元话费」会被当成一笔充值支出(金额甚至取成 130)。特征是「充 X 送/得/换/返/赠 Y」;
    // 真实充值确认(「您已成功充值100元」「充值成功 100元」)不含送/换这类字眼, 照常入账 ——
    // 所以这里只在**没有**「成功 / 已到账 / 已充值 / 已扣款」这类完成语义时才判为推广。
    private val RECHARGE_PROMO_RE = Regex(
        "充\\s*值?\\s*[¥￥]?\\s*\\d+(?:\\.\\d+)?\\s*元?\\s*(?:送|得|换|返|赠|抵|享|省|立?减|免)\\s*[¥￥]?\\s*\\d+"
    )
    private val RECHARGE_PROMO_REVERSE_RE = Regex("\\d+(?:\\.\\d+)?\\s*元\\s*充\\s*值?\\s*\\d+")
    private val RECHARGE_DONE_RE = Regex("成功|已到账|已充值|已扣款|支付成功")

    /**
     * 0.7.1 资讯 / 推广类文本判定(用户要求): 这类内容即使带金额也不是支出, 一律不入账。
     * - 新闻类关键词(回应 / 报道 / 记者 / 网友 / 热搜 / 视频 …) → true
     * - 价格对比叙事(车费变成230元) → true
     * - 推广 / 营销关键词(优惠券 / 领取 / 套餐 / 优化 / 开通 / 活动 …)且没有强支付语义 → true
     *
     * 反例(照常入账): 「中国移动 话费账单 支付成功 29.00元」(强支付语义放行)、
     * 「滴滴出行 订单完成 车费 12.50元」、「支付宝 向美团外卖支付 15.00元」。
     */
    fun isNoiseText(text: String?): Boolean {
        if (text.isNullOrEmpty()) return false
        if (NEWS_RE.containsMatchIn(text)) return true
        if (PRICE_NARRATIVE_RE.containsMatchIn(text)) return true
        if (!RECHARGE_DONE_RE.containsMatchIn(text) &&
            (RECHARGE_PROMO_RE.containsMatchIn(text) || RECHARGE_PROMO_REVERSE_RE.containsMatchIn(text))
        ) return true
        if (PROMO_RE.containsMatchIn(text) && !STRONG_PAY_RE.containsMatchIn(text)) return true
        return false
    }

    /** 识别来源: 微信 / 支付宝 / 银联, 都没有返回 null */
    fun detectSource(text: String?): String? {
        if (text.isNullOrEmpty()) return null
        return SOURCE_PATTERNS.firstOrNull { it.second.containsMatchIn(text) }?.first
    }

    /** 是否为"支出"支付通知; 收入/退款/非支付一律 false */
    fun isPayment(text: String?): Boolean {
        if (text.isNullOrEmpty()) return false
        if (isIncomeText(text)) return false
        return PAYMENT_MARKERS.containsMatchIn(text)
    }

    /**
     * 0.7.8(用户实测): 「钱变多」类通知判定 —— 收入 / 存入 / 转入 / 入账 / 到账 / 退款 …
     * 银行卡入账短信常同时带「交易」「转账」这类支付关键词, 只看支付词会把它当成支出(「突然多了 289 块钱」被记账)。
     * 入口门、规则判断器(含学习规则兜底)与 [parse] 都先过这一关: 是收入就一律不入支出账本。
     */
    fun isIncomeText(text: String?): Boolean {
        if (text.isNullOrEmpty()) return false
        return INCOME_STRONG.containsMatchIn(text) || INCOME_VERB_AMOUNT.containsMatchIn(text)
    }

    /**
     * 方向 B 的"关键词入口门": 通知文本是否出现支付类关键词(支出标记 或 收入标记)。
     * 命中才进入 AI 判断层; 未命中(天气/验证码/群消息等)在判断层之前直接忽略, 不做任何记录。
     * 注意: 命中只表示"值得判断", 不代表入账 —— 是否保留由判断层决定。
     */
    fun isPaymentRelated(text: String?): Boolean {
        if (text.isNullOrEmpty()) return false
        // 0.7.1: 资讯/推广文案即使含支付词+金额, 也不是用户支出
        if (isNoiseText(text)) return false
        return PAYMENT_MARKERS.containsMatchIn(text) || isIncomeText(text)
    }

    /**
     * 0.5.9 纯数字通知判定(用户要求): 正文只由数字 + 标点/空白组成(如「123」「12345」「321」「1,234.56」)
     * 一律视为闲聊数字, 不作为支付入账 —— 有人给用户发一串数字也曾被误记成一笔账。
     *
     * 不算纯数字(照常走解析/学习规则):
     *  - 带货币符号或单位: 「¥123」「123元」「123块钱」
     *  - 带支付动词: 「打车用了100」「花了30」
     *  - 带来源词/商户名: 「微信支付 123」「张三 123」(由学习规则兜底时再做一次"去掉商户名后仍是纯数字"复核)
     */
    fun isBareNumberText(text: String?): Boolean {
        if (text == null) return false
        // 去掉空白与常见中英文标点(不剥 ¥/元/块 等货币标记, 避免把真实支付金额当成纯数字)
        val stripped = text.trim()
            .replace(Regex("[\\s，。！？、；：,.!?;:~～\\-—…·()（）\\[\\]【】\"'“”‘’`]"), "")
        if (stripped.isEmpty()) return false
        return Regex("\\d{1,9}(?:\\.\\d{1,2})?").matches(stripped)
    }

    /* ---------------- 字段提取 ---------------- */

    private val AMOUNT_RE =
        Regex("(?<!\\d)\\*\\s*(\\d+(?:,\\d{3})*(?:\\.\\d{1,2})?)|¥\\s*(\\d+(?:,\\d{3})*(?:\\.\\d{1,2})?)|(\\d+(?:,\\d{3})*(?:\\.\\d{1,2})?)\\s*(?:元|块(?:钱)?)")

    /** 裸金额兜底(无 ¥/元, 仅"动词+数字", 如 "高德打车用了30" / "支付30成功"); 负向断言排除百分比/时长/单位,
     *  防止 "电量用了90%" / "用了90分钟" 被当成金额。仅在 [AMOUNT_RE] 找不到时启用。 */
    private val BARE_AMOUNT_RE =
        Regex("(用了|花了|消费了|支付了|支付|扣了)\\s*(¥\\s*)?(\\d{1,7}(?:\\.\\d{1,2})?)(?![%％]|\\s*(分钟|小时|天|米|公里|元))")

    /** 裸小数兜底: 有支付来源上下文但无 ¥/元/块 单位, 如「微信支付 20.00」; 两位小数, 取最后出现 */
    private val BARE_DECIMAL_RE =
        Regex("(?<!\\d)(\\d{1,7}\\.\\d{1,2})(?!\\d)")

    private val DISCOUNT_CTX_RE = Regex("(优惠|立减|减免|抵扣)\\s*$")

    private class AmountCandidate(val value: Double, val dec: Int, val discount: Boolean)

    /**
     * 提取实付金额:
     *  - 识别 ¥xx / xx元(支持千分位, 小数最多两位)
     *  - 金额前 4 字符内出现"优惠/立减/减免/抵扣"的视为优惠额, 不作实付
     *  - 优先"两位小数"的金额(真实支付金额), 其次金额大者; 结果保留两位小数
     */
    fun extractAmount(text: String?): Double? {
        if (text.isNullOrEmpty()) return null
        val found = mutableListOf<AmountCandidate>()
        for (m in AMOUNT_RE.findAll(text)) {
            val raw = listOf(m.groupValues[1], m.groupValues[2], m.groupValues[3]).firstOrNull { it.isNotEmpty() }
            if (raw.isNullOrEmpty()) continue
            val v = raw.replace(",", "").toDoubleOrNull() ?: continue
            if (!v.isFinite() || v <= 0) continue
            val dec = raw.split('.').getOrNull(1)?.length ?: 0
            // 前缀出现"优惠/立减/减免/抵扣"的金额视为优惠额, 不作为实付金额
            val prefixStart = maxOf(0, m.range.first - 4)
            val discount =
                DISCOUNT_CTX_RE.containsMatchIn(text.substring(prefixStart, m.range.first))
            found += AmountCandidate(round(v * 100.0) / 100.0, dec, discount)
        }
        if (found.isEmpty()) {
            // 裸金额兜底: "高德打车用了30" 这类无 ¥/元 的口语化金额
            val m2 = BARE_AMOUNT_RE.find(text)
            if (m2 != null) {
                val v = m2.groupValues[3].toDoubleOrNull()
                if (v != null && v.isFinite() && v > 0) return round(v * 100.0) / 100.0
            }
            // 裸小数兜底: 支付来源上下文(微信/支付宝/银联)且无 ¥/元/块 单位, 如「微信支付 20.00」
            // 取最后出现的两位小数(订单号/流水号在前, 金额在后); 门控=必须含来源词, 避免普通通知误报
            if (detectSource(text) != null) {
                val m3 = BARE_DECIMAL_RE.findAll(text).lastOrNull()
                if (m3 != null) {
                    val v = m3.groupValues[1].toDoubleOrNull()
                    if (v != null && v.isFinite() && v > 0) return round(v * 100.0) / 100.0
                }
            }
            return null
        }
        var main = found.filter { !it.discount }.ifEmpty { found }
        main = main.sortedWith(compareByDescending<AmountCandidate> { it.dec }.thenByDescending { it.value })
        return main.first().value
    }

    private val TIME_RE = Regex("\\d{1,2}:\\d{2}(?::\\d{2})?")
    private val DATE_RE = Regex("\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}")

    /** 提取时间(没有 HH:mm 则退回日期), 都没有返回 null */
    fun extractTime(text: String?): String? {
        if (text.isNullOrEmpty()) return null
        return TIME_RE.find(text)?.value ?: DATE_RE.find(text)?.value
    }

    /** 商户清洗管线(顺序与 parser.js 一致): 去来源→去金额→去状态词→去收入句式→去日期时间→去连接词→清理标点 */
    fun extractMerchant(text: String?): String? {
        if (text.isNullOrEmpty()) return null
        var t = text
        // 注意: "滴滴出行"是完整商户名, 保留; 裸"滴滴"(来源前缀)才剥离 —— 顺序保证先匹配长词
        // 「高德打车」「高德地图」是完整商户名, 不能剥; 只有 微信/支付宝 等来源前缀才去
        t = t.replace(Regex("滴滴(?!出行)|曹操出行|哈啰出行|微信\\s*支付|微信|支付宝|银联\\s*支付|银联|云闪付|建设银行|工商银行|农业银行|中国银行|交通银行|招商银行|邮储银行|邮政储蓄|建行|工行|农行|中行|交行|招行"), "")
        t = t.replace(Regex("(?<!\\d)\\*\\s*\\d+(?:,\\d{3})*(?:\\.\\d{1,2})?|¥\\s*\\d+(?:,\\d{3})*(?:\\.\\d{1,2})?|\\d+(?:,\\d{3})*(?:\\.\\d{1,2})?\\s*(?:元|块(?:钱)?)|(?<!\\d)\\d{1,7}\\.\\d{1,2}(?!\\d)"), "")
        // 通知短语清洗: 银行/平台「你有一笔…的支付信息」类弹窗去掉套话, 商户只剩来源词时由 parse() fallback 顶住
        t = t.replace(Regex("你有一笔|的信息|支付信息|出行信息|信息通知|相关信息"), "")
        t = t.replace(Regex("(用了|花了|消费了|支付了|支付|扣了)\\s*(¥\\s*)?\\d{1,7}(?:\\.\\d{1,2})?"), "")
        t = t.replace(Regex("支付成功|交易成功|消费成功|扣款成功|退款成功|订单完成|刷卡成功|成功|付款|扣款|车费|支付|用了|花了|消费了|扣了|订单|行程结束|行程|结束"), "")
        t = t.replace(Regex("收到(一个|好友)? ?转账|收款"), "")
        t = t.replace(Regex("\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}"), "")
        t = t.replace(Regex("\\d{1,2}:\\d{2}(?::\\d{2})?"), "")
        t = t.replace(Regex("向|给|商户|本笔|备注|您|已|的"), "")
        t = t.replace(Regex("[，。|、:：,\\s]"), " ").trim()
        t = Regex("\\s{2,}").replace(t, " ").trim()
        return t.ifEmpty { null }
    }

    /* ---------------- 组合解析 ---------------- */

    /** 解析一条通知文本。成功 [ParseResult.Success](source/amount/merchant/time/raw); 失败 [ParseResult.Failure](reason, kind) */
    fun parse(text: String?): ParseResult {
        if (text == null || text.trim().isEmpty()) {
            return ParseResult.Failure("空输入", ParseResult.FailKind.EMPTY)
        }
        // 0.5.9: 纯数字通知(「123」「12345」「321」)一律不是支付
        if (isBareNumberText(text)) {
            return ParseResult.Failure("纯数字内容, 不是支付通知", ParseResult.FailKind.NOT_PAYMENT)
        }
        // 0.7.1(用户要求): 新闻 / 资讯 / 运营商推广(「女子打车8元车费变成230元 平台进行回应」「套餐优化30元」)不是支出
        if (isNoiseText(text)) {
            return ParseResult.Failure("资讯/推广类信息, 不是支付通知", ParseResult.FailKind.NOT_PAYMENT)
        }
        if (isIncomeText(text)) {
            return ParseResult.Failure("收入/退款类通知, 不计入支出账本", ParseResult.FailKind.INCOME)
        }
        if (!PAYMENT_MARKERS.containsMatchIn(text)) {
            return ParseResult.Failure("非支付通知, 已丢弃", ParseResult.FailKind.NOT_PAYMENT)
        }
        val amount = extractAmount(text)
        if (amount == null) {
            return ParseResult.Failure("未识别到金额", ParseResult.FailKind.NO_AMOUNT)
        }
        /** 商户清洗兜底: 商户被来源词去净后为空时, 用来源名顶住, 避免账本显示「其他」无名字(银行卡组具体银行名如建行/交行可保留显示) */
        val merchant = extractMerchant(text)
            ?: when (val src = detectSource(text)) {
                "微信" -> "微信支付"
                "支付宝" -> "支付宝"
                "银联" -> "银联"
                "滴滴" -> "滴滴"
                "银行卡" -> "银行卡"
                else -> src
            }
        return ParseResult.Success(
            source = detectSource(text),
            amount = amount,
            merchant = merchant,
            time = extractTime(text),
            raw = text
        )
    }

    /* ---------------- 分类 + 规则学习 ---------------- */

    /** 先匹配用户学习规则(精确商户名, 忽略大小写), 再默认关键词, 否则 OTHER */
    fun classify(merchant: String?, learnedRules: List<LearnedRule>): ClassifyResult {
        val name = (merchant ?: "").trim()
        if (name.isNotEmpty()) {
            if (learnedRules.isNotEmpty()) {
                val low = name.lowercase()
                for (r in learnedRules) {
                    if (r.merchant.trim().lowercase() == low) {
                        return ClassifyResult(r.category, "learned")
                    }
                }
            }
            for ((cat, kws) in DEFAULT_RULES) {
                for (kw in kws) {
                    if (name.contains(kw)) {
                        return ClassifyResult(cat.label, "default")
                    }
                }
            }
        }
        return ClassifyResult(Category.OTHER.label, "unknown")
    }

    /** upsert 学习规则(纯函数, 返回新列表); 商户名为空时原样返回。
     *  category = 分类标签字符串(内置 6 类或用户自定义分类)。 */
    fun learn(merchant: String?, category: String, rules: List<LearnedRule>): List<LearnedRule> {
        val name = (merchant ?: "").trim()
        if (name.isEmpty()) return rules
        val low = name.lowercase()
        val out = rules.filter { it.merchant.trim().lowercase() != low }
        return out + LearnedRule(name, category)
    }

    /* ---------------- 内置自检(前 9 例与 parser.js selfTest() 对齐, 第 10 例为 Android 扩展, 第 16-19 例为 0.5.9 纯数字, 第 20 例为 0.6.6 零元, 第 21-24 例为 0.7.1 资讯/推广) ---------------- */

    data class SelfTestCase(
        val name: String,
        val text: String,
        val learned: List<LearnedRule> = emptyList(),
        val expectOk: Boolean,
        val expectAmount: Double? = null,
        val expectMerchant: String? = null,
        val expectTime: String? = null,
        val expectCategory: String? = null, // 分类中文标签, 如 "购物"
        val expectSource: String? = null
    )

    data class SelfTestResult(val name: String, val ok: Boolean, val detail: String)

    private val SELF_TEST_CASES = listOf(
        // —— 前 9 例与 web/parser.js selfTest() 同一文本、同一期望(期望分类已改为中文标签);
        //    第 10 例为 Android 端扩展(裸金额 "用了N"), web 端无此例 ——
        SelfTestCase(
            "微信消费(便利店)", "微信支付 支付成功 ¥23.50 XX便利店 12:47",
            expectOk = true, expectSource = "微信", expectAmount = 23.5,
            expectMerchant = "XX便利店", expectTime = "12:47", expectCategory = "购物"
        ),
        SelfTestCase(
            "支付宝消费(美团外卖)", "支付宝 向美团外卖支付 15.00元",
            expectOk = true, expectSource = "支付宝", expectAmount = 15.0,
            expectMerchant = "美团外卖", expectCategory = "餐饮"
        ),
        SelfTestCase(
            "收入转账应丢弃", "微信 收到好友转账 ¥100.00",
            expectOk = false
        ),
        SelfTestCase(
            "非支付通知应丢弃", "系统更新完成, 请重启手机安装最新功能",
            expectOk = false
        ),
        SelfTestCase(
            "生活缴费(话费账单)", "中国移动 话费账单 支付成功 29.00元",
            expectOk = true, expectAmount = 29.0, expectMerchant = "中国移动 话费账单",
            expectCategory = "生活"
        ),
        SelfTestCase(
            "交通(滴滴打车)", "滴滴出行 订单完成 车费 12.50元 2026-10-20 08:05",
            expectOk = true, expectAmount = 12.5, expectMerchant = "滴滴出行",
            expectTime = "08:05", expectCategory = "交通"
        ),
        SelfTestCase(
            "缺金额应丢弃", "支付宝 向 XX商户 支付成功",
            expectOk = false
        ),
        SelfTestCase(
            "未知商户归\"其他\"", "支付宝 向 小明文具 支付 18.00元",
            expectOk = true, expectAmount = 18.0, expectMerchant = "小明文具",
            expectCategory = "其他"
        ),
        SelfTestCase(
            "学习规则优先于默认", "支付宝 向美团外卖支付 15.00元",
            learned = listOf(LearnedRule("美团外卖", "购物")),
            expectOk = true, expectMerchant = "美团外卖", expectCategory = "购物"
        ),
        SelfTestCase(
            "裸金额口语(高德打车用了30)", "高德打车用了30",
            expectOk = true, expectAmount = 30.0, expectMerchant = "高德打车",
            expectCategory = "交通"
        ),
        SelfTestCase(
            "口语金额(微信支付成功高德10块钱)", "微信支付成功高德10块钱",
            expectOk = true, expectSource = "微信", expectAmount = 10.0,
            expectMerchant = "高德", expectCategory = "交通"
        ),
        // —— 第 11-15 例: v0.5.0 银行/平台弹窗文案扩展(用户实测弹窗) ——
        SelfTestCase(
            "银行卡订单(建行你有一笔800元的订单)", "建行你有一笔800元的订单",
            expectOk = true, expectSource = "银行卡", expectAmount = 800.0,
            expectMerchant = "银行卡", expectCategory = "其他"
        ),
        SelfTestCase(
            "平台支付信息(支付宝你有一笔30块钱的支付信息)", "支付宝你有一笔30块钱的支付信息",
            expectOk = true, expectSource = "支付宝", expectAmount = 30.0,
            expectMerchant = "支付宝"
        ),
        SelfTestCase(
            "裸动词金额(支付30成功)", "支付30成功",
            expectOk = true, expectAmount = 30.0
        ),
        SelfTestCase(
            "行程(滴滴车费)", "滴滴出行 行程结束 车费 ¥15.00",
            expectOk = true, expectSource = "滴滴", expectAmount = 15.0,
            expectMerchant = "滴滴出行", expectCategory = "交通"
        ),
        // —— 第 16-19 例: v0.5.9 纯数字通知一律不入账(用户实测「有人发 123/12345/321 也被记成一笔账」);
        //    带文字的「打车用了100」必须照常入账, 防止把真实口语记账也挡掉 ——
        SelfTestCase(
            "纯数字 123 应丢弃", "123",
            expectOk = false
        ),
        SelfTestCase(
            "纯数字 12345 应丢弃", "12345",
            expectOk = false
        ),
        SelfTestCase(
            "纯数字 321 应丢弃", "321",
            expectOk = false
        ),
        SelfTestCase(
            "带动词数字照常入账(打车用了100)", "打车用了100",
            expectOk = true, expectAmount = 100.0, expectCategory = "交通"
        ),
        // —— 第 20 例: v0.6.6 金额为 0 一律不入账(用户实测「支出金额是零但他还是给我记录还算了一笔」) ——
        SelfTestCase(
            "零元支付应丢弃", "微信支付 支付成功 ¥0.00 零元店",
            expectOk = false
        ),
        // —— 第 21-24 例: v0.7.1 资讯/推广文案不记账(用户实测新闻「女子打车8元车费变成230元」、
        //    中国移动「套餐优化30元」等都被识别成一笔支出) ——
        SelfTestCase(
            "新闻资讯应丢弃(车费变成230元)", "女子打车8元车费变成230元 平台进行回应",
            expectOk = false
        ),
        SelfTestCase(
            "运营商推广应丢弃(套餐优化30元)", "中国移动 套餐优化30元",
            expectOk = false
        ),
        SelfTestCase(
            "优惠券推广应丢弃(20元话费券限时领取)", "话费券 20元 限时领取",
            expectOk = false
        ),
        SelfTestCase(
            "带强支付语义的账单照常入账(套餐费支付成功)", "中国移动 套餐费 支付成功 58.00元",
            expectOk = true, expectAmount = 58.0, expectCategory = "生活"
        ),
        // —— 第 25-29 例: v0.7.8 「钱变多」类通知不入支出账(用户实测「银行卡突然多了 289 块钱」被记成一笔支出);
        //    判定用「收入方向的动词」而不是「转账/交易」这类中性词, 所以「向张三转账 100 元」这种真支出照常入账 ——
        SelfTestCase(
            "银行卡收入应丢弃(收入289元)", "【建设银行】您尾号1234的储蓄卡12月4日10:32收入289.00元, 余额1829.00元",
            expectOk = false
        ),
        SelfTestCase(
            "银行卡转账存入应丢弃(交易余额)", "您尾号1234的储蓄卡于12月4日10:32转账存入289.00元, 交易余额5829.00元",
            expectOk = false
        ),
        SelfTestCase(
            "他行转入应丢弃(转入289元)", "尾号1234卡12月4日10:32他行转入289.00元, 交易余额900.00元",
            expectOk = false
        ),
        SelfTestCase(
            "转账支出照常入账(向张三转账100元)", "微信支付 向张三转账 100.00元",
            expectOk = true, expectAmount = 100.0, expectCategory = "其他"
        ),
        SelfTestCase(
            "热点资讯应丢弃(热点新闻带金额)", "热点 女子打车8元车费变成230元 平台回应",
            expectOk = false
        ),
        // —— 第 30-33 例: v0.7.10 充值营销弹窗不入账(用户实测「充100换30话费」的弹窗被记成一笔 100) ——
        SelfTestCase(
            "充值营销弹窗应丢弃(充100送30话费)", "充100送30话费",
            expectOk = false
        ),
        SelfTestCase(
            "充值营销弹窗应丢弃(充值100元换30元话费)", "充值100元换30元话费",
            expectOk = false
        ),
        SelfTestCase(
            "充值营销弹窗应丢弃(100元充130元话费)", "100元充130元话费",
            expectOk = false
        ),
        SelfTestCase(
            "真实充值确认照常入账(已成功充值100元)", "【中国移动】您已成功充值100元话费",
            expectOk = true, expectAmount = 100.0, expectCategory = "生活"
        )
    )

    /** 运行全部自检用例, 返回逐例结果 */
    fun selfTest(): List<SelfTestResult> = SELF_TEST_CASES.map { c ->
        var ok = false
        val parts = mutableListOf<String>()
        when (val p = parse(c.text)) {
            is ParseResult.Success -> {
                ok = c.expectOk
                if (c.expectOk) {
                    if (c.expectAmount != null && p.amount != c.expectAmount) {
                        ok = false; parts += "金额=${p.amount}(期望${c.expectAmount})"
                    }
                    if (c.expectMerchant != null && p.merchant != c.expectMerchant) {
                        ok = false; parts += "商户=${p.merchant}(期望${c.expectMerchant})"
                    }
                    if (c.expectTime != null && p.time != c.expectTime) {
                        ok = false; parts += "时间=${p.time}(期望${c.expectTime})"
                    }
                    if (c.expectSource != null && p.source != c.expectSource) {
                        ok = false; parts += "来源=${p.source}(期望${c.expectSource})"
                    }
                    val cr = classify(p.merchant, c.learned)
                    if (c.expectCategory != null && cr.category != c.expectCategory) {
                        ok = false; parts += "分类=${cr.category}(期望${c.expectCategory})"
                    }
                } else {
                    parts += "应为非支付, 却解析成功: 金额=${p.amount} 商户=${p.merchant}"
                }
            }
            is ParseResult.Failure -> {
                ok = !c.expectOk
                if (c.expectOk) parts += "解析失败: ${p.reason}"
            }
        }
        SelfTestResult(c.name, ok, if (ok) "通过" else parts.joinToString(" "))
    }

    /* ---------------- 多交易拆分 + 三态 judge (对齐 web/parser.js) ---------------- */

    private val AMOUNT_SPLIT_RE =
        Regex("(?<!\\d)\\*\\s*\\d+(?:,\\d{3})*(?:\\.\\d{1,2})?|¥\\s*\\d+(?:,\\d{3})*(?:\\.\\d{1,2})?|\\d+(?:,\\d{3})*(?:\\.\\d{1,2})?\\s*(?:元|块(?:钱)?)")

    /**
     * 拆分"多交易混合"文本(如多平台账单粘贴进来的整行)为独立交易段。
     * 规则: 按每个"金额"位置切段, 一段可含多个相邻金额, 段边界 = 金额起始位置。
     * 过滤: 只保留含 ¥ 或 \d+元 的段。
     * (与 web parser.js 的 splitTransactions 1:1 对齐)
     */
    fun splitTransactions(text: String?): List<String> {
        if (text.isNullOrEmpty()) return emptyList()
        val parts = mutableListOf<String>()
        var last = 0
        for (m in AMOUNT_SPLIT_RE.findAll(text)) {
            if (m.range.first > last) {
                parts += text.substring(last, m.range.last + 1)
            } else if (parts.isNotEmpty()) {
                parts[parts.lastIndex] += " " + text.substring(last, m.range.last + 1)
            } else {
                parts += text.substring(last, m.range.last + 1)
            }
            last = m.range.last + 1
        }
        if (last < text.length) parts += text.substring(last)
        return parts.filter { seg ->
            val s = seg.trim()
            s.isNotEmpty() && (AMOUNT_SPLIT_RE.containsMatchIn(s) || s.contains('¥') || BARE_AMOUNT_RE.containsMatchIn(s))
        }
    }

    /**
     * 三态判定结果(对齐 web judge() 和 Android JudgeChain 的三态语义)
     */
    data class JudgeResult(
        val verdict: String, // "keep" / "discard"
        val amount: Double? = null,
        val merchant: String? = null,
        val source: String? = null,
        val time: String? = null,
        val category: String? = null,
        val via: String? = null,
        val reason: String? = null,
        val raw: String? = null
    )

}

