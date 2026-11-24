package com.example.notifyledger

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import com.example.notifyledger.model.LedgerEntry
import com.example.notifyledger.model.Category
import com.example.notifyledger.model.LearnedRule
import com.example.notifyledger.util.Money
import com.example.notifyledger.util.MonitorLog

/** 规则页(评审 §2.6 自 MainActivity 拆出): 新建规则 + 已识别支付信息(逐笔, 最近 10 笔) + 丢弃学习。 */
class RulesFragment : Fragment() {

    /** 0.5.9(用户要求): 「已识别的支付信息」最多保留最近 10 笔, 多了把最早一笔移出列表(像循环一样) */
    private val PAID_LIST_LIMIT = 10

    /** 0.6.0(用户要求): 「通知记录(全部弹窗)」太多, 规则页只显示最近 8 条(存储仍留给排查) */
    private val MONITOR_LIST_LIMIT = 8

    private val viewModel: RulesViewModel by viewModels()

    private lateinit var ruleAddCard: View
    private lateinit var spRuleType: Spinner
    private lateinit var etRuleMerchant: EditText
    private lateinit var spRuleCat: Spinner
    private lateinit var llPaidItems: LinearLayout
    private lateinit var llLearnedRules: LinearLayout
    private lateinit var llMonitorItems: LinearLayout
    private lateinit var tvRulesServiceStatus: TextView
    private var viewsReady = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_rules, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        ruleAddCard = view.findViewById(R.id.ruleAddCard)
        spRuleType = view.findViewById(R.id.spRuleType)
        etRuleMerchant = view.findViewById(R.id.etRuleMerchant)
        spRuleCat = view.findViewById(R.id.spRuleCat)
        llPaidItems = view.findViewById(R.id.llPaidItems)
        llLearnedRules = view.findViewById(R.id.llLearnedRules)
        llMonitorItems = view.findViewById(R.id.llMonitorItems)
        tvRulesServiceStatus = view.findViewById(R.id.tvRulesServiceStatus)

        view.findViewById<Button>(R.id.btnRuleSave).setOnClickListener { saveRule() }
        ruleAddCard.setOnClickListener { etRuleMerchant.requestFocus() }
        spRuleType.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                spRuleCat.visibility = if (pos == 1) View.GONE else View.VISIBLE
            }

            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        buildRuleCatSpinner()

        viewsReady = true
    }

    /** 刷新规则页(原 MainActivity.reloadRulesPage(): 学习规则汇总 + 已识别支付信息) */
    fun refresh() {
        if (!viewsReady) return
        buildRuleCatSpinner()
        renderPaidItems(viewModel.repo.allEntries())
        renderLearnedRules()
        renderMonitorItems()
        refreshServiceStatus()
    }

    /** 0.5.3: 监听服务状态行(已连接/已断开/未连接 + 最近变化时间), 与监控小窗同源; 供广播驱动轻量刷新 */
    fun refreshServiceStatus() {
        if (!viewsReady) return
        val ctx = requireContext()
        tvRulesServiceStatus.text = MonitorLog.statusLine(ctx)
        tvRulesServiceStatus.setTextColor(
            if (MonitorLog.statusIsConnected(ctx)) 0xFF236B55.toInt() else 0xFFB00020.toInt()
        )
    }

    /** 0.6.0: 通知记录(全部弹窗) — 所有弹窗原文(含非支付), 最新在前; 规则页只显示最近 [MONITOR_LIST_LIMIT] 条 */
    private fun renderMonitorItems() {
        val ctx = requireContext()
        llMonitorItems.removeAllViews()
        val list = MonitorLog.list(ctx).take(MONITOR_LIST_LIMIT)
        if (list.isEmpty()) {
            val empty = TextView(ctx)
            empty.text = "暂无(弹窗出现后会在这里列出, 含非支付)"
            empty.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            empty.setTextSize(13f)
            llMonitorItems.addView(empty)
            return
        }
        val timeFmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
        val pad = (8 * ctx.resources.displayMetrics.density).toInt()
        for (e in list) {
            val row = TextView(ctx)
            row.text = timeFmt.format(java.util.Date(e.time)) + "  " + e.pkg + "  [" + e.verdict + "]\n" + e.raw
            row.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            row.setTextSize(13f)
            row.setPadding(0, pad, 0, pad)
            llMonitorItems.addView(row)
        }
    }

    /** 目标分类下拉: 内置分类(含娱乐) + 用户自定义分类, 无「全部分类」哨兵; 按选中项文本取值, 杜绝下标错位 */
    private fun buildRuleCatSpinner() {
        val items = Category.allLabels(requireContext())
        val catAdapter = android.widget.ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, items)
        catAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spRuleCat.adapter = catAdapter
    }

    private fun saveRule() {
        if (!viewsReady) return
        val m = etRuleMerchant.text.toString().trim()
        if (m.isEmpty()) {
            Toast.makeText(requireContext(), "请填写商户关键词", Toast.LENGTH_SHORT).show()
            return
        }
        val typeIgnore = spRuleType.selectedItemPosition == 1
        if (Regex("验证码|\\d{4,}").containsMatchIn(m) && m.length <= 8) {
            Toast.makeText(requireContext(), "关键词疑似验证码/编号，已忽略保存", Toast.LENGTH_LONG).show()
            return
        }
        if (typeIgnore) {
            viewModel.repo.upsertLearnedRule(LearnedRule("@ignore:" + m, "其他"))
            etRuleMerchant.setText("")
            Toast.makeText(requireContext(), "已添加忽略规则: " + m, Toast.LENGTH_SHORT).show()
        } else {
            // §4 修复: 直接取下拉选中项文本(分类标签字符串, 含自定义分类), 不再用下标映射内置枚举
            val catLabel = spRuleCat.selectedItem?.toString() ?: "其他"
            viewModel.repo.upsertLearnedRule(LearnedRule(m, catLabel))
            Toast.makeText(requireContext(), "已保存: " + m + " → " + catLabel, Toast.LENGTH_SHORT).show()
        }
        refresh()
    }

    /* ============ 规则页: 已识别的支付信息(逐笔, 最近 10 笔) + 单笔改类型/丢弃/删除 ============ */

    /** 该条目的信息签名: 商户名; 未识别商户时退回通知原文(去首尾空白) */
    private fun sigOf(e: LedgerEntry): String =
        e.merchant?.takeIf { it.isNotBlank() } ?: e.raw?.trim().orEmpty()

    /**
     * 0.5.9(用户要求): 逐笔显示, 不再按「商户+金额」合并 —— 每一笔都能像手动录入那样单独改类型。
     * 列表只保留最近 [PAID_LIST_LIMIT] 笔: 第 11 笔进来时最早一笔移出本列表(像循环一样);
     * 但只影响这里的展示, 账本/账单/统计仍保留全部记录, 不删钱账。
     */
    private fun renderPaidItems(all: List<LedgerEntry>) {
        llPaidItems.removeAllViews()
        val ctx = requireContext()
        // 只列出弹窗读到的支付条目(手动录入的 source 为 null, 不上列表); 最新在前
        val paid = all.filter { it.source != null && sigOf(it).isNotEmpty() }
            .sortedByDescending { it.id }
        if (paid.isEmpty()) {
            val t = TextView(ctx)
            t.text = "暂无(在弹窗里确认支付后, 这里会逐条列出)"
            t.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            t.setTextSize(13f)
            llPaidItems.addView(t)
            return
        }
        val shown = paid.take(PAID_LIST_LIMIT)
        val head = TextView(ctx)
        head.text = if (paid.size > shown.size) {
            "最近 " + shown.size + " 笔(共 " + paid.size + " 笔弹窗入账; 再来新的一笔, 最早一笔就移出本列表 —— 更早的记录仍完整保留在账单页)"
        } else {
            "共 " + shown.size + " 笔(逐笔显示; 点一行可改这一笔的类型)"
        }
        head.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
        head.setTextSize(13f)
        llPaidItems.addView(head)
        val pad = (12 * resources.displayMetrics.density).toInt()
        for (e in shown) {
            val row = TextView(ctx)
            val rawSig = sigOf(e)
            val label = if (rawSig.length > 18) rawSig.take(18) + "…" else rawSig
            row.text = label + "  " + Money.fmt(e.amount) + "  [" + e.category + "]\n" +
                e.day + "  " + (e.source ?: "弹窗") + "  ·  点按: 改类型 / 丢弃 / 忽略"
            row.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            row.setTextSize(14f)
            row.setPadding(0, pad, 0, pad)
            row.isClickable = true
            row.setOnClickListener { pickPaidItemAction(e) }
            llPaidItems.addView(row)
        }
    }

    /** 点按某一笔 → 只处理这一笔: 改类型 / 仅丢弃这一笔 / 丢弃并以后忽略该商户 */
    private fun pickPaidItemAction(e: LedgerEntry) {
        val sig = sigOf(e)
        val label = if (sig.length > 24) sig.take(24) + "…" else sig
        AlertDialog.Builder(requireContext())
            // 注意: 有 setItems 时不能再 setMessage(AppCompat 会用 message 顶掉选项列表), 当前分类放进标题
            .setTitle("「" + label + "」" + Money.fmt(e.amount) + " · 当前分类: " + e.category)
            .setItems(arrayOf("改类型", "仅丢弃这一笔(不学规则)", "丢弃并以后忽略「" + label + "」")) { _, which ->
                when (which) {
                    0 -> pickCategoryForEntry(e)
                    1 -> discardEntry(e, false)
                    else -> discardEntry(e, true)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 改这一笔的类型(与手动录入同款体验); 有商户名时顺手学一条规则, 以后同商户自动归入此类 */
    private fun pickCategoryForEntry(e: LedgerEntry) {
        val labels = Category.allLabels(requireContext())
        AlertDialog.Builder(requireContext())
            .setTitle("这一笔归入哪类?")
            .setItems(labels.toTypedArray()) { _, which ->
                val cat = labels[which]
                viewModel.repo.updateEntryCategory(e.id, cat)
                val m = e.merchant
                if (!m.isNullOrBlank()) {
                    viewModel.repo.upsertLearnedRule(LearnedRule(m, cat))
                }
                val msg = if (m.isNullOrBlank()) "已改为[" + cat + "]" else "已改为[" + cat + "]; 以后同商户自动归入此类"
                Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show()
                (requireActivity() as MainActivity).refreshAll()
            }
            .show()
    }

    /** 丢弃这一条信息: 必删这一笔; [alsoIgnore] 为 true 时再学一条忽略规则, 以后同样信息不再记录 */
    private fun discardEntry(e: LedgerEntry, alsoIgnore: Boolean) {
        val sig = sigOf(e)
        val label = if (sig.length > 24) sig.take(24) + "…" else sig
        AlertDialog.Builder(requireContext())
            .setTitle("丢弃「" + label + "」?")
            .setMessage(
                if (alsoIgnore) {
                    "两件事会同时发生:\n" +
                        "1. 学一条忽略规则: 以后弹窗里再出现「" + label + "」, 直接丢弃, 不再记录;\n" +
                        "2. 删除这一笔记录。\n\n" +
                        "以后想恢复: 在下方「自动分类规则」里删掉这条忽略规则即可。"
                } else {
                    "只删除这一笔记录, 不学任何规则 —— 同样信息以后还会被记下来。"
                }
            )
            .setPositiveButton(if (alsoIgnore) "丢弃并忽略" else "仅丢弃这一笔") { _, _ ->
                if (alsoIgnore) viewModel.repo.upsertLearnedRule(LearnedRule("@ignore:" + sig, "其他"))
                viewModel.repo.deleteEntry(e.id)
                Toast.makeText(
                    requireContext(),
                    if (alsoIgnore) "已丢弃: 这条信息以后不再记录" else "已丢弃这一笔(未学规则)",
                    Toast.LENGTH_LONG
                ).show()
                (requireActivity() as MainActivity).refreshAll()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /* ============ 学习规则管理(0.6.9): 逐条可改分类 / 删除; 忽略规则可恢复 ============ */

    private fun renderLearnedRules() {
        val ctx = requireContext()
        llLearnedRules.removeAllViews()
        val rules = viewModel.repo.learnedRules()
        if (rules.isEmpty()) {
            val t = TextView(ctx)
            t.text = "暂无规则(改一次类型或丢弃一笔, 这里会自动学一条)"
            t.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            t.setTextSize(13f)
            llLearnedRules.addView(t)
            return
        }
        val normal = rules.filter { !it.merchant.startsWith("@ignore:") }
        val ignores = rules.filter { it.merchant.startsWith("@ignore:") }
        if (normal.isNotEmpty()) {
            addLearnedSection("自动分类", normal)
        }
        if (ignores.isNotEmpty()) {
            addLearnedSection("忽略通知(不入账)", ignores)
        }
    }

    private fun addLearnedSection(title: String, rules: List<LearnedRule>) {
        val ctx = requireContext()
        val header = TextView(ctx)
        header.text = title
        header.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
        header.setTextSize(12f)
        header.setPadding(0, (10 * resources.displayMetrics.density).toInt(), 0, (4 * resources.displayMetrics.density).toInt())
        llLearnedRules.addView(header)
        for (rule in rules) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, (6 * resources.displayMetrics.density).toInt(), 0, (6 * resources.displayMetrics.density).toInt())
            }
            val label = TextView(ctx).apply {
                val merchant = rule.merchant.removePrefix("@ignore:")
                text = if (rule.merchant.startsWith("@ignore:")) "忽略: $merchant"
                       else "$merchant → ${rule.category}"
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                textSize = 14f
            }
            row.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val del = TextView(ctx).apply {
                text = "删除"
                setTextColor(ContextCompat.getColor(ctx, R.color.danger_color))
                textSize = 13f
                setPadding((12 * resources.displayMetrics.density).toInt(), 0, 0, 0)
                isClickable = true
                setOnClickListener { confirmDeleteRule(rule) }
            }
            row.addView(del)
            row.isClickable = true
            row.setOnClickListener { editLearnedRule(rule) }
            llLearnedRules.addView(row)
        }
    }

    /** 点一行规则: 自动分类可改分类/删除; 忽略规则可恢复(删除忽略) */
    private fun editLearnedRule(rule: LearnedRule) {
        if (rule.merchant.startsWith("@ignore:")) {
            val merchant = rule.merchant.removePrefix("@ignore:")
            AlertDialog.Builder(requireContext())
                .setTitle("忽略规则: " + merchant)
                .setMessage("现在这条商户的弹窗会被直接丢弃、不记账。恢复后, 它会被重新识别并自动入账。")
                .setPositiveButton("恢复记录") { _, _ ->
                    viewModel.repo.deleteLearnedRule(rule.merchant)
                    Toast.makeText(requireContext(), "已恢复: " + merchant, Toast.LENGTH_SHORT).show()
                    refresh()
                }
                .setNegativeButton("取消", null)
                .show()
        } else {
            AlertDialog.Builder(requireContext())
                .setTitle(rule.merchant + " → " + rule.category)
                .setItems(arrayOf("改分类", "删除这条规则")) { _, which ->
                    if (which == 0) pickCategoryForRule(rule) else confirmDeleteRule(rule)
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun pickCategoryForRule(rule: LearnedRule) {
        val labels = Category.allLabels(requireContext())
        AlertDialog.Builder(requireContext())
            .setTitle("「" + rule.merchant + "」归入哪类?")
            .setItems(labels.toTypedArray()) { _, which ->
                val cat = labels[which]
                viewModel.repo.upsertLearnedRule(LearnedRule(rule.merchant, cat))
                Toast.makeText(requireContext(), "已改为[" + cat + "]", Toast.LENGTH_SHORT).show()
                refresh()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDeleteRule(rule: LearnedRule) {
        val isIgnore = rule.merchant.startsWith("@ignore:")
        val name = rule.merchant.removePrefix("@ignore:")
        AlertDialog.Builder(requireContext())
            .setTitle("删除这条规则?")
            .setMessage(
                if (isIgnore) "删除后「" + name + "」的弹窗会恢复正常识别, 可能重新入账。"
                else "删除后「" + name + "」不再自动归入「" + rule.category + "」, 以后按默认规则判断。"
            )
            .setPositiveButton("删除") { _, _ ->
                viewModel.repo.deleteLearnedRule(rule.merchant)
                Toast.makeText(requireContext(), "已删除规则", Toast.LENGTH_SHORT).show()
                refresh()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
