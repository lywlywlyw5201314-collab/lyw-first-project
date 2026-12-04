package com.example.notifyledger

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

/** 分析页(评审 §2.6 自 MainActivity 拆出): 时段(本周/本月/本季度/本半年/本一年)统计 + 分类扇形图 + 通知监听状态/自检。 */
class StatsFragment : Fragment() {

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

        spPeriod.setSelection(2) // 默认「本月」(0=今天, 1=本周)
        spPeriod.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                refresh()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        viewsReady = true
    }

    /** 刷新分析页: 按所选时段统计(总额/笔数/分类扇形图) + 监听状态 */
    fun refresh() {
        if (!viewsReady) return
        val today = TimeUtil.todayDay()
        val period = spPeriod.selectedItem?.toString() ?: "本月"
        val start = startOfPeriod(period)
        tvWeekTotal.text = Money.fmt(viewModel.repo.sumBetween(start, today))
        tvTodayTotal.text = Money.fmt(viewModel.repo.sumBetween(today, today))
        tvCountTotal.text = viewModel.repo.countBetween(start, today).toString()
        pieView.setData(viewModel.repo.sumByCategory(start, today))
        tvAnalytics.text = buildStats(period, start, today)
        reloadListenerStatus()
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

    /* ============ 分析页 ============ */

    private fun buildStats(period: String, start: String, today: String): String {
        val total = viewModel.repo.sumBetween(start, today)
        val count = viewModel.repo.countBetween(start, today)
        val todaySum = viewModel.repo.sumBetween(today, today)
        val todayCount = viewModel.repo.countBetween(today, today)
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

    /* ============ 0.7.8 导出表格(按所选时段) ============ */

    /**
     * 把「支出概览」当前选中时段(spPeriod: 今天/本周/本月/本季度/本半年/本一年)的流水
     * 交给 ExportPreviewActivity 显示成表格 — 打开就能看到内容, 是否保存/分享由用户自己决定。
     * 没有数据时不进空页面, 直接提示先记账。
     */
    private fun exportPeriodSheet() {
        val ctx = requireContext()
        val today = TimeUtil.todayDay()
        val period = spPeriod.selectedItem?.toString() ?: "本月"
        val start = startOfPeriod(period)
        if (viewModel.repo.countBetween(start, today) == 0) {
            Toast.makeText(ctx, getString(R.string.export_sheet_empty), Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(
            Intent(ctx, ExportPreviewActivity::class.java).apply {
                putExtra(ExportPreviewActivity.EXTRA_PERIOD, period)
                putExtra(ExportPreviewActivity.EXTRA_FROM, start)
                putExtra(ExportPreviewActivity.EXTRA_TO, today)
            }
        )
    }
}