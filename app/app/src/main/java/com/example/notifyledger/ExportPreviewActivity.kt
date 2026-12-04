package com.example.notifyledger

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.notifyledger.data.LedgerRepository
import com.example.notifyledger.model.LedgerEntry
import com.example.notifyledger.util.Money
import com.example.notifyledger.util.SheetExport
import java.io.File
import java.util.Locale

/**
 * 0.7.8: 导出预览页。
 *
 * 用户要求「选好时段点导出, 打开就能看到表格, 要不要保存由用户决定」, 所以这里:
 *  1. 进入即读库, 把所选时段的流水按 日期/金额/商户/来源/分类 显示成表格;
 *  2. 底部只放用户动作: 保存到手机(写入系统「下载/神记账」) / 分享 / (可选)用表格App打开 / 关闭;
 *  3. 不自动往用户不熟悉的位置落文件, 也不强制拉起系统选择框。
 */
class ExportPreviewActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PERIOD = "period"
        const val EXTRA_FROM = "from"
        const val EXTRA_TO = "to"
        private const val REQ_LEGACY_WRITE = 21
        private const val MAX_PREVIEW_ROWS = 500
    }

    private val repo by lazy { LedgerRepository(this) }

    private lateinit var tvSubtitle: TextView
    private lateinit var tvNote: TextView
    private lateinit var table: LinearLayout
    private lateinit var btnSave: Button
    private lateinit var btnShare: Button
    private lateinit var btnOpenWith: Button

    private var period: String = "本月"
    private var fromDay: String = ""
    private var toDay: String = ""

    private var entries: List<LedgerEntry> = emptyList()
    private var loaded = false
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_export_preview)

        period = intent.getStringExtra(EXTRA_PERIOD) ?: "本月"
        fromDay = intent.getStringExtra(EXTRA_FROM) ?: ""
        toDay = intent.getStringExtra(EXTRA_TO) ?: ""

        tvSubtitle = findViewById(R.id.tvExportSubtitle)
        tvNote = findViewById(R.id.tvExportNote)
        table = findViewById(R.id.tableContainer)
        btnSave = findViewById(R.id.btnSaveToPhone)
        btnShare = findViewById(R.id.btnShareSheet)
        btnOpenWith = findViewById(R.id.btnOpenWith)

        btnSave.isEnabled = false
        btnShare.isEnabled = false
        btnOpenWith.isEnabled = false
        btnOpenWith.visibility = if (canOpenExternally()) View.VISIBLE else View.GONE

        btnSave.setOnClickListener { saveToPhone() }
        btnShare.setOnClickListener { shareSheet() }
        btnOpenWith.setOnClickListener { openWithOtherApp() }
        findViewById<Button>(R.id.btnExportClose).setOnClickListener { finish() }

        loadEntries()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LEGACY_WRITE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                saveToPhone()
            } else {
                Toast.makeText(this, R.string.export_sheet_save_no_permission, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 系统里有没有能看 xlsx 的 App(Excel/WPS/文件管理器…), 有才显示「用表格App打开」 */
    private fun canOpenExternally(): Boolean {
        val probe = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.EMPTY, SheetExport.MIME)
        return packageManager.queryIntentActivities(probe, 0).isNotEmpty()
    }

    private fun loadEntries() {
        Thread {
            try {
                val list = repo.entriesBetween(fromDay, toDay)
                runOnUiThread {
                    entries = list
                    loaded = true
                    if (list.isEmpty()) {
                        tvSubtitle.text = getString(R.string.export_sheet_empty)
                        table.removeAllViews()
                        return@runOnUiThread
                    }
                    val total = list.sumOf { it.amount }
                    tvSubtitle.text = getString(
                        R.string.export_preview_subtitle,
                        period, fromDay, toDay, list.size, Money.fmt(total)
                    )
                    renderTable()
                    btnSave.isEnabled = true
                    btnShare.isEnabled = true
                    btnOpenWith.isEnabled = true
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    tvSubtitle.text = getString(
                        R.string.export_sheet_failed, t.message ?: t.javaClass.simpleName
                    )
                }
            }
        }.start()
    }

    private fun renderTable() {
        table.removeAllViews()
        addRow(listOf("日期", "金额(元)", "商户", "来源", "分类"), header = true)
        entries.take(MAX_PREVIEW_ROWS).forEach { e ->
            addRow(
                listOf(
                    e.day,
                    String.format(Locale.US, "%.2f", e.amount),
                    e.merchant ?: "—",
                    e.source ?: "—",
                    e.category
                )
            )
        }
        addRow(
            listOf("合计", String.format(Locale.US, "%.2f", entries.sumOf { it.amount }), "${entries.size} 笔", "", ""),
            bold = true
        )
        if (entries.size > MAX_PREVIEW_ROWS) {
            tvNote.visibility = View.VISIBLE
            tvNote.text = getString(R.string.export_preview_truncated, MAX_PREVIEW_ROWS, entries.size)
        }
    }

    private fun addRow(cells: List<String>, header: Boolean = false, bold: Boolean = false) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(
                if (header) ContextCompat.getColor(this@ExportPreviewActivity, R.color.surface_secondary)
                else android.graphics.Color.TRANSPARENT
            )
            setPadding(0, dp(if (header) 8 else 6), 0, dp(if (header) 8 else 6))
        }
        val widths = intArrayOf(92, 78, 128, 62, 62)
        val color = if (header) R.color.text_secondary else R.color.text_primary
        cells.forEachIndexed { i, text ->
            val tv = TextView(this).apply {
                this.text = text
                textSize = if (header) 12f else 12.5f
                setTextColor(ContextCompat.getColor(this@ExportPreviewActivity, color))
                typeface = if (header || bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                gravity = if (i == 1) Gravity.END or Gravity.CENTER_VERTICAL else Gravity.START or Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(dp(widths[i]), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
            }
            row.addView(tv)
        }
        table.addView(row)
    }

    private fun fileName(): String = "神记账账单_${period}_${fromDay}_${toDay}.xlsx"

    private fun buildXlsx(file: File): File {
        file.parentFile?.mkdirs()
        val rows = entries.map { e -> listOf(e.day, e.amount, e.merchant ?: "", e.source ?: "", e.category) }
        val total = entries.sumOf { it.amount }
        return SheetExport.writeXlsx(
            file, period,
            listOf("日期", "金额(元)", "商户", "来源", "分类"),
            rows,
            listOf("合计", total, "${entries.size} 笔", "", "")
        )
    }

    /** 保存到系统「下载/神记账」— 用户点一下才落盘, 不点就只在内存/缓存里 */
    private fun saveToPhone() {
        if (!loaded || busy) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_LEGACY_WRITE)
            return
        }
        busy = true
        btnSave.isEnabled = false
        Thread {
            var message: String? = null
            try {
                val name = fileName()
                val shown = "下载/神记账/$name"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, name)
                        put(MediaStore.Downloads.MIME_TYPE, SheetExport.MIME)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/神记账")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("系统未返回下载文件位置")
                    val tmp = buildXlsx(File(cacheDir, "export_tmp/$name"))
                    resolver.openOutputStream(uri)?.use { out -> tmp.inputStream().use { it.copyTo(out) } }
                        ?: throw IllegalStateException("无法写入下载目录")
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "神记账"
                    ).apply { mkdirs() }
                    buildXlsx(File(dir, name))
                }
                message = getString(R.string.export_sheet_saved_downloads, shown)
            } catch (t: Throwable) {
                message = getString(R.string.export_sheet_failed, t.message ?: t.javaClass.simpleName)
            }
            val msg = message
            runOnUiThread {
                if (!isFinishing) {
                    msg?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
                    busy = false
                    btnSave.isEnabled = loaded
                }
            }
        }.start()
    }

    private fun shareSheet() {
        if (!loaded || busy) return
        busy = true
        btnShare.isEnabled = false
        Thread {
            try {
                val file = buildXlsx(File(cacheDir, "exports/${fileName()}"))
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                runOnUiThread {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = SheetExport.MIME
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        clipData = ClipData.newRawUri("账单表格", uri)
                    }
                    try {
                        startActivity(Intent.createChooser(send, getString(R.string.export_sheet_share)))
                    } catch (ignored: ActivityNotFoundException) {
                        Toast.makeText(this, R.string.export_sheet_no_share_app, Toast.LENGTH_LONG).show()
                    }
                    busy = false
                    btnShare.isEnabled = loaded
                }
            } catch (t: Throwable) {
                val msg = getString(R.string.export_sheet_failed, t.message ?: t.javaClass.simpleName)
                runOnUiThread {
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    busy = false
                    btnShare.isEnabled = loaded
                }
            }
        }.start()
    }

    private fun openWithOtherApp() {
        if (!loaded || busy) return
        busy = true
        btnOpenWith.isEnabled = false
        Thread {
            try {
                val file = buildXlsx(File(cacheDir, "exports/${fileName()}"))
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                runOnUiThread {
                    val view = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, SheetExport.MIME)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        clipData = ClipData.newRawUri("账单表格", uri)
                    }
                    try {
                        startActivity(Intent.createChooser(view, getString(R.string.export_sheet_open_title)))
                    } catch (ignored: ActivityNotFoundException) {
                        Toast.makeText(this, getString(R.string.export_sheet_saved, file.absolutePath), Toast.LENGTH_LONG).show()
                    }
                    busy = false
                    btnOpenWith.isEnabled = loaded
                }
            } catch (t: Throwable) {
                val msg = getString(R.string.export_sheet_failed, t.message ?: t.javaClass.simpleName)
                runOnUiThread {
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    busy = false
                    btnOpenWith.isEnabled = loaded
                }
            }
        }.start()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}