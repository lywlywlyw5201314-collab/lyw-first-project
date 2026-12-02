package com.example.notifyledger

import com.example.notifyledger.model.ParseResult
import com.example.notifyledger.parser.PayNotifyParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * PayNotifyParser JUnit 单测 —— 与 web 端 test/parser.test.js 完全同构:
 *
 *  [1] 内置 selfTest() 20 例(前 9 例与 web/parser.js 同构, 第 10 例为 Android 扩展: 裸金额口语,
 *      第 16-19 例为 0.5.9 纯数字/带动词数字, 第 20 例为 0.6.6 零元不入账)
 *  [2] 关键字段精确断言(镜像 JS 组 [2], 8 项)
 *  [3] 应丢弃的场景(镜像 JS 组 [3], 6 项)
 *  [4] 金额/时间提取(镜像 JS 组 [4], 7 项: 含 Android 扩展裸金额)
 *  [5] 来源识别(镜像 JS 组 [5], 4 项)
 *  [6] 0.5.9 纯数字通知(仅 Android 端): 「123」「12345」「321」一律不入账, 「打车用了100」照常
 *  [7] 0.6.6 零元支付: 「¥0.00」识别不到有效金额, 不记账
 *
 * 任何一侧改了解析行为, 两侧测试必须同步修改(单一事实来源 = web/parser.js)。
 * 评审§F: 已迁到 JUnit 5(jupiter), 断言统一用"条件在前、消息在后"。
 */
class PayNotifyParserTest {

        private val P = PayNotifyParser

    /* ---------- 1) 内置自检 24 例 ---------- */

    @Test
    fun selfTest_allCasesPass() {
        val results = P.selfTest()
        assertEquals(24, results.size)
        results.forEach { r ->
            assertTrue(r.ok, "自检用例失败: ${r.name}\n${r.detail}")
        }
    }

    /* ---------- 1b) 0.7.1 资讯/推广文案不是支付 ---------- */

    @Test
    fun noiseText_rejected() {
        assertTrue(P.isNoiseText("女子打车8元车费变成230元 平台进行回应"), "新闻资讯必须判为噪音")
        assertTrue(P.isNoiseText("中国移动 套餐优化30元"), "运营商推广必须判为噪音")
        assertTrue(P.isNoiseText("话费券 20元 限时领取"), "优惠券推广必须判为噪音")
        assertFalse(P.isNoiseText("中国移动 话费账单 支付成功 29.00元"), "真实话费账单不能误伤")
        assertFalse(P.isNoiseText("滴滴出行 订单完成 车费 12.50元"), "真实行程不能误伤")
        assertTrue(P.parse("中国移动 套餐优化30元") is ParseResult.Failure, "推广文案解析必须失败")
        val fail = P.parse("女子打车8元车费变成230元 平台进行回应") as ParseResult.Failure
        assertEquals("资讯/推广类信息, 不是支付通知", fail.reason)
    }

    /* ---------- 2) 关键字段精确断言 ---------- */

    @Test
    fun wechatConsumption_fields() {
        val p = P.parse("微信支付 支付成功 ¥23.50 XX便利店 12:47")
        assertTrue(p is ParseResult.Success)
        val s = p as ParseResult.Success
        assertEquals("微信", s.source)
        assertEquals(23.5, s.amount, 0.0001)
        assertEquals("XX便利店", s.merchant)
        assertEquals("12:47", s.time)
    }
    @Test
    fun wechatPaySuccess_merchantClean() {
        val p = P.parse("微信支付成功 ¥12.30 瑞幸咖啡 13:05")
        assertTrue(p is ParseResult.Success)
        val s = p as ParseResult.Success
        assertEquals("瑞幸咖啡", s.merchant)
        assertEquals(12.3, s.amount, 0.0001)
    }

    @Test
    fun convenienceStore_toShopping() {
        assertEquals("购物", P.classify("XX便利店", emptyList()).category)
    }

    @Test
    fun meituanToDining_default() {
        assertEquals("餐饮", P.classify("美团外卖", emptyList()).category)
    }

    @Test
    fun learnedRuleOverridesDefault() {
        val rules = P.learn("美团外卖", "购物", emptyList())
        val cr = P.classify("美团外卖", rules)
        assertEquals("购物", cr.category)
        assertEquals("learned", cr.via)
    }

    @Test
    fun learnIsUpsert_sameMerchantKeepsOne() {
        var rules = P.learn("美团外卖", "购物", emptyList())
        rules = P.learn("美团外卖", "餐饮", rules)
        assertEquals(1, rules.size)
        assertEquals("餐饮", rules[0].category)
    }

    @Test
    fun learnIsPure_doesNotMutateInput() {
        val before = listOf(com.example.notifyledger.model.LearnedRule("a", "餐饮"))
        val after = P.learn("b", "购物", before)
        assertEquals(1, before.size)
        assertEquals(2, after.size)
    }

    @Test
    fun classifyCaseInsensitive() {
        val rules = P.learn("DI DI", "交通", emptyList())
        assertEquals("learned", P.classify("di di", rules).via)
    }

    /* ---------- 3) 应丢弃的场景 ---------- */

    @Test
    fun income_friendTransfer() {
        assertFalse(P.parse("微信 收到好友转账 ¥100.00").ok)
    }

    @Test
    fun refund() {
        assertFalse(P.parse("支付宝 退款 15.00元").ok)
    }

    @Test
    fun notPayment_systemUpdate() {
        assertFalse(P.parse("系统更新完成").ok)
    }

    @Test
    fun notPayment_voiceCall() {
        assertFalse(P.parse("微信 语音通话 结束").ok)
    }

    @Test
    fun missingAmount() {
        val p = P.parse("支付宝 支付成功 XX商户")
        assertFalse(p.ok)
        assertEquals("未识别到金额", (p as ParseResult.Failure).reason)
    }

    @Test
    fun emptyInput() {
        assertFalse(P.parse("").ok)
        assertFalse(P.parse(null).ok)
    }

    /* ---------- 4) 金额/时间提取 ---------- */

    @Test
    fun discountAmountNotPrimary() {
        val p = P.parse("支付宝 向 A店 支付 99元 优惠 9.90元")
        assertTrue(p is ParseResult.Success)
        assertEquals(99.0, (p as ParseResult.Success).amount, 0.0001)
    }

    @Test
    fun thousandsSeparator() {
        assertEquals(1234.56, P.extractAmount("¥1,234.56")!!, 0.0001)
    }

    @Test
    fun extractAmountNullWhenNone() {
        assertNull(P.extractAmount("今天消费愉快"))
    }

    @Test
    fun gaodeSpokenBareAmount() {
        val p = P.parse("高德打车用了30")
        assertTrue(p is ParseResult.Success)
        val s = p as ParseResult.Success
        assertEquals(30.0, s.amount, 0.0001)
        assertEquals("高德打车", s.merchant)
        assertEquals("交通", P.classify("高德打车", emptyList()).category)
    }

    @Test
    fun spokenBlockAmount() {
        val p = P.parse("微信支付成功高德10块钱")
        assertTrue(p is ParseResult.Success)
        val s = p as ParseResult.Success
        assertEquals(10.0, s.amount, 0.0001)
        assertEquals("高德", s.merchant)
        assertEquals("交通", P.classify(s.merchant, emptyList()).category)
    }

    @Test
    fun extractAmountBlockUnit() {
        assertEquals(10.0, P.extractAmount("高德10块")!!, 0.0001)
        assertEquals(10.5, P.extractAmount("车费10.5块钱")!!, 0.0001)
    }

    @Test
    fun merchantFallbackToSource() {
        // 商户被来源词去净 → 兜底为来源显示名, 账本不再显示空名
        val p = P.parse("微信支付20元") as ParseResult.Success
        assertEquals("微信支付", p.merchant)
        assertEquals(20.0, p.amount, 0.0001)
        val p2 = P.parse("支付宝 20元") as ParseResult.Success
        assertEquals("支付宝", p2.merchant)
    }

    @Test
    fun bareDecimalAmountWithSource() {
        // 「微信支付 20.00」无 ¥/元/块: 来源门控下的裸小数兜底, 取最后出现
        val p = P.parse("微信支付 20.00") as ParseResult.Success
        assertEquals(20.0, p.amount, 0.0001)
        assertEquals("微信支付", p.merchant)
        val p2 = P.parse("支付宝 27.89") as ParseResult.Success
        assertEquals(27.89, p2.amount, 0.0001)
        assertEquals("支付宝", p2.merchant)
    }

    @Test
    fun bankOrderFullParse() {
        // 用户实测 bug: 「建设银行你有一笔800元的订单」曾整条 DROP_GATE, 现在必须入账
        val p = P.parse("建设银行你有一笔800元的订单")
        assertTrue(p is ParseResult.Success, "银行订单弹窗被丢弃: $p")
        val s = p as ParseResult.Success
        assertEquals(800.0, s.amount, 0.0001)
        assertEquals("银行卡", s.source)
        assertEquals("银行卡", s.merchant)
    }

    @Test
    fun alipayYouYouYiBiNoGarbled() {
        // 用户实测 bug: 商户曾被搓成 garbled「你有一笔的信息」, 现在应干净落到来源名
        val p = P.parse("支付宝你有一笔30块钱的支付信息")
        assertTrue(p is ParseResult.Success, "支付宝弹窗被丢弃: $p")
        val s = p as ParseResult.Success
        assertEquals(30.0, s.amount, 0.0001)
        assertEquals("支付宝", s.source)
        assertEquals("支付宝", s.merchant)
        assertFalse(s.merchant.orEmpty().contains("你有一笔"), "商户仍残留套话: ${s.merchant}")
    }

    @Test
    fun barePaymentVerbAmount() {
        // 「支付30成功」: BARE 动词表含「支付」(无 了 也可), 金额 30
        val p = P.parse("支付30成功") as ParseResult.Success
        assertEquals(30.0, p.amount, 0.0001)
        val p2 = P.parse("你有一笔30块钱的支付信息") as ParseResult.Success
        assertEquals(30.0, p2.amount, 0.0001)
    }

    @Test
    fun starAmountTolerance() {
        // 金额前偶尔出现 *(如 "*23.50"), 金额提取需容忍; 乘法场景不误判
        assertEquals(23.5, P.extractAmount("微信支付 *23.50 转入瑞幸咖啡")!!, 0.0001)
        val p = P.parse("微信支付 *23.50 转入瑞幸咖啡 订单号 2026110911 0001 支付成功")
        assertTrue(p is ParseResult.Success, "* 金额未命中: ${p}")
        assertEquals(23.5, (p as ParseResult.Success).amount, 0.0001)
        assertNull(P.extractAmount("库存 10*2"))
    }

    @Test
    fun didiBareFareMarker() {
        // 滴滴「行程结束，车费10块钱」: 无 ¥ 符号, 靠「车费」marker 进门 + 块钱金额兜底
        val p = P.parse("行程结束，车费10块钱")
        assertTrue(p is ParseResult.Success, "车费 marker 未命中: ${p}")
        val s = p as ParseResult.Success
        assertEquals(10.0, s.amount, 0.0001)
    }

    @Test
    fun didiFareWithYuan() {
        val p = P.parse("滴滴出行 行程结束 车费 ¥25.50")
        assertTrue(p is ParseResult.Success)
        val s = p as ParseResult.Success
        assertEquals(25.5, s.amount, 0.0001)
    }

    @Test
    fun extractTime_hhmm() {
        assertEquals("12:47", P.extractTime("12:47"))
    }

    @Test
    fun extractTime_fullDate() {
        assertEquals("2026-10-20", P.extractTime("2026-10-20 订单完成"))
    }

    @Test
    fun extractTimeNullWhenNone() {
        assertNull(P.extractTime("今天消费"))
    }

    /* ---------- 5) 来源识别 ---------- */

    @Test
    fun source_wechat() {
        assertEquals("微信", P.detectSource("微信支付成功"))
    }

    @Test
    fun source_alipay() {
        assertEquals("支付宝", P.detectSource("支付宝到账"))
    }

    @Test
    fun source_unionpay() {
        assertEquals("银联", P.detectSource("银联 扣款成功 5.00元"))
    }

    @Test
    fun source_bank() {
        // 银行弹窗(建行/工行…)识别为 银行卡 来源, 保证「你有一笔800元的订单」能入账
        assertEquals("银行卡", P.detectSource("建设银行你有一笔800元的订单"))
        assertEquals("银行卡", P.detectSource("建行你有一笔800元的订单"))
        assertEquals("银行卡", P.detectSource("工商银行 支出 120.00元"))
    }

    @Test
    fun source_didi() {
        assertEquals("滴滴", P.detectSource("滴滴出行 行程结束 车费 15.00"))
        assertEquals("滴滴", P.detectSource("滴滴 出行 订单完成 12.50元"))
    }

    @Test
    fun source_unknown() {
        // 滴滴已是已知来源, 换成真正无关的文案
        assertNull(P.detectSource("美团外卖 下单 32.00元"))
        assertNull(P.detectSource("系统更新完成"))
    }

    /* ---------- 6) 0.5.9 纯数字通知(用户实测「有人发 123 也被记成一笔账」) ---------- */

    @Test
    fun bareNumberText_trueForPureDigits() {
        // 纯数字(可带标点/空白)一律判为纯数字
        assertTrue(P.isBareNumberText("123"), "123 应判纯数字")
        assertTrue(P.isBareNumberText("12345"), "12345 应判纯数字")
        assertTrue(P.isBareNumberText("321"), "321 应判纯数字")
        assertTrue(P.isBareNumberText(" 1,234.56 "), "1,234.56 应判纯数字(逗号/空白忽略)")
        assertTrue(P.isBareNumberText("12:47"), "只有时间的 12:47 也按纯数字丢弃")
    }

    @Test
    fun bareNumberText_falseWhenPaymentSemantics() {
        // 带货币符号/单位/动词/来源词 → 不是纯数字, 照常走解析
        assertFalse(P.isBareNumberText("¥123"), "带 ¥ 不算纯数字")
        assertFalse(P.isBareNumberText("123元"), "带元不算纯数字")
        assertFalse(P.isBareNumberText("打车用了100"), "带动词不算纯数字")
        assertFalse(P.isBareNumberText("微信支付 123"), "带来源词不算纯数字")
        assertFalse(P.isBareNumberText(""), "空串不算纯数字")
        assertFalse(P.isBareNumberText(null), "null 不算纯数字")
    }

    @Test
    fun pureNumberNotification_parseFails() {
        val p = P.parse("12345")
        assertTrue(p is ParseResult.Failure, "纯数字必须解析失败(不入账): $p")
        assertEquals("纯数字内容, 不是支付通知", (p as ParseResult.Failure).reason)
    }

    @Test
    fun verbNumberText_stillParsed() {
        // 用户明确: 「打车用了100」这类带文字的口语记账必须照常入账
        val p = P.parse("打车用了100")
        assertTrue(p is ParseResult.Success, "打车用了100 应照常入账: $p")
        assertEquals(100.0, (p as ParseResult.Success).amount, 0.0001)
    }

    /* ---------- 7) 0.6.6 零元支付(用户实测「支出金额是零但他还是给我记录还算了一笔」) ---------- */

    @Test
    fun zeroAmount_parseFails() {
        listOf(
            "微信支付 支付成功 ¥0.00 零元店",
            "支付宝 向零元店支付 0.00元",
            "微信支付 支付成功 ¥0.0 零元店"
        ).forEach { t ->
            val p = P.parse(t)
            assertTrue(p is ParseResult.Failure, "零元[$t]必须解析失败(不入账): $p")
            assertEquals("未识别到金额", (p as ParseResult.Failure).reason)
        }
    }

    @Test
    fun zeroAmount_extractAmountNull() {
        assertNull(P.extractAmount("支付成功 ¥0.00"), "0 元不是有效金额")
        assertNull(P.extractAmount("支付 0.00元"), "0 元不是有效金额")
        assertEquals(0.01, P.extractAmount("支付 ¥0.01") ?: 0.0, 0.0001)
    }
}
