# 审记账 v0.5.0 测试版 — 交付汇报（2026-11-11 凌晨自动执行）

## 交付物
- **测试版 APK**：`D:\apk2\app-lyw.apk`（48.8MB，versionCode 8 / versionName 0.5.0，仅测试用、不公开发布；文件名按用户要求为 app-lyw-apk，应用内显示名仍为「审记账」）
- **Git 提交**：`791596d v0.5.0: 弹窗监控小窗(测试版) + 银行/平台快速识别规则 + 建行800/支付宝30/滴滴15/裸金额解析`
- 模拟器验证环境：emulator-5554 (Pixel 4, API 34) 已安装 v0.5.0 并全量实测

## ① 解析器银行/平台文案 + 单测 ✅
- `PayNotifyParser.kt` 新增银行卡来源组（建设银行|工商银行|农业银行|中国银行|交通银行|招商银行|邮储银行|邮政储蓄|建行|工行|农行|中行|交行|招行|银行|银行卡|信用卡，置于银联之前保证优先级），PAYMENT_MARKERS 增加 订单|转账|交易|行程|刷卡，extractMerchant 剥离银行名与「你有一笔|的信息|支付信息」前缀
- 15 个 SELF_TEST_CASES 全过（#12「建行你有一笔800元的订单」→800.0/银行卡/其他，#13「支付宝你有一笔30块钱的支付信息」→30.0，#14「支付30成功」→30.0，#15 滴滴行程¥15→交通）
- `PayNotifyParserTest.kt` 断言由 11 更新为 15，全量 47 项单测通过（gradle testDebugUnitTest BUILD SUCCESSFUL）

## ② 弹窗监控小窗（测试版专用）✅
- 新增 `util/MonitorLog.kt`：记录**所有**通知弹窗原文（进入服务入口即记录，先于支付门/判定），含时间戳/包名/原文/判定结果，本机 prefs 存储、绝不上传，上限 100 条
- 通知服务 4 处钩子：非支付门 DROP_GATE / 入账 KEEP / 丢弃 DISCARD / 未判定 ABSTAIN，全部写入 MonitorLog
- 底部新增第 5 个页签「监控」+ 可展开的监控面板：打开 app 自动展开（fresh launch 路径），列出每条通知的时间/包名/判定/原文（点按展开完整原文）
- 面板带隐私说明：「测试版功能，正式发布前将移除」（源码中 MonitorLog 及调用点均留有删除标记）

## ③ 规则界面优化（结合银行规则）✅（用户后要求移除银行区，已删）
- 规则页「银行 / 平台快速识别」区（内置识别说明 + 7 个银行快捷 chip）已按用户要求删除：`fragment_rules.xml` 银行区、`RulesFragment.kt` `bankPresets`/`buildBankChips` 全部移除；银行/平台文案识别仍由内置解析器完成（见 ①），无需规则页快捷入口
- 5 分钟去重已按用户要求删除：同一笔支付重复弹出、只要「对上了」（匹配成功）就每次都保留入账，不再去重丢弃；`NotificationLedgerService.kt` 去重窗口（recentKeys/DEDUP_*/isDuplicate/restore/persist/cap/md5Hex）及 MonitorLog/MonitorAdapter 中 V_DEDUP 全部移除

## ④ 构建 + 模拟器多轮弹窗实测 ✅
- v0.5.0（versionCode 8）assembleDebug + testDebugUnitTest 全绿；已安装到模拟器并完成权限授权（POST_NOTIFICATIONS + 通知监听）
- FakePay 5 场景实测结果（diag 判定日志）：
  | 场景 | 原文 | 判定 | 结果 |
  |---|---|---|---|
  | 建设银行 | 你有一笔800元的订单 | KEEP 银行卡 | 入账 800.0 → 其他 ✅ |
  | 微信支付 | 支付20元成功 | KEEP 微信 | 入账 20.0 → 其他 ✅ |
  | 支付宝 | 你有一笔30块钱的支付信息 | KEEP 支付宝 | 入账 30.0 → 其他 ✅ |
  | 滴滴出行 | 行程结束 车费15元 已支付 | KEEP 滴滴 | 入账 15.0 → 交通 ✅ |
  | 淘宝 | 你的快递已到达驿站 请取件 | DROP_GATE | 非支付跳过、不入账 ✅ |
- 重复建行通知 → 按用户要求「只有对上了就保留」，匹配成功每次都入账，无去重丢弃
- 监控面板自动展开、9 条记录（含非支付/丢弃全部原文）渲染正常，uidump 验证

## ⑤ ⑥ 交付与收尾 ✅
- 测试版 APK 已交付至 `D:\apk2\app-lyw.apk`（文件名按用户指定，原 shen-notifyledger-v0.5.0-test.apk 已重命名）
- 源码已提交 `791596d`；watcher 计划任务 schedule-21a85a01 已由 watcher 会话自行删除
- 本次未公开/未发布任何内容；监控功能在代码中标记为「测试版专用，正式发布前删除」

## 已知事项
- `SettingsActivity.kt:99` 有一处 versionCode 弃用告警（构建仅 warning，不影响）
- 监控小窗与 MonitorLog 为测试版专属，正式发布前需删除源码注释标记的调用点
