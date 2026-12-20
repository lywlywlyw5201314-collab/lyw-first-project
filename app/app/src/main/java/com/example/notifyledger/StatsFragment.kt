package com.example.notifyledger

import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.Button
import android.widget.ImageButton
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import com.example.notifyledger.util.Money
import com.example.notifyledger.util.TimeUtil
import java.time.LocalDate

/** 分析页(评审 §2.6 自 MainActivity 拆出): 时段(今天/本周/本月/本季度/本半年/本一年/自定义)统计 + 分类扇形图 + 通知监听状态/自检。 */
class StatsFragment : Fragment() {

    private companion object {
        /** 与 arrays.xml period_entries 最后一项一致 */
        const val PERIOD_CUSTOM = "自定义…"
        const val PREFS = "stats_range"
        const val KEY_FROM = "custom_from"
        const val KEY_TO = "custom_to"
    }

    private val viewModel: StatsViewModel by viewModels()

    private lateinit var spPeriod: Spinner
    private lateinit var tvWeekTotal: TextView
    private lateinit var tvTodayTotal: TextView
    private lateinit var tvCountTotal: TextView
    private lateinit var btnExportSheet: TextView
    private lateinit var pieView: PieView
    private lateinit var tvAnalytics: TextView
    private lateinit var tvListenerStatus: TextView
    private var viewsReady = false

    /** 用户自选的起止日期(0.7.11), 空串表示还没选过 */
    private var customFrom = ""
    private var customTo = ""

    /** 从设置里恢复「自定义」选项时, 不要再弹一次日期选择框 */
    private var customRestored = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_stats, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        spPeriod = view.findViewById(R.id.spPeriod)
        tvWeekTotal = view.findViewById(R.id.tvWeekTotal)
        tvTodayTotal = view.findViewById(R.id.tvTodayTotal)
        tvCountTotal = view.findViewById(R.id.tvCountTotal)
        btnExportSheet = view.findViewById(R.id.btnExportSheet)
        pieView = view.findViewById(R.id.pieView)
        tvAnalytics = view.findViewById(R.id.tvAnalytics)
        tvListenerStatus = view.findViewById(R.id.tvListenerStatus)

        view.findViewById<Button>(R.id.btnOpenListenerSettings).setOnClickListener {
            requireContext().startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        view.findViewById<ImageButton>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }
        btnExportSheet.setOnClickListener { exportPeriodSheet() }

        restoreCustomRange()

        spPeriod.setSelection(2) // 默认「本月」(0=今天, 1=本周)
        spPeriod.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val period = spPeriod.selectedItem?.toString() ?: "本月"
                if (period == PERIOD_CUSTOM && !customRestored && position == spPeriod.count - 1) {
                    // 用户主动选了「自定义…」→ 让他先选起止日期
                    pickCustomRange()
                    return
                }
                customRestored = false
                refresh()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        viewsReady = true
        if (customFrom.isNotEmpty() && customTo.isNotEmpty()) {
            customRestored = true
            spPeriod.setSelection(spPeriod.count - 1)
        }
    }

    private fun prefs(): android.content.SharedPreferences =
        requireContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun restoreCustomRange() {
        customFrom = prefs().getString(KEY_FROM, "") ?: ""
        customTo = prefs().getString(KEY_TO, "") ?: ""
    }

    /** 刷新分析页: 按所选时段统计(总额/笔数/分类扇形图) + 监听状态 */
    fun refresh() {
        if (!viewsReady) return
        val (start, end) = currentRange()
        tvWeekTotal.text = Money.fmt(viewModel.repo.sumBetween(start, end))
        tvTodayTotal.text = Money.fmt(viewModel.repo.sumBetween(TimeUtil.todayDay(), TimeUtil.todayDay()))
        tvCountTotal.text = viewModel.repo.countBetween(start, end).toString()
        pieView.setData(viewModel.repo.sumByCategory(start, end))
        tvAnalytics.text = buildStats(periodLabel(), start, end)
        reloadListenerStatus()
    }

    private fun periodLabel(): String {
        val period = spPeriod.selectedItem?.toString() ?: "本月"
        return if (period == PERIOD_CUSTOM) "自定义" else period
    }

    /** 当前选中时段对应的 [起, 止] 日期(自定义就用用户选的日期) */
    private fun currentRange(): Pair<String, String> {
        val today = TimeUtil.todayDay()
        val period = spPeriod.selectedItem?.toString() ?: "本月"
        if (period == PERIOD_CUSTOM) {
            if (customFrom.isNotEmpty() && customTo.isNotEmpty()) {
                return if (customFrom <= customTo) customFrom to customTo else customTo to customFrom
            }
            return TimeUtil.firstOfMonth() to today
        }
        return startOfPeriod(period) to today
    }

    /** 时段选项(与 arrays.xml period_entries 文案一致)→ 该时段起始日 */
    private fun startOfPeriod(period: String): String = when (period) {
        "今天" -> TimeUtil.todayDay()
        "本周" -> TimeUtil.mondayOfToday()
        "本季度" -> TimeUtil.firstOfQuarter()
        "本半年" -> TimeUtil.firstOfHalfYear()
        "本一年" -> TimeUtil.firstOfYear()
        else -> TimeUtil.firstOfMonth() // 本月(默认)
    }

    /** 0.7.11: 先选起始日期, 再选结束日期, 选完立刻按这个区间重新统计 */
    private fun pickCustomRange() {
        val fromBase = parseDateOrToday(customFrom)
        DatePickerDialog(
            requireContext(),
            { _, y, m, d ->
                val from = LocalDate.of(y, m + 1, d)
                val toBase = parseDateOrToday(customTo)
                DatePickerDialog(
                    requireContext(),
                    { _, y2, m2, d2 ->
                        var to = LocalDate.of(y2, m2 + 1, d2)
                        if (to.isBefore(from)) {
                            to = from
                            Toast.makeText(requireContext(), R.string.stats_custom_invalid, Toast.LENGTH_SHORT).show()
                        }
                        customFrom = from.toString()
                        customTo = to.toString()
                        prefs().edit().putString(KEY_FROM, customFrom).putString(KEY_TO, customTo).apply()
                        customRestored = false
                        refresh()
                    },
                    toBase.year, toBase.monthValue - 1, toBase.dayOfMonth
                ).apply {
                    setTitle(R.string.stats_custom_end)
                }.show()
            },
            fromBase.year, fromBase.monthValue - 1, fromBase.dayOfMonth
        ).apply {
            setTitle(R.string.stats_custom_start)
        }.show()
    }

    private fun parseDateOrToday(day: String): LocalDate = try {
        LocalDate.parse(day)
    } catch (ignored: Exception) {
        LocalDate.now()
    }

    /* ============ 分析页 ============ */

    private fun buildStats(period: String, start: String, today: String): String {
        val total = viewModel.repo.sumBetween(start, today)
        val count = viewModel.repo.countBetween(start, today)
        val todaySum = viewModel.repo.sumBetween(TimeUtil.todayDay(), TimeUtil.todayDay())
        val todayCount = viewModel.repo.countBetween(TimeUtil.todayDay(), TimeUtil.todayDay())
        val byCat = viewModel.repo.sumByCategory(start, today)
        val sb = StringBuilder()
        sb.append("今天已花: ").append(Money.fmt(todaySum)).append(", ").append(todayCount).append(" 笔\n")
        sb.append(period + "已花: ").append(Money.fmt(total)).append(',').append(count).append(" 笔\n")
        sb.append(period).append("分类: ")
        if (byCat.isEmpty()) {
            sb.append("(暂无)")
        } else {
            byCat.forEach { (cat, sum) -> sb.append(cat).append(' ').append(Money.fmt(sum)).append("  ") }
        }
        sb.append('\n').append("近 7 天: ")
        viewModel.repo.dailyTotals(TimeUtil.lastNDays(7)).forEach { (day, sum) ->
            sb.append(day.takeLast(5)).append("=").append(Money.fmt(sum)).append("  ")
        }
        return sb.toString()
    }

    private fun reloadListenerStatus() {
        val ctx = requireContext()
        val enabled = NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
        tvListenerStatus.text =
            if (enabled) "已开启: 支付通知会自动识别入账, 其他信息自动忽略"
            else "未开启: 点「开启通知监听」授权, 通知功能才会生效"
    }

    /* ============ 0.7.8 导出表格(按所选时段/0.7.11 支持自定义起止日期) ============ */

    /**
     * 把「支出概览」当前选中时段的流水交给 ExportPreviewActivity 显示成表格 —
     * 打开就能看到内容, 是否保存/分享由用户自己决定。没有数据时不进空页面, 直接提示先记账。
     */
    private fun exportPeriodSheet() {
        val ctx = requireContext()
        val (start, end) = currentRange()
        if (viewModel.repo.countBetween(start, end) == 0) {
            Toast.makeText(ctx, getString(R.string.export_sheet_empty), Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(
            Intent(ctx, ExportPreviewActivity::class.java).apply {
                putExtra(ExportPreviewActivity.EXTRA_PERIOD, periodLabel())
                putExtra(ExportPreviewActivity.EXTRA_FROM, start)
                putExtra(ExportPreviewActivity.EXTRA_TO, end)
            }
        )
    }
}