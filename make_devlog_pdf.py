# -*- coding: utf-8 -*-
"""生成《神迹账开发日志汇总》DOCX（后续用 LibreOffice Kit 转 PDF）。"""
from docx import Document
from docx.shared import Pt, Cm, RGBColor
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.enum.table import WD_TABLE_ALIGNMENT
from docx.oxml.ns import qn
from docx.oxml import OxmlElement

BODY_FONT = "宋体"
HEAD_FONT = "微软雅黑"
ACCENT = RGBColor(0x1F, 0x4E, 0x5A)
GREY = RGBColor(0x55, 0x55, 0x55)


def set_font(run, name, size=None, bold=None, color=None):
    run.font.name = name
    run._element.get_or_add_rPr().rFonts.set(qn("w:eastAsia"), name)
    if size is not None:
        run.font.size = Pt(size)
    if bold is not None:
        run.bold = bold
    if color is not None:
        run.font.color.rgb = color


def body(doc, text, size=10.5, space_after=5, indent=True):
    p = doc.add_paragraph()
    pf = p.paragraph_format
    pf.space_before = Pt(0)
    pf.space_after = Pt(space_after)
    pf.line_spacing = 1.4
    if indent:
        pf.first_line_indent = Pt(size * 2)
    r = p.add_run(text)
    set_font(r, BODY_FONT, size)
    return p


def bullet(doc, title, text, size=10.5):
    p = doc.add_paragraph()
    pf = p.paragraph_format
    pf.space_before = Pt(0)
    pf.space_after = Pt(4)
    pf.line_spacing = 1.35
    pf.left_indent = Cm(0.75)
    pf.first_line_indent = Cm(-0.45)
    r1 = p.add_run(title)
    set_font(r1, BODY_FONT, size, bold=True)
    r2 = p.add_run(text)
    set_font(r2, BODY_FONT, size)
    return p


def heading(doc, text, level=1):
    p = doc.add_paragraph()
    pf = p.paragraph_format
    pf.space_before = Pt(12 if level == 1 else 8)
    pf.space_after = Pt(5)
    pf.keep_with_next = True
    r = p.add_run(text)
    set_font(r, HEAD_FONT, 13.5 if level == 1 else 11.5, bold=True, color=ACCENT)
    # 底部细线，仅一级标题
    if level == 1:
        pPr = p._p.get_or_add_pPr()
        pbdr = OxmlElement("w:pBdr")
        bottom = OxmlElement("w:bottom")
        bottom.set(qn("w:val"), "single")
        bottom.set(qn("w:sz"), "6")
        bottom.set(qn("w:space"), "3")
        bottom.set(qn("w:color"), "1F4E5A")
        pbdr.append(bottom)
        pPr.append(pbdr)
    return p


def shade(cell, color_hex):
    tcPr = cell._tc.get_or_add_tcPr()
    shd = OxmlElement("w:shd")
    shd.set(qn("w:val"), "clear")
    shd.set(qn("w:color"), "auto")
    shd.set(qn("w:fill"), color_hex)
    tcPr.append(shd)


doc = Document()

# 页面：A4，适度页边距
sec = doc.sections[0]
sec.page_width = Cm(21.0)
sec.page_height = Cm(29.7)
sec.left_margin = Cm(2.2)
sec.right_margin = Cm(2.2)
sec.top_margin = Cm(2.0)
sec.bottom_margin = Cm(2.0)

# 默认样式
normal = doc.styles["Normal"]
normal.font.name = BODY_FONT
normal._element.rPr.rFonts.set(qn("w:eastAsia"), BODY_FONT)
normal.font.size = Pt(10.5)

# 标题
t = doc.add_paragraph()
t.alignment = WD_ALIGN_PARAGRAPH.CENTER
t.paragraph_format.space_after = Pt(2)
set_font(t.add_run("神迹账（审记账）开发日志汇总"), HEAD_FONT, 20, bold=True, color=ACCENT)

st = doc.add_paragraph()
st.alignment = WD_ALIGN_PARAGRAPH.CENTER
st.paragraph_format.space_after = Pt(14)
set_font(st.add_run("2026-10-23 — 2026-11-15 · 版本迭代、问题与解决"), BODY_FONT, 10.5, color=GREY)

heading(doc, "一、项目与目标")
body(doc,
     "神迹账（应用名：审记账）是一款 Android 记账 App：读取手机通知里的微信、支付宝等支付弹窗，自动记一笔账；"
     "也支持粘贴支付文本和手动录入。设计原则是只处理支付信息、非支付内容立即丢弃、账本数据只存本机。"
     "项目同时维护网页端（web/）和 Android 端（app/），两边解析规则保持 1:1 对齐。")

heading(doc, "二、开发历程")
bullet(doc, "10 月下旬：", "搭好 JDK17、Gradle、Android SDK 与 Pixel 4 模拟器环境；10-26 完成第一版四页面"
       "（记账 / 账单 / 规则 / 分析），粘贴、手动、通知监听、截图 OCR 四个入口全部接入。")
bullet(doc, "10 月底—11 月初：", "按 10-25 日志修复通知不入账（缺 POST_NOTIFICATIONS）与商户提取；"
       "11-01 双端解析器 1:1 对齐；11-02 去掉 AI 判断、改本地学习规则，规则页支持改类型 / 丢弃 / 删除；"
       "11-03 完成 30 天代码评审，修复隐私日志脱敏、金额改整数分等问题；11-05—11-07 拆 Fragment、"
       "换 JUnit5、升级 AGP 9 / Gradle 9 工具链。")
bullet(doc, "11-11 起进入版本化迭代：", "v0.5.0 监控小窗与银行 / 平台识别 → v0.5.1 实时刷新、默认规则页 → "
       "v0.5.2 按用户要求删除全部去重 → v0.5.3 服务状态与自检 → v0.5.4 自检反馈、诊断行、电池豁免 → "
       "v0.5.5 后台保活、自愈、一键重连 → v0.5.6 双进程常驻监控（删后台仍识别 + 开关）→ "
       "v0.5.7 删后台自检自愈、关自检开关 → v0.5.8 自检自动重试与根因提示 → "
       "v0.5.9 纯数字不入账、规则页逐笔可改、最近 10 笔。")
bullet(doc, "11-14—11-15：", "v0.6.0 删除首页监控面板（后台能力保留）、自检移入设置页、逐项写明用途、"
       "通知记录只留 8 条；v0.6.1 按用户要求删除截图识别，设置页新增「一键设置」两步直达"
       "（① 打开系统通知使用权页 ② 回来点自检）。")

heading(doc, "三、已完成的核心能力")
bullet(doc, "通知自动入账：", "入口门 → 判断链（规则 / 学习 / 忽略）→ 入账 → 广播刷新四个页面；"
       "非支付弹窗只进通知记录，不入账。")
bullet(doc, "学习规则闭环：", "改类型学一条规则、丢弃学 @ignore 规则、删除只删这一笔不动规则。")
bullet(doc, "常驻监控：", "监听与常驻服务放在 :monitor 独立进程，最近任务划掉仍能识别弹窗；"
       "关闭开关即自动断开服务连接。")
bullet(doc, "自检与排查：", "应用自发测试通知验证「弹窗 → 入账」链路，未捕获自动重试 3 轮并给出根因，"
       "可一键跳转系统通知使用权页。")
bullet(doc, "体验优化：", "纯数字通知三层防护、规则页逐笔管理、通知记录 8 条、设置页一键设置；"
       "删除截图识别后 APK 由 48.8 MB 降到 7.3 MB。")

heading(doc, "四、遇到的问题与解决办法")
rows = [
    ("遇到的现象", "原因", "解决办法"),
    ("支付弹窗完全不触发监听", "API 34 缺 POST_NOTIFICATIONS，notify 静默失败",
     "补 manifest 权限、启动时申请，测试用 pm grant"),
    ("账单分类全显示「餐饮」", "用英文 key 索引中文分类，索引恒为 -1",
     "直接读取中文分类并加注释"),
    ("删掉后台后不再识别弹窗", "主进程被系统杀掉", "监听与常驻服务放入 :monitor 独立进程；"
     "再加开关门，关态直接忽略弹窗"),
    ("状态「已连接」但自检不通过", "通知使用权关过又开，系统不会重绑监听",
     "一键重连 + 排查卡 + 自检重试 3 轮 + 红字根因"),
    ("纯数字「123」被当支付入账", "标题含「微信支付」被学习规则放行，兜底金额为 0",
     "入口门、解析层、判断层三层纯数字防护"),
    ("弹窗选项列表不显示", "AppCompat 同时 setMessage 与 setItems，message 顶掉列表",
     "把「当前分类」写进标题"),
    ("监控列表不实时刷新", "targetSdk 34 下隐式广播收不到", "改 RECEIVER_EXPORTED；测试广播用显式组件"),
    ("截图识别不可用", "模拟器无 GMS，且缺少 OCR API", "先优雅降级，后按用户要求整体删除"),
    ("用户「在设置里不会弄」", "系统权限入口深、步骤多", "新增一键设置卡：① 直达权限页 ② 回来点自检"),
]
table = doc.add_table(rows=0, cols=3)
table.style = "Table Grid"
table.alignment = WD_TABLE_ALIGNMENT.CENTER
widths = [Cm(4.4), Cm(6.2), Cm(6.0)]
for i, row_text in enumerate(rows):
    cells = table.add_row().cells
    for j, text in enumerate(row_text):
        cell = cells[j]
        cell.width = widths[j]
        p = cell.paragraphs[0]
        p.paragraph_format.space_before = Pt(2)
        p.paragraph_format.space_after = Pt(2)
        p.paragraph_format.line_spacing = 1.15
        r = p.add_run(text)
        set_font(r, BODY_FONT, 9, bold=(i == 0))
        if i == 0:
            shade(cell, "E8F0F2")

heading(doc, "五、测试与交付")
body(doc,
     "每个版本都在 Pixel 4 / Android 14 模拟器上按 R1–R8 逐项实测：通知入账、纯数字拦截、"
     "规则页改类型 / 丢弃 / 删除、常驻开关、自检通过 / 关闭 / 重连、一键设置直达系统页。"
     "单元测试 PayNotifyParserTest 42 例、JudgeChainTest 12 例全部通过，构建均 BUILD SUCCESSFUL。"
     "当前交付 APK 为 v0.6.1（versionCode 19，7,323,039 字节），完整报告在 REPORT-v0.5.0-2026-11-11.md，"
     "代码按 feat / docs / deliver 分别提交到 git。")

heading(doc, "六、当前状态与后续")
body(doc,
     "v0.6.1 已完成并交付：截图识别移除、一键设置可用、通知自动记账与规则页功能正常。"
     "后续可做：首次启动未授权时增加引导、未授权时把「第 2 步」置灰、根据真机反馈继续优化自检提示与"
     "异常文案。")

doc.save(r"D:\apk2\神迹账开发日志汇总-2026-10-23至11-15.docx")
print("saved docx")