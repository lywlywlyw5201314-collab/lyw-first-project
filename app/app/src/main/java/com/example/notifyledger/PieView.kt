package com.example.notifyledger

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.example.notifyledger.util.Money

/**
 * 分类占比扇形图: 左侧 Canvas 饼图(每个分类不同颜色), 右侧图例(分类名 + 金额 + 百分比);
 * 无数据时显示空状态。不依赖任何图表库。
 */
class PieView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** 按分类顺序分配的不同颜色(内置 6 类 + 自定义分类循环使用, 未知分类用兜底色) */
    private val palette = intArrayOf(
        Color.parseColor("#236B55"), // 餐饮
        Color.parseColor("#D98E32"), // 购物
        Color.parseColor("#3E7CB1"), // 交通
        Color.parseColor("#7A6FB5"), // 生活
        Color.parseColor("#B1589A"), // 娱乐
        Color.parseColor("#8C9A93"), // 其他
        Color.parseColor("#C45454"), // 自定义1
        Color.parseColor("#3E8C8C"), // 自定义2
        Color.parseColor("#B5803E"), // 自定义3
        Color.parseColor("#6B7A8F"), // 自定义4
        Color.parseColor("#8F6B8A"), // 自定义5
        Color.parseColor("#5E8C3E")  // 自定义6
    )
    private val fallbackColor = Color.parseColor("#999999")

    private var slices: List<Pair<String, Double>> = emptyList() // (分类标签, 金额)

    private val paintArc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val paintText = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintLegendTitle = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintLegendSub = Paint(Paint.ANTI_ALIAS_FLAG)
    private val oval = RectF()

    init {
        val labelPx = (13 * resources.displayMetrics.density).toInt()
        paintLegendTitle.textSize = labelPx.toFloat()
        paintLegendTitle.color = Color.parseColor("#202923")
        paintLegendSub.textSize = (12 * resources.displayMetrics.density).toFloat()
        paintLegendSub.color = Color.parseColor("#737D76")
        paintText.textSize = (14 * resources.displayMetrics.density).toFloat()
        paintText.color = Color.WHITE
        paintText.textAlign = Paint.Align.CENTER
    }

    /** 设置数据(按金额降序更醒目), 重绘 */
    fun setData(items: List<Pair<String, Double>>) {
        slices = items.filter { it.second > 0 }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (slices.isEmpty()) {
            paintLegendTitle.color = Color.parseColor("#929B94")
            paintLegendTitle.textAlign = Paint.Align.LEFT
            canvas.drawText("暂无支出数据", 16f * resources.displayMetrics.density,
                height / 2f, paintLegendTitle)
            return
        }
        val total = slices.sumOf { it.second }
        if (total <= 0.0) return

        // 左侧饼图
        val pad = 8f * resources.displayMetrics.density
        val size = (minOf(width * 0.45f, height.toFloat()) - pad * 2).coerceAtLeast(40f)
        val cx = width * 0.25f
        val cy = height / 2f
        val r = size / 2f
        oval.set(cx - r, cy - r, cx + r, cy + r)

        var startAngle = -90f
        slices.forEachIndexed { i, (label, amount) ->
            val sweep = (amount / total * 360f).toFloat()
            paintArc.color = colorFor(label, i)
            canvas.drawArc(oval, startAngle, sweep, true, paintArc)
            startAngle += sweep
        }
        // 中心总额
        val centerLabel = "共 " + Money.fmt(total)
        val textW = paintText.measureText(centerLabel)
        val tY = cy - paintText.textSize / 3f
        // 简单白色底板保证可读
        paintArc.color = Color.WHITE
        canvas.drawRoundRect(cx - textW / 2 - 4f, tY - paintText.textSize - 2f,
            cx + textW / 2 + 4f, tY + 4f, 6f, 6f, paintArc)
        paintText.color = Color.parseColor("#202923")
        canvas.drawText(centerLabel, cx, tY, paintText)

        // 右侧图例
        val lx = width * 0.52f
        val lh = 16f * resources.displayMetrics.density
        var ly = height / 2f - (slices.size * lh) / 2f + lh / 2f
        slices.forEachIndexed { i, (label, amount) ->
            if (ly < 10f) return@forEachIndexed
            paintArc.color = colorFor(label, i)
            canvas.drawRoundRect(lx, ly - 5f * resources.displayMetrics.density,
                lx + 10f * resources.displayMetrics.density, ly + 5f * resources.displayMetrics.density,
                3f, 3f, paintArc)
            paintLegendTitle.color = Color.parseColor("#202923")
            canvas.drawText(label, lx + 18f * resources.displayMetrics.density, ly, paintLegendTitle)
            paintLegendSub.color = Color.parseColor("#737D76")
            val sub = Money.fmt(amount) + "  " + (amount / total * 100).toInt() + "%"
            canvas.drawText(sub, width - 16f * resources.displayMetrics.density -
                    paintLegendSub.measureText(sub), ly, paintLegendSub)
            ly += lh
        }
    }

    /** 颜色按分类标签稳定分配: 前 6 个内置分类固定色, 自定义/未知循环用调色板后段 */
    private fun colorFor(label: String, index: Int): Int = when (label) {
        "餐饮" -> palette[0]
        "购物" -> palette[1]
        "交通" -> palette[2]
        "生活" -> palette[3]
        "娱乐" -> palette[4]
        "其他" -> palette[5]
        else -> palette[6 + (index % (palette.size - 6))]
    }
}
