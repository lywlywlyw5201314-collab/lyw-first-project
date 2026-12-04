package com.example.notifyledger

import com.example.notifyledger.util.SheetExport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.zip.ZipFile

/** 0.7.8: 分析页「导出表格」的最小 XLSX 生成器自检(不依赖 Excel, 只校验包结构与单元格 XML) */
class SheetExportTest {

    private fun export(): File {
        val f = File.createTempFile("sheet-export-test", ".xlsx")
        SheetExport.writeXlsx(
            f,
            "本月",
            listOf("日期", "金额(元)", "商户", "来源", "分类"),
            listOf(
                listOf("2026-12-01", 12.5, "瑞幸<咖啡>&", "微信", "餐饮"),
                listOf("2026-12-02", 100.0, "张三", "支付宝", "其他")
            ),
            listOf("合计", 112.5, "2 笔", "", "")
        )
        return f
    }

    @Test
    fun xlsxIsValidZipWithRequiredParts() {
        val f = export()
        ZipFile(f).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toSet()
            assertTrue("[Content_Types].xml" in names)
            assertTrue("_rels/.rels" in names)
            assertTrue("xl/workbook.xml" in names)
            assertTrue("xl/_rels/workbook.xml.rels" in names)
            assertTrue("xl/worksheets/sheet1.xml" in names)
        }
        f.delete()
    }

    @Test
    fun sheetXmlHasHeaderRowsAndEscapedValues() {
        val f = export()
        val xml: String
        ZipFile(f).use { zip ->
            xml = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml"))
                .bufferedReader(Charsets.UTF_8).readText()
        }
        // 表头 + 2 行数据 + 合计行
        assertEquals(4, Regex("<row r=").findAll(xml).count())
        assertTrue(xml.contains("日期"), "表头日期")
        // 金额是数值单元格, 可以直接再求和
        assertTrue(xml.contains("<c r=\"B2\"><v>12.5</v></c>"), "数值单元格")
        // 特殊字符被转义, 不会破坏 XML
        assertTrue(xml.contains("瑞幸&lt;咖啡&gt;&amp;"), "XML 转义")
        assertTrue(xml.contains("合计"), "合计行")
        assertFalse(xml.contains("瑞幸<咖啡>"), "原始尖括号不应出现")
        f.delete()
    }

    @Test
    fun sheetNameIsSanitized() {
        val f = File.createTempFile("sheet-name-test", ".xlsx")
        SheetExport.writeXlsx(f, "[本月]:*?/\\", listOf("a"), listOf(listOf("1")))
        val wb = ZipFile(f).use { zip ->
            zip.getInputStream(zip.getEntry("xl/workbook.xml")).bufferedReader(Charsets.UTF_8).readText()
        }
        assertFalse(Regex("[\\[\\]:*?/\\\\]").containsMatchIn(
            Regex("name=\"([^\"]*)\"").find(wb)!!.groupValues[1]
        ))
        f.delete()
    }
}