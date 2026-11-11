package com.example.notifyledger

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.notifyledger.util.MonitorLog

/** 0.5.0 测试版 弹窗监控小窗: 通知原文列表。点按整行或原文展开/收起(默认 2 行)。 */
class MonitorAdapter : RecyclerView.Adapter<MonitorAdapter.Row>() {

    private var entries: List<MonitorLog.Entry> = emptyList()

    fun submit(list: List<MonitorLog.Entry>) {
        entries = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_monitor, parent, false)
        return Row(v)
    }

    override fun onBindViewHolder(holder: Row, position: Int) = holder.bind(entries[position])

    override fun getItemCount(): Int = entries.size

    class Row(v: View) : RecyclerView.ViewHolder(v) {
        private val time: TextView = v.findViewById(R.id.tvMonTime)
        private val pkg: TextView = v.findViewById(R.id.tvMonPkg)
        private val verdict: TextView = v.findViewById(R.id.tvMonVerdict)
        private val raw: TextView = v.findViewById(R.id.tvMonRaw)
        private var expanded = false
        private val timeFmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())

        fun bind(e: MonitorLog.Entry) {
            expanded = false
            raw.maxLines = 2
            time.text = timeFmt.format(java.util.Date(e.time))
            pkg.text = e.pkg
            verdict.text = verdictText(e.verdict)
            raw.text = e.raw
            val ctx = itemView.context
            verdict.setTextColor(
                when (e.verdict) {
                    MonitorLog.V_KEPT -> ContextCompat.getColor(ctx, R.color.accent_primary)
                    MonitorLog.V_DISCARD, MonitorLog.V_ABSTAIN, MonitorLog.V_DEDUP -> 0xFFB45309.toInt()
                    else -> ContextCompat.getColor(ctx, R.color.text_secondary)
                }
            )
            val toggle: () -> Unit = {
                expanded = !expanded
                raw.maxLines = if (expanded) Int.MAX_VALUE else 2
            }
            raw.setOnClickListener { toggle() }
            itemView.setOnClickListener { toggle() }
        }

        private fun verdictText(v: String): String = when (v) {
            MonitorLog.V_KEPT -> "已入账"
            MonitorLog.V_GATE_DROP -> "未识别(非支付)"
            MonitorLog.V_DEDUP -> "去重(未入账)"
            MonitorLog.V_DISCARD -> "丢弃"
            MonitorLog.V_ABSTAIN -> "未判定"
            else -> "待定"
        }
    }
}
