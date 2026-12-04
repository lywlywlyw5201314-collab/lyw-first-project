package com.example.notifyledger.util

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 0.7.8: 极简 XLSX 导出器(不引第三方库, 只依赖 java.util.zip)。
 *
 * 生成的是最小可用工作簿: 5 个 zip 条目(Content_Types / _rels / workbook / workbook.rels / sheet1)。
 * 文本用 inlineStr 单元格, 金额用数值单元格(Excel/WPS 里可以直接再求和), 首行冻结、列宽按内容预设。
 * 用 Excel、WPS、Google Sheets 打开都能正常显示 —— 不需要 styles.xml。
 */
object SheetExport {

    private const val CONTENT_TYPE_SHEET =
        "application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"
    private const val SHEET_MIME =
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

    /** 导出用的表格类型标记, 供 Intent 使用 */
    const val MIME = SHEET_MIME

    /**
     * 写一个单页 XLSX。
     *
     * @param file     目标文件(父目录需已存在)
     * @param sheetName 工作表名(≤31 字符, 不能含 []:*?/\)
     * @param header   表头(第一行)
     * @param rows     数据行; 值为 [Number] 时写成数值单元格, 其余按字符串写
     * @param totalRow 可选合计行(最后一行)
     * @return 写入的 file
     */
    fun writeXlsx(
        file: File,
        sheetName: String,
        header: List<String>,
        rows: List<List<Any?>>,
        totalRow: List<Any?>? = null
    ): File {
        val allRows = ArrayList<List<Any?>>(rows.size + 2)
        allRows.add(header)
        allRows.addAll(rows)
        if (totalRow != null) allRows.add(totalRow)

        val widths = IntArray(header.size) { i ->
            (allRows.map { row -> cellText(row.getOrNull(i)).length }.maxOrNull() ?: 0)
                .coerceIn(8, 40)
        }

        val sheet = buildSheetXml(allRows, widths)
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            put(zos, "[Content_Types].xml", CONTENT_TYPES)
            put(zos, "_rels/.rels", ROOT_RELS)
            put(zos, "xl/workbook.xml", workbookXml(safeSheetName(sheetName)))
            put(zos, "xl/_rels/workbook.xml.rels", WORKBOOK_RELS)
            put(zos, "xl/worksheets/sheet1.xml", sheet)
        }
        return file
    }

    /* ---------------- XML 片段 ---------------- */

    private fun buildSheetXml(rows: List<List<Any?>>, widths: IntArray): String {
        val sb = StringBuilder(4096)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
        sb.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">")
        // 冻结第一行(表头), 向下滚动时表头一直可见
        sb.append("<sheetViews><sheetView workbookViewId=\"0\">")
        sb.append("<pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>")
        sb.append("</sheetView></sheetViews>")
        sb.append("<cols>")
        widths.forEachIndexed { i, w ->
            sb.append("<col min=\"").append(i + 1).append("\" max=\"").append(i + 1)
                .append("\" width=\"").append(w).append("\" customWidth=\"1\"/>")
        }
        sb.append("</cols><sheetData>")
        rows.forEachIndexed { r, row ->
            val rowNo = r + 1
            sb.append("<row r=\"").append(rowNo).append("\">")
            row.forEachIndexed { c, value ->
                val ref = colName(c) + rowNo
                if (value is Number) {
                    sb.append("<c r=\"").append(ref).append("\"><v>")
                        .append(numText(value)).append("</v></c>")
                } else {
                    sb.append("<c r=\"").append(ref).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                        .append(escapeXml(cellText(value))).append("</t></is></c>")
                }
            }
            sb.append("</row>")
        }
        sb.append("</sheetData></worksheet>")
        return sb.toString()
    }

    private fun workbookXml(sheetName: String): String =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" " +
            "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">" +
            "<sheets><sheet name=\"${escapeXml(sheetName)}\" sheetId=\"1\" r:id=\"rId1\"/></sheets>" +
            "</workbook>"

    private const val CONTENT_TYPES =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>" +
            "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"" + CONTENT_TYPE_SHEET + "\"/>" +
            "</Types>"

    private const val ROOT_RELS =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>" +
            "</Relationships>"

    private const val WORKBOOK_RELS =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/>" +
            "</Relationships>"

    /* ---------------- 工具 ---------------- */

    private fun put(zos: ZipOutputStream, path: String, content: String) {
        zos.putNextEntry(ZipEntry(path))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    /** 0 → A, 25 → Z, 26 → AA … */
    private fun colName(index: Int): String {
        var n = index
        val sb = StringBuilder()
        while (true) {
            sb.append(('A' + n % 26))
            n = n / 26 - 1
            if (n < 0) break
        }
        return sb.reverse().toString()
    }

    private fun cellText(v: Any?): String = when (v) {
        null -> ""
        is Number -> numText(v)
        else -> v.toString()
    }

    /** 金额统一保留两位小数, 但不写多余的 0: 12.50 → 12.5, 100.00 → 100(Excel 按数值处理) */
    private fun numText(v: Number): String = when (v) {
        is Double, is Float -> String.format("%.2f", v.toDouble()).trimEnd('0').trimEnd('.')
        else -> v.toString()
    }

    private fun escapeXml(s: String): String = buildString(s.length + 8) {
        for (ch in s) when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            else -> append(ch)
        }
    }

    private fun safeSheetName(name: String): String {
        val cleaned = name.replace(Regex("[\\[\\]:*?/\\\\]"), " ").trim().ifEmpty { "账单" }
        return if (cleaned.length <= 31) cleaned else cleaned.substring(0, 31)
    }
}