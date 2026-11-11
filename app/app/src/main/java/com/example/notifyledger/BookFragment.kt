package com.example.notifyledger

import android.content.Context
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import com.example.notifyledger.model.Category
import com.example.notifyledger.model.CustomCategories
import com.example.notifyledger.model.LedgerEntry
import com.example.notifyledger.model.LearnedRule
import com.example.notifyledger.judge.JudgeChain
import com.example.notifyledger.judge.Verdict
import com.example.notifyledger.ocr.OcrHelper
import com.example.notifyledger.parser.PayNotifyParser
import com.example.notifyledger.util.Money
import com.example.notifyledger.util.TimeUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 记账页(评审 §2.6 自 MainActivity 拆出): 粘贴解析/确认入账/手动录入/截图 OCR。
 * 测试后门(原 MainActivity L261–281)原样迁移: [hostResume] 由宿主 onResume 调用, 语义不变。
 */
class BookFragment : Fragment() {

    private val viewModel: BookViewModel by viewModels()
    private val uiScope = CoroutineScope(Dispatchers.Main)

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            tvShotNote.text = "识别中... 本地 OCR 处理截图, 不上传图片"
            // 上下文与学习规则在主线程捕获, 再切 IO 执行: 避免在工作线程调 requireContext(),
            // 也防止识别期间页面状态变化导致上下文丢失
            val ctx = requireContext()
            val rules = viewModel.repo.learnedRules()
            uiScope.launch {
                val results = withContext(Dispatchers.IO) {
                    OcrHelper.recognizeAndJudge(ctx, uri, rules)
                }
                if (!isAdded) return@launch
                if (results == null) {
                    tvShotNote.text = "本机 OCR 引擎暂不可用, 截图识别暂无法完成(请重试, 或改用粘贴支付通知文本)"
                } else if (results.isEmpty()) {
                    tvShotNote.text = "截图中未识别到可入账的支付信息(非支付内容已丢弃, 不保存)"
                } else {
                    var count = 0
                    results.forEach { v ->
                        val entry = LedgerEntry(
                            day = TimeUtil.todayDay(),
                            source = v.source,
                            amount = v.amount ?: 0.0,
                            merchant = v.merchant,
                            category = v.category ?: "其他",
                            raw = "截图OCR: " + (v.raw ?: "")
                        )
                        viewModel.repo.insertEntry(entry)
                        count = count + 1
                    }
                    tvShotNote.text = "截图识别入账 " + count + " 笔(非支付内容已丢弃)"
                    (requireActivity() as MainActivity).refreshAll()
                }
            }
        }
    }

    private lateinit var etPaste: EditText
    private lateinit var etManualAmount: EditText
    private lateinit var etManualMerchant: EditText
    private lateinit var tvPasteNote: TextView
    private lateinit var tvShotNote: TextView
    private lateinit var llCommonCats: LinearLayout
    private lateinit var tvCatHint: TextView
    private lateinit var btnManageCats: Button
    private var viewsReady = false

    /** 常用分类芯片选中项(null = 自动分类); 手动录入时优先套用, 见 onManualAdd */
    private var selectedCommonCat: String? = null

    private val pendingKeeps = mutableListOf<PayNotifyParser.JudgeResult>()
    private val pendingDiscards = mutableListOf<Pair<String, String>>()
    private var confirmIdx = 0

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_book, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        etPaste = view.findViewById(R.id.etPaste)
        etManualAmount = view.findViewById(R.id.etManualAmount)
        etManualMerchant = view.findViewById(R.id.etManualMerchant)
        tvPasteNote = view.findViewById(R.id.tvPasteNote)
        tvShotNote = view.findViewById(R.id.tvShotNote)
        llCommonCats = view.findViewById(R.id.llCommonCats)
        tvCatHint = view.findViewById(R.id.tvCatHint)
        btnManageCats = view.findViewById(R.id.btnManageCats)

        view.findViewById<Button>(R.id.btnParse).setOnClickListener { onSmartParse() }
        view.findViewById<Button>(R.id.btnManualAdd).setOnClickListener { onManualAdd() }
        view.findViewById<Button>(R.id.btnPickScreenshot).setOnClickListener { pickImage.launch("image/*") }
        btnManageCats.setOnClickListener { showManageCatsDialog() }
        buildCommonCatChips()

        viewsReady = true
    }

    /** 宿主 onResume 时调用: 测试后门载入路径 + OCR 提示(原 MainActivity 语义不变) */
    fun hostResume() {
        if (!viewsReady) return
        maybeLoadTestPasteFromIntent()
        uiScope.launch {
            withContext(Dispatchers.IO) { maybeShowTestOcrNote() }
        }
    }

    /* ============ 测试后门: 由 TestCommandReceiver 广播驱动(仅模拟器首版验证用) ============ */

    /** §3.1 修复: 宿主可能未 attached(异常生命周期/Fragment 未 attach 时被 hostResume 调用) → 不再 requireActivity 崩溃 */
    private fun maybeLoadTestPasteFromIntent() {
        val intent = activity?.intent ?: return
        var text = intent.getStringExtra(TestCommandReceiver.EXTRA_TEST_PASTE_TEXT) ?: ""
        if (text.isEmpty()) {
            val b64 = intent.getStringExtra("test_paste_text_b64")
            if (!b64.isNullOrEmpty()) {
                text = String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
            }
        }
        if (text.isEmpty()) return
        etPaste.setText(text)
        tvPasteNote.text = "已载入支付通知, 点「解析并记账」继续"
        tvPasteNote.visibility = View.VISIBLE
    }

    private suspend fun maybeShowTestOcrNote() {
        // 修复: 不在 Dispatchers.IO 上 requireContext(); 先取 prefs, suspend 后查 isAdded
        val ctx = requireContext()
        val prefs = ctx.getSharedPreferences("test_prefs", Context.MODE_PRIVATE)
        val note = prefs.getString("ocr_result", null) ?: return
        prefs.edit().remove("ocr_result").apply()
        if (!isAdded) return
        tvShotNote?.text = note
        tvShotNote?.visibility = View.VISIBLE
    }

    /* ============ 记账: 粘贴 → 判断层 → 确认弹层 ============ */

    private fun onSmartParse() {
        if (!viewsReady) return
        val text = etPaste.text.toString().trim()
        if (text.isEmpty()) {
            tvPasteNote.text = "请输入或粘贴内容"
            tvPasteNote.visibility = View.VISIBLE
            return
        }
        tvPasteNote.visibility = View.GONE
        val segs = PayNotifyParser.splitTransactions(text)
        val rules = viewModel.repo.learnedRules()
        pendingKeeps.clear()
        pendingDiscards.clear()
        val ignoreRules = rules.filter { it.merchant.startsWith("@ignore:") }.map { it.merchant.removePrefix("@ignore:") }
        (if (segs.isNotEmpty()) segs else listOf(text)).forEach { seg ->
            // §2.6: 粘贴路径也改走与通知/OCR 同一套 JudgeChain(忽略规则优先, 本地规则判定),
            // 三入口判定逻辑收口在判断层, 不再各自内联
            when (val v = viewModel.chain.judge(seg, null, ignoreRules)) {
                is Verdict.Keep -> pendingKeeps.add(
                    PayNotifyParser.JudgeResult(
                        verdict = "keep",
                        amount = v.entry.amount,
                        merchant = v.entry.merchant,
                        source = v.entry.source,
                        time = null,
                        category = v.entry.category,
                        via = v.via,
                        raw = v.entry.raw
                    )
                )
                is Verdict.Discard -> pendingDiscards.add(seg to v.reason)
                Verdict.Abstain -> pendingDiscards.add(seg to JudgeChain.ABSTAIN_ALL_REASON)
            }
        }
        if (pendingKeeps.isEmpty()) {
            val reason = pendingDiscards.firstOrNull()?.second ?: "非支付"
            tvPasteNote.text = "未识别到可入账的支付信息: $reason"
            tvPasteNote.visibility = View.VISIBLE
            // 强化反馈: 仅小字提示容易被忽略, 补一条可操作的长按 Toast
            Toast.makeText(
                context,
                "未识别到支付信息($reason), 请检查粘贴内容或点「保存」手动记账",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        confirmIdx = 0
        showConfirmSheet()
    }

    private fun showConfirmSheet() {
        val e = pendingKeeps[confirmIdx]
        val ctx = requireContext()
        // 分类可选(含用户自定义分类), 默认「其他」
        val labels = Category.allLabels(ctx)
        val pad = (16 * ctx.resources.displayMetrics.density).toInt()
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        container.addView(TextView(ctx).apply {
            text = "来源: " + (e.source ?: "未知") + "\n" +
                "金额: " + Money.fmt(e.amount ?: 0.0) + "\n" +
                "商户: " + (e.merchant ?: "未识别")
            textSize = 14f
        })
        container.addView(TextView(ctx).apply {
            text = "分类(默认: 其他, 可改; 选定后同名商户将自动套用)"
            textSize = 12f
            setPadding(0, (4 * ctx.resources.displayMetrics.density).toInt(), 0, 0)
        })
        val defaultIdx = labels.indexOf("其他").let { if (it >= 0) it else labels.size - 1 }
        val catAdapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, labels)
        catAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        val catSpinner = Spinner(ctx).apply {
            this.adapter = catAdapter
            setSelection(defaultIdx)
        }
        container.addView(catSpinner)
        AlertDialog.Builder(ctx)
            .setTitle("确认入账")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                val chosen = catSpinner.selectedItem?.toString() ?: labels[defaultIdx]
                // 用户改了分类且商户名已知: 记住该规则, 下次同名商户自动套用
                val merchantName = e.merchant?.trim().orEmpty()
                if (chosen != e.category && merchantName.isNotEmpty()) {
                    viewModel.repo.upsertLearnedRule(LearnedRule(merchantName, chosen))
                }
                confirmCurrent(chosen)
            }
            .setNegativeButton("下一条/放弃") { _, _ ->
                confirmIdx = confirmIdx + 1
                if (confirmIdx < pendingKeeps.size) {
                    showConfirmSheet()
                } else {
                    tvPasteNote.text = "已入账 " + pendingKeeps.size + " 笔, 忽略 " + pendingDiscards.size + " 条"
                    tvPasteNote.visibility = View.VISIBLE
                    etPaste.setText("")
                    (requireActivity() as MainActivity).refreshAll()
                }
            }
            .show()
    }

    private fun confirmCurrent(catOverride: String) {
        val v = pendingKeeps[confirmIdx]
        val entry = LedgerEntry(
            day = TimeUtil.todayDay(),
            source = v.source,
            amount = v.amount ?: 0.0,
            merchant = v.merchant,
            category = catOverride,
            raw = v.raw ?: ""
        )
        viewModel.repo.insertEntry(entry)
        confirmIdx = confirmIdx + 1
        if (confirmIdx < pendingKeeps.size) {
            showConfirmSheet()
        } else {
            tvPasteNote.text = "共入账 " + pendingKeeps.size + " 笔, 放弃 " + pendingDiscards.size + " 条"
            tvPasteNote.visibility = View.VISIBLE
            etPaste.setText("")
            (requireActivity() as MainActivity).refreshAll()
        }
    }

    /* ============ 手动录入 ============ */

    private fun onManualAdd() {
        if (!viewsReady) return
        val amount = etManualAmount.text.toString().trim().toDoubleOrNull()
        if (amount == null || amount <= 0.0) {
            Toast.makeText(requireContext(), "请输入有效金额", Toast.LENGTH_SHORT).show()
            return
        }
        val merchant = etManualMerchant.text.toString().trim()
        // §4 修复: 常用分类芯片选了就用所选; 未选才自动分类(兜底「其他」)
        val catLabel = selectedCommonCat
            ?: PayNotifyParser.classify(merchant.ifEmpty { null }, viewModel.repo.learnedRules()).category
        val entry = LedgerEntry(
            day = TimeUtil.todayDay(),
            source = null,
            amount = amount,
            merchant = merchant.ifEmpty { null },
            category = catLabel,
            raw = "手动录入"
        )
        viewModel.repo.insertEntry(entry)
        etManualAmount.setText("")
        etManualMerchant.setText("")
        Toast.makeText(requireContext(), "已入账 " + Money.fmt(amount) + " [" + catLabel + "]", Toast.LENGTH_LONG).show()
        selectedCommonCat = null
        buildCommonCatChips()
        (requireActivity() as MainActivity).refreshAll()
    }

    /* ============ 常用分类芯片 + 自定义分类管理(§4: 含娱乐/自定义, 最多 10 个) ============ */

    private fun buildCommonCatChips() {
        if (!viewsReady) return
        val ctx = requireContext()
        llCommonCats.removeAllViews()
        Category.allLabels(ctx).forEach { label ->
            val chip = TextView(ctx)
            chip.text = label
            chip.textSize = 14f
            chip.setPadding(dp(14), dp(8), dp(14), dp(8))
            val sel = selectedCommonCat == label
            chip.setBackgroundResource(if (sel) R.drawable.chip_bg_sel else R.drawable.chip_bg)
            chip.setTextColor(if (sel) 0xFFFFFFFF.toInt() else 0xFF202923.toInt())
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = dp(8)
            chip.setOnClickListener {
                selectedCommonCat = if (sel) null else label
                buildCommonCatChips()
                updateCatHint()
            }
            llCommonCats.addView(chip, lp)
        }
        updateCatHint()
    }

    private fun updateCatHint() {
        tvCatHint.text = if (selectedCommonCat != null) {
            "手动录入将直接记为「" + selectedCommonCat + "」"
        } else {
            "未选择时按商户自动分类, 兜底「其他」"
        }
        tvCatHint.visibility = View.VISIBLE
    }

    private fun showManageCatsDialog() {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val etNew = EditText(ctx)
        etNew.hint = "新分类名"
        etNew.maxLines = 1
        root.addView(etNew)
        val listArea = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        fun rebuildList() {
            listArea.removeAllViews()
            val customs = CustomCategories.all(ctx)
            if (customs.isEmpty()) {
                listArea.addView(TextView(ctx).apply {
                    text = "(暂无自定义分类)"
                    textSize = 13f
                    setTextColor(0xFF929B94.toInt())
                    setPadding(0, dp(10), 0, 0)
                })
            }
            customs.forEach { name ->
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(8), 0, dp(8))
                }
                val tvName = TextView(ctx)
                tvName.text = name
                tvName.textSize = 15f
                row.addView(tvName, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                val tvDel = TextView(ctx)
                tvDel.text = "删除"
                tvDel.setTextColor(0xFFC45454.toInt())
                tvDel.textSize = 13f
                tvDel.setOnClickListener {
                    if (CustomCategories.remove(ctx, name)) {
                        if (selectedCommonCat == name) selectedCommonCat = null
                        rebuildList()
                        buildCommonCatChips()
                    }
                }
                row.addView(tvDel)
                listArea.addView(row)
            }
        }
        rebuildList()
        root.addView(listArea)
        val addBtn = TextView(ctx)
        addBtn.text = "添加"
        addBtn.setTextColor(0xFF236B55.toInt())
        addBtn.gravity = Gravity.CENTER
        addBtn.setPadding(dp(14), dp(6), dp(14), dp(6))
        addBtn.setOnClickListener {
            val reason = CustomCategories.add(ctx, etNew.text.toString())
            if (reason == null) {
                etNew.setText("")
                rebuildList()
                buildCommonCatChips()
            } else {
                Toast.makeText(ctx, reason, Toast.LENGTH_SHORT).show()
            }
        }
        val addLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        addLp.setMargins(0, dp(8), 0, 0)
        root.addView(addBtn, addLp)
        AlertDialog.Builder(ctx)
            .setTitle("管理自定义分类")
            .setMessage("最多 " + CustomCategories.MAX_SIZE + " 个; 新增后账本「常用分类」、账单筛选与规则页自动包含该分类")
            .setView(root)
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
