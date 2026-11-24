package com.example.notifyledger

import android.app.DatePickerDialog
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import com.example.notifyledger.model.LedgerEntry
import com.example.notifyledger.model.Category
import com.example.notifyledger.model.LearnedRule
import com.example.notifyledger.util.Money
import com.example.notifyledger.util.TimeUtil
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/** 账单页(评审 §2.6 自 MainActivity 拆出): 流水筛选/CSV 导出/改分类/删除(学习闭环)。 */
class BillFragment : Fragment() {

    private val viewModel: BillViewModel by viewModels()
    private lateinit var llEntries: LinearLayout

    private lateinit var billSearch: EditText
    private lateinit var fCat: Spinner
    private lateinit var fTime: Spinner
    private lateinit var tvMonthTotal: TextView
    private lateinit var tvBillCount: TextView
    private var viewsReady = false
    private var catItems: List<String> = emptyList()

    /** 0.6.7(用户要求): 账单页「最近记录」最多同时显示 10 笔, 再来新的一笔就把最早一笔挤出列表(数据仍保留, 分析页照常统计)。 */
    private val BILL_LIST_LIMIT = 10

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_bill, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        billSearch = view.findViewById(R.id.billSearch)
        fCat = view.findViewById(R.id.fCat)
        fTime = view.findViewById(R.id.fTime)
        tvMonthTotal = view.findViewById(R.id.tvMonthTotal)
        tvBillCount = view.findViewById(R.id.tvBillCount)
        llEntries = view.findViewById(R.id.llEntries)

        billSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, c: Int, b: Int) {}
            override fun afterTextChanged(s: Editable?) { (requireActivity() as MainActivity).refreshAll() }
        })
        view.findViewById<Button>(R.id.btnCsv).setOnClickListener { exportCsv() }
        rebuildCatSpinner(null)
        // 0.6.5: 默认筛选「全部」(time_range_entries 最后一项)。原来默认「今天」, 打开账单页常是空列表,
        // 既看不到账也没法点开编辑 —— 用户反馈「账单页面点不了账单」就与此有关。
        fTime.setSelection(fTime.adapter.count - 1)
        fCat.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { (requireActivity() as MainActivity).refreshAll() }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        fTime.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { (requireActivity() as MainActivity).refreshAll() }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        // 0.6.5: 进入账单页时把焦点给根布局, 避免搜索框自动获得焦点(光标闪烁 + 弹键盘)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.requestFocus()
        viewsReady = true
    }

    /** 刷新账单页视图(原 MainActivity.reload() 的账单部分: 统计卡 + 筛选 + 流水列表) */
    fun refresh() {
        if (!viewsReady) return
        val q = billSearch.text.toString().trim()
        val _today = TimeUtil.todayDay()
        tvMonthTotal.text = Money.fmt(viewModel.repo.sumBetween(TimeUtil.firstOfMonth(), _today))
        val all = viewModel.repo.allEntries()
        // §3 修复: 分类筛选改为按「选中项文本」匹配(含用户自定义分类与「娱乐」), 不再用下标映射内置枚举
        rebuildCatSpinner(fCat.selectedItem?.toString())
        val catLabel = fCat.selectedItem?.toString()?.takeIf { it != "全部分类" }
        val timeCut = billTimeCutoff(fTime.selectedItemPosition)
        val filtered = all.filter { e ->
            val okSearch = q.isEmpty() || (e.merchant ?: "").contains(q, true) || (e.raw ?: "").contains(q, true)
            val okCat = catLabel == null || (e.category ?: "其他") == catLabel
            val okTime = timeCut == null || (e.day ?: "") >= timeCut
            okSearch && okCat && okTime
        }
        val shown = filtered.take(BILL_LIST_LIMIT)
        renderEntries(shown)
        val spend = shown.sumOf { it.amount }
        val cnt = filtered.size
        tvMonthTotal.text = Money.fmt(spend)
        tvBillCount.text = if (cnt > shown.size) "显示最近 ${shown.size} 笔 / 共 $cnt 笔" else "共 $cnt 笔"
    }

    /** 0.6.8: 不用 RecyclerView(在 ScrollView 里只量出 5 条高度且滚不动), 改为逐条 addView, 10 条全展开由页面滚动。 */
    private fun renderEntries(list: List<LedgerEntry>) {
        llEntries.removeAllViews()
        val inflater = LayoutInflater.from(requireContext())
        list.forEach { e ->
            val v = inflater.inflate(R.layout.item_entry, llEntries, false)
            v.findViewById<TextView>(R.id.tvAmount).text =
                "¥" + String.format(Locale.getDefault(), "%.2f", e.amount)
            v.findViewById<TextView>(R.id.tvMerchant).text = e.merchant ?: "(未识别商户)"
            v.findViewById<TextView>(R.id.tvMeta).text =
                listOfNotNull(e.day.ifEmpty { null }, e.source, e.category).joinToString(" · ")
            v.setOnClickListener { editEntry(e) }
            v.setOnLongClickListener { deleteEntry(e); true }
            llEntries.addView(v)
        }
    }

    /** 分类下拉: 「全部分类」哨兵 + 内置分类(含娱乐) + 用户自定义分类; 每次刷新时重建以纳入新增自定义分类 */
    private fun rebuildCatSpinner(keepSelection: String?) {
        val items = listOf("全部分类") + Category.allLabels(requireContext())
        // 0.6.5 修复: 原来每次 refresh 都 fCat.adapter = 新 adapter, 会触发 onItemSelected → refreshAll → refresh …
        // 无限循环(账单页持续重绘、uiautomator 永远等不到 idle, 也白耗电)。列表没变就不动 adapter。
        if (items == catItems) {
            val idx = items.indexOf(keepSelection)
            if (idx >= 0 && fCat.selectedItemPosition != idx) fCat.setSelection(idx)
            return
        }
        catItems = items
        val catAdapter = android.widget.ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, items)
        catAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        fCat.adapter = catAdapter
        val idx = items.indexOf(keepSelection)
        if (idx >= 0) fCat.setSelection(idx)
    }

    /* ============ 账本: 编辑(金额/类型) / 删除 ============ */

    /** 0.6.5(用户要求): 账单页点一行直接编辑 —— 金额输错了能改, 类型能换, 也能删 */
    private fun editEntry(entry: LedgerEntry) {
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val box = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, (8 * density).toInt(), pad, 0)
        }
        fun caption(text: String) = TextView(ctx).apply {
            this.text = text
            textSize = 13f
            setTextColor(ctx.getColor(R.color.text_secondary))
            setPadding(0, (10 * density).toInt(), 0, 0)
        }
        box.addView(caption("金额(元)"))
        val etAmount = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(String.format(Locale.US, "%.2f", entry.amount))
            setSelection(text.length)
            textSize = 18f
        }
        box.addView(etAmount)
        // 0.6.9: 商户名也能改(识别错的商户、或想补一个更清楚的名字)
        box.addView(caption("商户"))
        val etMerchant = EditText(ctx).apply {
            setText(entry.merchant ?: "")
            hint = "未识别可留空"
            textSize = 16f
        }
        box.addView(etMerchant)
        // 0.6.9: 日期也能改(补记昨天的账、或纠正识别错的日期)
        box.addView(caption("日期"))
        var selectedDay = entry.day
        val tvDate = TextView(ctx).apply {
            text = selectedDay
            textSize = 16f
            setPadding(0, (8 * density).toInt(), 0, (8 * density).toInt())
            setTextColor(ctx.getColor(R.color.accent_primary))
        }
        tvDate.setOnClickListener {
            val parts = selectedDay.split("-")
            val y = parts.getOrNull(0)?.toIntOrNull() ?: 2026
            val m = (parts.getOrNull(1)?.toIntOrNull() ?: 1) - 1
            val d = parts.getOrNull(2)?.toIntOrNull() ?: 1
            DatePickerDialog(ctx, { _, yy, mm, dd ->
                selectedDay = String.format(Locale.US, "%04d-%02d-%02d", yy, mm + 1, dd)
                tvDate.text = selectedDay
            }, y, m, d).show()
        }
        box.addView(tvDate)
        box.addView(caption("类型"))
        val labels = Category.allLabels(ctx)
        val spCat = Spinner(ctx)
        val spAdapter = android.widget.ArrayAdapter(ctx, android.R.layout.simple_spinner_item, labels)
        spAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spCat.adapter = spAdapter
        labels.indexOf(entry.category).takeIf { it >= 0 }?.let { spCat.setSelection(it) }
        box.addView(spCat)

        val dialog = AlertDialog.Builder(ctx)
            .setTitle("编辑这笔记录")
            .setView(box)
            .setPositiveButton("保存", null)
            .setNeutralButton("删除", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val newAmount = etAmount.text.toString().trim().toDoubleOrNull()
                if (newAmount == null || newAmount <= 0.0) {
                    Toast.makeText(ctx, "请输入大于 0 的金额", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val newCat = spCat.selectedItem?.toString() ?: entry.category
                val newMerchant = etMerchant.text.toString().trim()
                if (newMerchant != (entry.merchant ?: "")) {
                    viewModel.repo.updateEntryMerchant(entry.id, newMerchant)
                }
                if (selectedDay != entry.day) {
                    viewModel.repo.updateEntryDay(entry.id, selectedDay)
                }
                if (newCat != entry.category) {
                    viewModel.repo.updateEntryCategory(entry.id, newCat)
                    if (newMerchant.isNotEmpty()) viewModel.repo.upsertLearnedRule(LearnedRule(newMerchant, newCat))
                }
                if (newAmount != entry.amount) viewModel.repo.updateEntryAmount(entry.id, newAmount)
                Toast.makeText(ctx, "已保存", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                (requireActivity() as MainActivity).refreshAll()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dialog.dismiss()
                deleteEntry(entry)
            }
        }
        dialog.show()
    }

    private fun deleteEntry(entry: LedgerEntry) {
        AlertDialog.Builder(requireContext())
            .setTitle("删除这笔记录?")
            .setMessage(Money.fmt(entry.amount) + " " + (entry.merchant ?: "") + " [" + entry.category + "]")
            .setPositiveButton("删除") { _, _ ->
                viewModel.repo.deleteEntry(entry.id)
                (requireActivity() as MainActivity).refreshAll()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /* ============ CSV 导出 ============ */

    private fun exportCsv() {
        val entries = viewModel.repo.allEntries()
        if (entries.isEmpty()) {
            Toast.makeText(requireContext(), "无数据可导出", Toast.LENGTH_SHORT).show()
            return
        }
        val sb = StringBuilder()
        sb.append("id,day,source,amount,merchant,category,raw\n")
        for (e in entries) {
            sb.append(e.id).append(',')
              .append(e.day).append(',')
              .append(e.source ?: "").append(',')
              .append(Money.fmt(e.amount)).append(',')
              .append(e.merchant ?: "").append(',')
              .append(e.category).append(',')
              .append((e.raw ?: "").replace("\n", " ")).append('\n')
        }
        try {
            val ctx = requireContext()
            val f = File(ctx.externalCacheDir, "notifyledger_export_" + System.currentTimeMillis() + ".csv")
            FileOutputStream(f).use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
            Toast.makeText(ctx, "已导出: " + f.absolutePath, Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(requireContext(), "导出失败: " + e.message, Toast.LENGTH_LONG).show()
        }
    }

    /** 时间筛选下拉 → 起始日期字符串(null=全部) */
    private fun billTimeCutoff(pos: Int): String? {
        val t = TimeUtil.todayDay()
        val d = java.time.LocalDate.parse(t)
        return when (pos) {
            0 -> t // 今天
            1 -> d.minusDays(6).toString() // 近7天(含今天)
            2 -> d.minusDays(29).toString() // 近30天
            3 -> d.minusDays(59).toString() // 近60天
            4 -> d.minusMonths(6).toString() // 近半年
            5 -> d.minusYears(1).toString() // 近1年
            else -> null // 全部
        }
    }
}
