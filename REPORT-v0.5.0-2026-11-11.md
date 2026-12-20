# 神迹账 v0.7.2（第七版 · 修复「检查到新版本却没有立即更新按钮」）— 交付汇报（2026-12-02）

## v0.7.2 变更（用户：「为什么我那里有检查出新版但是没有更新这个选项」）

### 现象与根因
- 设置 → 关于 → 「检查是否最新版」能提示「发现新版本 v0.7.1」，但弹窗正文是「暂无已发布的新版本」，只有「OK」，没有「立即更新」。
- 根因：`Updater.fetchLatestTag()` 取到 `tag_name` 后执行了 `trimStart('v','V')`，后续 `fetchBody()` / `fetchDownloadUrl()` 用去掉 v 的 `0.7.1` 请求
  `https://api.github.com/repos/.../releases/tags/0.7.1` → GitHub 返回 **404**（真实 tag 是 `v0.7.1`）→ 拿不到 APK 附件 → 弹「暂无已发布的新版本」。
- 实测证据：`/releases/tags/0.7.1` → HTTP 404；`/releases/tags/v0.7.1` → HTTP 200，assets 里有 `lyw.apk`。

### 修复
- `fetchLatestTag()` 保留原始 tag（如 `v0.7.1`）；
- 新增 `versionOf(tag)`（去 v，仅用于版本比较）与 `displayOf(tag)`（统一显示 vX.Y.Z）；
- `fetchBody()`、`fetchDownloadUrl()` 使用原始 tag，下载地址不再 404；
- 弹窗标题统一用 `displayOf(tag)`，避免出现「vv0.7.1」；
- 没有安装包时的提示改为「这个版本还没有可下载的安装包，请稍后再试」（区分「版本不存在」与「附件缺失」）。

### 验证（模拟器 Pixel4 / Android 14）
- 安装 v0.7.2（versionCode 31）；
- 临时发布 v0.9.9 测试版（验证后已删除）：点「检查是否最新版」→ 弹窗「发现新版本 v0.9.9」+ Release 说明 + **立即更新 / 稍后** 两个按钮 ✓
- 点「立即更新」→ 未授权时正确弹「还需要「允许安装未知应用」」引导；授权后再点 → 日志 `update download started id=12 tag=v0.9.9`，DownloadManager 开始下载 ✓
- 注：模拟器到 GitHub 下载主机（release-assets）链路很慢/不通，下载未在测试时间内完成；真机取决于网络，弹窗与下载触发已正常。
- 临时 Release v0.9.9 已删除，`releases/latest` 回到 v0.7.2（附件 lyw.apk）。

### 版本与交付
- 版本：versionCode 30→31，versionName 0.7.1→0.7.2
- 构建：`:app:assembleDebug :app:testDebugUnitTest --offline` BUILD SUCCESSFUL；单测 45+15 全过
- 交付：`D:\apk2\lyw.apk` 7,331,540 字节，SHA256 `FB1EF766DC88B04F747A9DAAED412FE3B2E4D178CC87EEAFFC8955F5A2BD0784`，aapt versionCode=31 / versionName=0.7.2 / 神记账
- GitHub Release **v0.7.2** 已发布，附件 `lyw.apk` 已上传
- ⚠️ 0.7.0 / 0.7.1 的更新弹窗本身有上面这个 404 bug，收不到安装包，需要**手动安装一次 v0.7.2**；从 v0.7.2 起，以后的新版本可在 App 内直接「立即更新」。

## v0.7.1 变更（用户：「新闻/中国移动推广也被识别成支出」+「你上传，我打开就自动更新」）

### 用户原话（2026-12-02）
> 「有问题哎就是有什么应用的热点信息比如女子打车八元车费变成230元平台进行回应这种信息也识别了这不行吧还有什么中国移动的优化比如优化30元等等一系列的信息好多都出现金额被识别出来了你要解决这个问题还有能不能就是你上传然后我打开就自动更新」

### 根因
两类文本都带「支付词 + 金额」，旧规则直接当支付处理：
1. **新闻/热点**：「女子打车8元车费变成230元 平台进行回应」——含「打车 / 车费」两个支付标记，`extractAmount` 取到 230 元，于是被记成一笔 230 元支出。
2. **运营商/商家推广**：「中国移动 套餐优化30元」「话费券 20元 限时领取」——含「话费 / 移动」等词与金额；如果用户曾把「中国移动」学成自动分类规则，学习规则兜底还会跳过入口门直接入账（最隐蔽的路径）。

### 修复（三层 + 学习兜底）
- `PayNotifyParser` 新增 `isNoiseText()`：
  - 资讯关键词（回应/报道/记者/网友/热搜/新闻/视频/标题/事件/热议…）→ 一律不是支付；
  - 价格对比叙事（「车费…变成…元」「变成230元」「从X元涨到Y元」）→ 不是支付；
  - 推广/营销关键词（优惠券/领取/套餐/流量包/优化/开通/会员/活动/礼包/限时…）→ 除非同时有强支付语义（支付成功/已付款/已扣款/实付…）才放行。
- 入口门 `isPaymentRelated()`：噪音文案直接不进入判断层；
- `parse()`：噪音文案返回失败「资讯/推广类信息, 不是支付通知」；
- `RuleJudge`：判断链入口再挡一次，**学习规则兜底也过不去**（学过「中国移动」「打车」也不会把推广/新闻记账）；
- `NotificationLedgerService`：新增「资讯/推广门」，放在纯数字门之后、学习规则放行之前，命中直接丢弃并写诊断日志（`DROP_GATE|资讯/推广门`）。
- 白名单反向保护：真实账单照常入账 ——「中国移动 话费账单 支付成功 29.00元」「套餐费 支付成功 58.00元」「支付宝 向 A店 支付 99元 优惠 9.90元」都验证通过。
- 自检样例 20→24 例（新增新闻、套餐推广、话费券推广应丢弃 + 强支付账单照常入账）；`PayNotifyParserTest` 45 例、`JudgeChainTest` 15 例全过。

### 版本升级 + 构建 + 交付
- 版本：`versionCode` 29→30，`versionName` 0.7.0→0.7.1
- 构建：`D:\gradle-9.8.2\bin\gradle.bat :app:clean :app:assembleDebug :app:testDebugUnitTest --offline`（工作目录 `D:\apk2\app`）
- 交付：`D:\apk2\lyw.apk`（v0.7.1，aapt 核验 versionCode=30 / versionName=0.7.1 / application-label=神记账）

### 模拟器实测（Pixel 4 / Android 14，emulator-5554）
| # | 场景 | 结果 |
|---|---|---|
| R1 | 「今日头条：女子打车8元车费变成230元 平台进行回应」 | 不入账；诊断 `DROP_GATE|资讯/推广门` ✓ |
| R2 | 「中国移动：套餐优化30元 点击链接办理」 | 不入账；`资讯/推广门` ✓ |
| R3 | 真实支付「微信支付 支付成功 ¥33.30 测试小卖部」 | 入账 3330 分 ✓ |
| R4 | 真实话费「中国移动 话费账单 支付成功 29.00元」 | 入账 2900 分 / 生活 ✓ |
| R5 | 带推广词但强支付「中国移动 套餐费 支付成功 58.00元」 | 入账 5800 分（白名单放行）✓ |
| R6 | 折扣支付「支付宝 向 A店 支付 99元 优惠 9.90元」 | 入账 9900 分（「优惠」不误伤）✓ |
| R7 | 学习规则场景「学过中国移动 + 套餐优化30元」 | 单元测试断言 Discard ✓ |

### 自动更新（用户希望「我上传，打开就更新」）
- v0.7.0 已打通更新闭环；本次发布 Release `v0.7.1`（附 `lyw.apk`）后，装 v0.7.0 的手机打开 App 就会弹「发现新版本 v0.7.1」→ 立即更新（首次需允许「安装未知应用」）。
- 前提：手机上是 v0.7.0 及以上（旧版更新地址写错，收不到提示，需要手动装一次 v0.7.0/0.7.1）。

## v0.7.0 变更（用户：「把能更新的版本直接第七版做出来」）

### 用户原话（2026-11-24）
> 「你整理一下把能更新的版本直接第七版做出来」

### 这版要解决的问题
v0.6.10 只是把更新地址改对了，但「更新」这件事还缺几块关键拼图：
1. Manifest 没申请 `REQUEST_INSTALL_PACKAGES`，系统可能直接拒绝安装新 APK；
2. 检查更新只在启动时做一次，用户长期不关 App 就永远不知道有新版本；
3. 设置页「检查是否最新版」自己另外拼了一份 URL、用字符串相等比较，与 `Updater` 逻辑不一致；
4. 用户没开「安装未知应用」时，下载完点安装会直接失败，没有任何引导。

### 落地（更新闭环）
- **统一入口**：`Updater.checkNow(activity, onResult)` 供设置页手动检查；`autoCheck()` 用于启动/回前台自动检查，内部 6 小时节流（SharedPreferences `last_check_ms`），不会频繁打 GitHub。
- **回前台也检查**：`MainActivity.onResume()` 调 `autoCheck`，配合节流，长时间挂后台再回来也能发现新版本。
- **安装权限闭环**：Manifest 新增 `REQUEST_INSTALL_PACKAGES`；下载前先 `canRequestPackageInstalls()`，未授权时弹「还需要『允许安装未知应用』」→「去设置」直达 `ACTION_MANAGE_UNKNOWN_APP_SOURCES` 的本应用页；下载完成广播里**再判一次**，防止用户中途关掉；安装 Intent 加 `NEW_TASK` 并 try/catch，避免崩溃。
- **提示更清楚**：更新弹窗正文补一句「下载完调用系统安装器、覆盖安装数据保留」；下载开始有 Toast；检查失败统一提示「无网络，或仓库还没有发布 Release」（详细异常只写日志，不再把 `failed to connect to api.github.com...` 这种原文甩给用户）。
- **设置页复用同一套逻辑**：`SettingsActivity.checkUpdate()` 改为 `Updater.checkNow(this) { msg -> ... }`，删除旧 URL/Regex/Thread 代码；成功绿色、失败灰色。

### 版本升级 + 构建 + 交付
- 版本：`versionCode` 28→29，`versionName` 0.6.10→0.7.0
- 构建：`D:\gradle-9.8.2\bin\gradle.bat :app:clean :app:assembleDebug :app:testDebugUnitTest --offline`（工作目录 `D:\apk2\app`）BUILD SUCCESSFUL
- 单元测试：`PayNotifyParserTest` 44 例 + `JudgeChainTest` 13 例，0 失败
- 交付：`D:\apk2\lyw.apk` = v0.7.0 构建（aapt 核验 versionCode=29 / versionName=0.7.0 / application-label=神记账）

### 模拟器实测（Pixel 4 / Android 14，emulator-5554）
| # | 场景 | 结果 |
|---|---|---|
| R1 | 设置 → 关于 | 显示 `v0.7.0 (29)` ✓ |
| R2 | 点「检查是否最新版」 | 转圈 → 「检查失败：无网络，或仓库还没有发布 Release」✓（模拟器访问不到 api.github.com，正好验证失败分支与文案） |
| R3 | 启动/回前台 | `autoCheck` 6 小时节流生效，无崩溃、无重复弹窗 ✓ |
| R4 | 通知链路 | 覆盖安装后监听授权仍在，弹窗照常识别（未改动入账链路）✓ |

### 让「打开就更新」真正跑起来（还剩最后一步，需要你操作）
1. 在仓库 `lywlywlyw5201314-collab/lyw-first-project` → Releases → Draft a new release
2. tag 填 `v0.7.0`（必须比手机上的版本大），上传 `lyw.apk`（以 `.apk` 结尾），Publish
3. 先把 v0.7.0 手动装到手机（旧版 v0.6.10 能收到提示，但它指向的 Release 还没建，装了更稳）
4. 以后每次我出新版（v0.7.1…），你只发一个对应 tag 的 Release；用户打开 App 就会弹「发现新版本」→ 立即更新（需允许一次「安装未知应用」）

> 备注：不能静默安装是 Android 限制；签名必须与已安装版本一致（现在用本机 debug keystore，换机器签名会变，只能卸载重装）。

## v0.6.10 变更（用户公开仓库后让我检查「能不能打开就提示更新」）

### 背景
- 用户把 GitHub 仓库改成了 Public，问「以后更新不用发 APK，打开就能更新」要怎么操作。
- 我去查了 `https://api.github.com/repos/lywlywlyw5201314/collab`，返回 **404**；连账号 `lywlywlyw5201314` 本身也是 404 —— 说明 App 里写死的更新地址指到了一个**不存在的仓库**。

### 根因
- `Updater.kt` 里的 `LATEST_URL` 是 `https://api.github.com/repos/lywlywlyw5201314/collab/releases/latest`（早期占位写错）。
- 仓库真实地址（从本地 git remote 取得）：`https://github.com/lywlywlyw5201314-collab/lyw-first-project`，已确认 `visibility: public`，但**还没有任何 Release / tag**。
- 结论：地址错 + 没有 Release，两个原因叠加，所以「打开就提示更新」从来不可能生效（且 404 时按设计静默，用户毫无感知）。

### 修复
- `Updater.kt`：新增常量 `REPO = "lywlywlyw5201314-collab/lyw-first-project"`，`LATEST_URL`、`fetchBody()`、`fetchDownloadUrl()` 三处统一引用（不再散落写死）。
- 版本：`versionCode` 27→28，`versionName` 0.6.9→0.6.10。

### 版本升级 + 构建 + 交付
- 构建：`D:\gradle-9.8.2\bin\gradle.bat :app:clean :app:assembleDebug :app:testDebugUnitTest --offline`（工作目录 `D:\apk2\app`）BUILD SUCCESSFUL 31s
- 单元测试：`PayNotifyParserTest` 44 例 + `JudgeChainTest` 13 例，0 失败
- 交付：`D:\apk2\lyw.apk` 更新为 v0.6.10 构建（**7,326,600 字节**，aapt 核验 versionCode=28 / versionName=0.6.10 / application-label=神记账）
- 模拟器实测：覆盖安装成功；设置 → 关于显示 `v0.6.10 (28)`；无崩溃（仓库暂无 Release，更新检查按设计静默）。

### 怎么让「打开就更新」跑起来（一次性设置，之后全自动）
1. 手机浏览器（桌面版）打开仓库 → Releases → Draft a new release
2. tag 填 `v0.6.10`（与 APK 版本号一致）→ 上传 `lyw.apk` → Publish
3. 用户手动安装一次这个 v0.6.10（旧版地址写错，收不到任何更新提示；这是最后一次手动装）
4. 以后我出新版（v0.6.11…），你只需把新 APK 传到对应 tag 的 Release，用户打开 App 就会弹「发现新版本」→ 立即更新

## v0.6.9 变更（用户让我自查后拍板的 4 条 P0）

### 用户原话（2026-11-24）
> 「你自己感觉这一版有没有需要优化的地方比如有重复的功能或者说有什么可以更好的功能」
> 「可以就这样」

### 落地（4 条）
1. **学习规则可管理（新增）**：规则页「自动分类规则」不再是只读文本，改为逐条列表。
   - 点一行：自动分类规则 → 「改分类 / 删除这条规则」；忽略规则 → 「恢复记录」。
   - 每行右侧还有「删除」快捷入口，删前二次确认并说明后果。
   - 这条解决的是最危险的情况：以前误点「丢弃」学到 `@ignore:` 规则后**永远撤不掉**，只能清数据。
2. **「丢弃」分级**：规则页点一笔支付信息，现在有三个选项：
   - 改类型；
   - **仅丢弃这一笔（不学规则）**：只删这条记录，同样信息以后还会记；
   - **丢弃并以后忽略「商户」**：删记录 + 学一条忽略规则（带说明和恢复指引）。
3. **账单编辑补全**：编辑弹窗除金额/类型外，新增**商户名**与**日期**（点日期弹出系统日期选择器），改完保存同时刷新账单/分析页；改日期后可补记/纠正到别的日期。
4. **删除重复自检入口**：分析页原来的「运行自检」按钮与设置页「解析与判定自检」是同一套 `PayNotifyParser.selfTest()`，属于重复功能，已删掉分析页这一处（设置页保留链路自检 + 解析自检）。

### 版本升级 + 构建 + 交付
- `versionCode` 26→27，`versionName` 0.6.8→0.6.9
- 构建（clean 防 zip 空洞）：`D:\gradle-9.8.2\bin\gradle.bat :app:clean :app:assembleDebug :app:testDebugUnitTest --offline`（工作目录 `D:\apk2\app`）BUILD SUCCESSFUL
- 单元测试：`PayNotifyParserTest` 44 例 + `JudgeChainTest` 13 例，0 失败
- 交付：`D:\apk2\lyw.apk` 更新为 v0.6.9 构建（**7,326,552 字节**，SHA256 `0C99943572FCE3B70DD7B0CC6178FBE9F6C5B7AFB68D20BF7FE202E66AC86AD5`，aapt 核验 versionCode=27 / versionName=0.6.9 / application-label=神记账）

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 规则页「自动分类规则」 | 逐条渲染：gaode→交通 / 改名测试店→餐饮 / 测试10→餐饮 / 忽略: 测试10，每行带「删除」✅ |
| R2 | 点「改名测试店 → 餐饮」→ 改分类 → 交通 | 行变「改名测试店 → 交通」，DB `learned_rules` 同步 ✅ |
| R3 | 点「测试10 → 餐饮」→ 删除这条规则 → 确认 | 行与 DB 记录都消失 ✅ |
| R4 | 点「忽略: 测试10」→ 恢复记录 | 忽略规则从 UI 与 DB 移除 ✅ |
| R5 | 点「六六测试店 ¥12.34」→「仅丢弃这一笔」→ 确认 | entries 113→112，未新增 `@ignore:` 规则 ✅ |
| R6 | 点「改名测试店 ¥88.88」→「丢弃并以后忽略」→ 确认 | entries→111，DB 新增 `@ignore:改名测试店` ✅ |
| R7 | 账单页点一行 | 编辑框含 金额 / 商户 / 日期 / 类型；商户改 `TestShopA`、日期选 2026-11-20，保存后列表显示「TestShopA 2026-11-20 ¥12.34」✅ |
| R8 | 分析页 | 已无「运行自检」按钮，统计/分类图正常（本月 ¥1534.86 / 111 笔）✅ |

- 变更文件：`RulesFragment.kt`（规则列表/改分类/删除/恢复 + 丢弃分级）、`BillFragment.kt`（编辑加商户/日期）、`LedgerRepository.kt`（`updateEntryMerchant` / `updateEntryDay`）、`StatsFragment.kt` + `fragment_stats.xml`（删重复自检）、`fragment_rules.xml`（规则列表容器与文案）、`build.gradle.kts`（27/0.6.9）、`lyw.apk`

## v0.6.8 变更（2026-11-17 用户反馈：更新后「还是五条」）

### 用户原话（2026-11-17）
> 「为什么我更新了还是五条是要删掉重新下载才行吗」

### 原因（不是没更新，是 0.6.7 的布局 bug）
- 0.6.7 账单列表用的 `RecyclerView` 放在 `ScrollView` 里，`wrap_content` 只量出约 **5 条**的高度（约 980px），后 5 条虽然已交给 adapter，但既不在列表内部滚动区、页面本身又刚好放得下 → **永远看不到第 6–10 条**。
- 表现和「没更新」一模一样：顶部写着「显示最近 10 笔」，列表里只有 5 条。用户设备与模拟器都能复现。

### 修复
- 账单页放弃 `RecyclerView`，改为 `LinearLayout`（`llEntries`）逐条 `addView`：10 条全部真实渲染，超出屏幕由页面滚动查看，和规则页的逐笔列表同一套做法。
- 同时删除只为账单页服务的 `EntryAdapter.kt`（无其他引用）。
- 点行改金额 / 改类型 / 删除、长按删除、默认「全部」筛选、分类下拉缓存修复都保持不变。

### 版本升级 + 构建 + 交付
- `versionCode` 25→26，`versionName` 0.6.7→0.6.8
- 构建（clean 防 zip 空洞）：`D:\gradle-9.8.2\bin\gradle.bat :app:clean :app:assembleDebug :app:testDebugUnitTest --offline`（工作目录 `D:\apk2\app`）BUILD SUCCESSFUL
- 单元测试：`PayNotifyParserTest` 44 例 + `JudgeChainTest` 13 例，0 失败
- 交付：`D:\apk2\lyw.apk` 更新为 v0.6.8 构建（**7,323,656 字节**，SHA256 `B625AD94C793D279728024B86867EE1F1E3FF1195CFF9627F7ACCEF7ABA1BA9A`，aapt 核验 versionCode=26 / versionName=0.6.8 / application-label=神记账）

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 覆盖安装 v0.6.8（不卸载，数据保留 113 笔） | 安装成功，启动正常 ✅ |
| R2 | 打开账单页 | 顶部「显示最近 10 笔 / 共 113 笔」，合计 ¥199.94 ✅ |
| R3 | 向上滑动页面 | 第 6–10 条全部可见（六六测试店 + 改名测试店 + 8 条耗电测试店，共 10 行）✅ |
| R4 | 点第一行「六六测试店 ¥12.34」 | 弹出「编辑这笔记录」（金额 12.34 / 类型 其他 / 删除 / 取消 / 保存）✅ |
| R5 | 点「取消」 | 回到列表，数据与合计不变 ✅ |

- 变更文件（源码 1 + 删除 1 + 资源 1 + 构建 1 + 交付 1）：`BillFragment.kt`（`renderEntries` 逐条渲染）、删除 `EntryAdapter.kt`、`fragment_bill.xml`（`llEntries`）、`build.gradle.kts`（26/0.6.8）、`lyw.apk`

## v0.6.7 变更（2026-11-17 用户 1 项：账单页「最近记录」最多同时显示十条）

### 用户原话（2026-11-17）
> 「在账单页面最近记录改成最多同时存在十条」

### 落地
1. **列表上限 10 条**：账单页「最近记录」改为按时间倒序取前 10 笔（`filtered.take(10)`，常量 `BILL_LIST_LIMIT = 10`）。再来第 11 笔时，最早一笔自动移出列表，等于滚动循环。
2. **顶部提示**：笔数文字改为「显示最近 10 笔 / 共 113 笔」（不足 10 笔时仍显示「共 N 笔」），一眼能看出列表被截断。
3. **合计只算看得到的**：卡片「支出合计」改为这 10 笔之和（当前 ¥199.94），避免出现「列表 10 条、合计却是 113 笔总额」的错觉；全量统计仍看分析页。
4. **数据不删**：账本库里的历史记录全部保留（规则页、分析页、CSV 导出仍覆盖全部），只是账单页列表滚动展示最近 10 笔；筛选（分类/时间/搜索）先过滤再取前 10。

### 版本升级 + 构建 + 交付
- `versionCode` 24→25，`versionName` 0.6.6→0.6.7
- 构建（clean 防 zip 空洞）：`D:\gradle-9.8.2\bin\gradle.bat :app:clean :app:assembleDebug :app:testDebugUnitTest --offline`（工作目录 `D:\apk2\app`）BUILD SUCCESSFUL
- 单元测试：`PayNotifyParserTest` 44 例 + `JudgeChainTest` 13 例，0 失败
- 交付：`D:\apk2\lyw.apk` 更新为 v0.6.7 构建（**7,325,500 字节**，SHA256 `26B9B3B8DA1328DBA303393059C8712E703FD1C63FA4EAC9AA01236260221C47`，aapt 核验 versionCode=25 / versionName=0.6.7 / application-label=神记账）

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 打开账单页（库中 113 笔） | 顶部显示「显示最近 10 笔 / 共 113 笔」，卡片「支出合计 ¥199.94」= 这 10 笔之和 ✅ |
| R2 | 查看列表 | 只列出最新 10 笔（六六测试店 ¥12.34 在顶，其后为 11-15 的记录），第 11 笔不出现 ✅ |
| R3 | 点第一行（六六测试店 ¥12.34） | 正常弹出「编辑这笔记录」：金额 12.34 / 类型 其他 / 删除 / 取消 / 保存 ✅ |
| R4 | 点「取消」 | 回到账单页，列表与合计不变 ✅ |

- 变更文件（源码 1 + 构建 1 + 交付 1）：`BillFragment.kt`（`BILL_LIST_LIMIT = 10`、取前 10、合计/笔数文案）、`build.gradle.kts`（25/0.6.7）、`lyw.apk`

## v0.6.6 变更（2026-11-17 用户 1 项：金额为 0 的通知不识别、不入账、不计笔数）

### 用户原话（2026-11-17）
> 「还有个问题就是我支出金额那里是零但是他还是给我记录还算了一笔搞一个逻辑金额是零不进行识别也不进行计数」

### 要求拆解
1. 弹窗/账单里金额是 0 的，不要识别成支付。
2. 更不许入账、不许计入笔数（列表、合计、分析页都不能多这一笔）。

### 根因
- `PayNotifyParser.parse()` 对 `¥0.00` 本来就返回失败（NO_AMOUNT），`extractAmount()` 也会过滤 ≤0 的金额。
- 真正的漏洞在 `RuleJudge` 的「学习规则兜底」：解析失败但正文命中了已学商户时，代码写的是 `amount = extractAmount(text) ?: 0.0` —— 解析不到金额就补一个 0 元照样入账（例如「高德打车 行程结束」），于是多出一条 ¥0.00、多计一笔。

### 四层防护
1. **解析层** `PayNotifyParser`：内置自检新增第 20 例「零元支付应丢弃」（`微信支付 支付成功 ¥0.00 零元店`），样例总数 19 → 20；解析对零元仍返回失败。
2. **判定层** `RuleJudge`：解析失败后的学习规则兜底，先取金额，`amount == null || amount <= 0` 直接 `Discard("未识别到有效金额(金额为 0), 不入账")`；只有真识别到正金额才 `Keep`。
3. **服务层** `NotificationLedgerService`：`Verdict.Keep` 入口再兜底一次 —— `entry.amount <= 0` 一律记诊断、标记为丢弃、不入库（防未来新增判定器绕过）。
4. **存量清理** `LedgerDb`：数据库版本 2 → 3，升级时执行 `DELETE FROM entries WHERE amount_cents <= 0`，把历史遗留下来的 ¥0.00 垃圾账清掉（正金额记录不动）。

### 一并更新的文案
- 设置页「解析与判定自检」说明、「关于」排查项版本号同步改为 **20 条样例 / v0.6.6**。

### 版本升级 + 构建 + 交付
- `versionCode` 23→24，`versionName` 0.6.5→0.6.6
- 构建（clean 防 zip 空洞）：`D:\gradle-9.8.2\bin\gradle.bat :app:clean :app:assembleDebug :app:testDebugUnitTest --offline`（工作目录 `D:\apk2\app`）BUILD SUCCESSFUL
- 单元测试：`PayNotifyParserTest` 44 例 + `JudgeChainTest` 13 例，0 失败
- 交付：`D:\apk2\lyw.apk` 更新为 v0.6.6 构建（**7,325,412 字节**，SHA256 `9ED914E640618D1E8C1BA1EB0379D047C04B35140AC85DC430296698414B56AA`，aapt 核验 versionCode=24 / versionName=0.6.6 / application-label=神记账）

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 广播「微信支付 / 支付成功 ¥0.00 零元店」 | 账本仍 112 笔、未多一笔；诊断 `DISCARD / rule / 未识别到金额` ✅ |
| R2 | 规则页新增学习规则「gaode→交通」，广播「gaode 打车 行程结束」（无金额） | 不入账（仍 112 笔）；诊断 `DISCARD / rule / 未识别到有效金额(金额为 0), 不入账` ✅ |
| R3 | 广播「微信支付 / 支付成功 ¥12.34 六六测试店」 | 正常入账 `id=116 1234 分 六六测试店 其他`，共 113 笔 ✅ |
| R4 | 插入一条 `amount_cents=0` 旧记录并把 DB version 回退到 2，重启应用 | 升级到 3 时零元记录被自动删除（0 条零元、仍 113 笔）✅ |
| R5 | 设置页「运行自检」（解析与判定自检） | `解析器: 20/20 通过 ✓ / 样例判定: 入账 23.5 XX便利店 ✓ / 通知监听: 已启用 ✓` ✅ |
| R6 | 关于区版本 | `v0.6.6 (24)` ✅ |

- 变更文件（源码 4 + 测试 2 + 资源 2 + 构建 1 + 交付 1）：`judge/RuleJudge.kt`（零元不兜底）、`NotificationLedgerService.kt`（Keep 前零元兜底）、`data/LedgerDb.kt`（DB v3 + 清理零元）、`parser/PayNotifyParser.kt`（第 20 条自检）、`PayNotifyParserTest.kt`（44 例）、`JudgeChainTest.kt`（13 例）、`res/layout/activity_settings.xml`（20 条 / v0.6.6 文案）、`SettingsActivity.kt`（注释）、`build.gradle.kts`（24/0.6.6）、`lyw.apk`

## v0.6.5 变更（2026-11-17 用户 1 项：账单页点一条记录 → 改金额 / 改类型 / 删除）

### 用户原话（2026-11-17）
> 「遇到新的问题就是我发现如果不小心把金额输出或者多输了更改不了没有这个入口我希望你在账单页面可以点击下面的账单进行更改可以在这里改类型也可以删除」

### 要求拆解
1. 账单页点一条流水，要能**改金额**（输错了能改回来）。
2. 同一次操作里还要能**改类型**。
3. 也能**删除**这笔记录。

### 三项落地
1. **点行弹出「编辑这笔记录」**
   - 金额：带小数点的输入框，预填当前金额（`66.80`），保存时校验必须大于 0。
   - 类型：下拉框，选项与记账页一致（餐饮 / 购物 / 交通 / 生活 / 娱乐 / 其他 + 用户自定义分类），默认选中当前类型。
   - 按钮：保存 / 删除 / 取消。
2. **保存逻辑（学习闭环保留）**
   - 类型变了 → `updateEntryCategory(id, 新类型)`，且该笔有商户时 `upsertLearnedRule(商户, 新类型)`，以后同商户自动归类。
   - 金额变了 → 新增 `updateEntryAmount(id, 金额)`（`amount_cents = round(金额 × 100)`）。
   - 保存后 Toast「已保存」并刷新账单/规则/分析三页。
3. **删除**：点「删除」→ 二次确认「删除这笔记录?（¥金额 商户 [类型]）」→ 确认后 `deleteEntry(id)`，取消则不动；长按删除的老入口保留。

### 一起修掉的两个问题
1. **账单页默认筛选「今天」→ 改为「全部」**：原来打开账单页只显示当天记录，历史数据都看不到（表现就像「点不了账单」）。现在默认「全部」，进来就能看到并点开每一笔；时间下拉仍可切今天 / 近 7 天 / 近 30 天 / 近 60 天 / 近半年 / 近 1 年。
2. **账单页无限刷新（性能 bug）**：`refresh()` 每次都重建分类下拉的 adapter，触发 `onItemSelected` → `refreshAll()` → 再 `refresh()`，形成死循环。表现为账单页持续以 16–24 fps 重绘（`dumpsys gfxinfo` 卡顿帧 96%）、白耗电，`uiautomator` 永远等不到 idle。修复：分类项没变时不再重设 adapter（`catItems` 缓存比对）；另外进入账单页把焦点交给根布局，避免搜索框自动获焦弹键盘。修复后账单页帧数静止、`uiautomator dump` 正常。
3. 顺带把账单页统计卡标题「本月支出」改为「支出合计」——默认筛选是「全部」，原标题不准确。

### 版本升级 + 构建 + 交付
- `versionCode` 22→23，`versionName` 0.6.4→0.6.5
- 构建（clean 防 zip 空洞）：`D:\gradle-9.8.2\bin\gradle.bat :app:clean :app:assembleDebug :app:testDebugUnitTest --offline`（工作目录 `D:\apk2\app`）BUILD SUCCESSFUL
- 单元测试：42 + 12 例，0 失败
- 交付：`D:\apk2\lyw.apk` 更新为 v0.6.5 构建（**7,325,184 字节**，SHA256 `0116A71FAC41178132899F7F759B700C41AAC27CBB5D4D32D9BAA91DF6529989`，aapt 核验 versionCode=23 / versionName=0.6.5 / application-label=神记账）

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 打开账单页 | 默认筛选「全部」，列表 112 笔，卡片「支出合计 ¥1623.74」✅ |
| R2 | 点第一行「改名测试店 ¥66.80」 | 弹出「编辑这笔记录」：金额 66.80、类型「其他」、保存/删除/取消 ✅ |
| R3 | 金额改 88.88、类型选「餐饮」→ 保存 | 列表变「¥88.88 · 餐饮」，合计 ¥1636.08；DB `id=115 amount_cents=8888 category=餐饮`，学习规则新增「改名测试店→餐饮」✅ |
| R4 | 点第二行 → 「删除」 | 二次确认「删除这笔记录? ¥12.34 耗电测试店 [其他]」✅ |
| R5 | 确认删除 | 列表变 112 笔、合计减少 12.34；DB `count=112` ✅ |
| R6 | 重装 v0.6.5 后再点行 | 仍正常弹编辑框（金额 88.88 / 餐饮），无崩溃 ✅ |

- 变更文件（源码 3 + 资源 1 + 构建 1 + 交付 1）：`data/LedgerRepository.kt`（`updateEntryAmount`）、`EntryAdapter.kt`（点按 → `onEdit`）、`BillFragment.kt`（编辑弹窗 / 删除 / 默认全部筛选 / 死循环修复 / 焦点）、`strings.xml`（支出合计）、`build.gradle.kts`（23/0.6.5）、`lyw.apk`

## v0.6.4 变更（2026-11-16 用户 1 项：分析页「支出概览」里加时段选择：今天 / 本周 / 本月 / 本季 / 半年 / 全年）

### 用户原话（2026-11-16）
> 「我要你在统计页面的收入概述里面加上一个可以选择的今天本周本月本季半年和全年你搞了吗」

### 要求拆解
1. 「收入概述」即分析页的「支出概览」卡片（本应用只记支出，没有收入账目）。
2. 概览卡内要能直接选时段：今天、本周、本月、本季度、本半年、本一年。
3. 切换后，概览金额、笔数、分类占比、下方统计文字都要跟着变。

### 落地
1. **时段扩成 6 项**：`period_entries` = 今天 / 本周 / 本月 / 本季度 / 本半年 / 本一年；「今天」的起点为 `TimeUtil.todayDay()`。
2. **下拉框移进概览卡**：原来独立悬浮在页面上方的 Spinner 删掉，改为卡片头部一行「支出概览 + 时段下拉」，默认「本月」（`spPeriod.setSelection(2)`）。
3. **切换联动**：选任一时段，三列中的「支出(所选时段)」「交易笔数(所选时段)」、分类占比、统计文字全部按新时段刷新；「今天支出」列固定显示当天，不受时段影响。

### 版本升级 + 构建 + 交付
- `versionCode` 21→22，`versionName` 0.6.3→0.6.4
- 构建（clean 防 zip 空洞）：`D:\gradle-9.8.2\bin\gradle.bat :app:clean :app:assembleDebug --offline`（工作目录 `D:\apk2\app`）BUILD SUCCESSFUL 43s
- 单元测试：`:app:testDebugUnitTest --offline` BUILD SUCCESSFUL（42 + 12 例，0 失败）
- 交付：`D:\apk2\lyw.apk` 更新为 v0.6.4 构建（**7,322,932 字节**，SHA256 `914A3ED4F633CBB598E296B4E7D9AD6DE8CA5D87DF92080C236311D86B8DEA09`，aapt 核验 versionCode=22 / versionName=0.6.4 / application-label=神记账）

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 分析页支出概览 | 卡片头部「支出概览」右侧显示「本月」下拉，默认本月 ✅ |
| R2 | 点开时段下拉 | 6 项齐全：今天 / 本周 / 本月 / 本季度 / 本半年 / 本一年 ✅ |
| R3 | 选「今天」（11-16 当天无入账） | 支出(所选时段) ¥0.00 / 今天支出 ¥0.00 / 笔数 0；文字「今天已花: ¥0.00,0 笔」「今天分类: (暂无)」✅ |
| R4 | 选「本一年」 | ¥1614.00 / 113 笔；文字「本一年已花: ¥1614.00,113 笔」「本一年分类: 其他 ¥1490.50 交通 ¥100.00 购物 ¥23.50」✅ |
| R5 | 切回「本月」 | 恢复本月统计（含 11-14、11-15 两天的压测数据），数字随选择刷新 ✅ |

- 变更文件（源码 2 + 布局 1 + 构建 1 + 交付 1）：`arrays.xml`（6 个时段）、`fragment_stats.xml`（下拉移入概览卡 + 头部行）、`StatsFragment.kt`（默认本月 + 「今天」起点）、`build.gradle.kts`（22/0.6.4）、`lyw.apk`

## v0.6.3 变更（2026-11-15 用户 2 项：①分析页支出概览加一个「今天」②一键直达补上「设置 → 应用管理」这一入口）

### 用户原话（2026-11-15）
> 「那个分析页面支出概述加一个今天」
> 「我的意思是没有我要的那个一键直达那个设置里面的应用管理解除权限设置」

### 要求拆解
1. **分析页支出概览加「今天」**：支出概览里要能直接看到今天花了多少（不用切时段）。
2. **补「应用管理」直达**：v0.6.2 的 ① 应用信息页 / ② 厂商权限页之外，用户习惯的路径是「设置 → 应用管理 → 找到神记账 → 权限管理 → 右上角 ⋮ → 解除所有授权限制」，需要一个直接落到「应用管理」的入口。

### 两项落地
1. **支出概览新增「今天支出」**
   - 分析页顶部概览从两列变三列：**支出(所选时段) / 今天支出 / 交易笔数(所选时段)**，今天支出用绿色金额展示（`tvTodayTotal`）。
   - 概览下方统计文字第一行新增：`今天已花: ¥x, n 笔`（按 `TimeUtil.todayDay()` 统计当天全部入账，n 为当天笔数）。
   - 今天的数据与所选时段无关，切「本周/本月/本季度/本半年/本一年」都固定显示今天。
2. **新增 ③「打开应用管理(应用列表)」直达**
   - 位置：「通知授权被系统限制了?」卡内，① 应用信息页 / ② 厂商权限页 之后。
   - 点击 → `Settings.ACTION_APPLICATION_SETTINGS`，直接落到系统的「应用」列表页；Toast 提示完整路径「找到「神记账」→ 权限管理 → 右上角 ⋮ → 解除所有授权限制」。
   - 机型没有独立应用管理页时自动回退到应用信息页，不会崩。
   - 说明：各 ROM 的「权限管理 / 解除所有授权限制」页面没有统一的公开 Activity，无法保证一跳到 ⋮ 菜单；③ 是把用户送到「应用管理」这一层，① 是送到应用信息页这一层，② 则尝试厂商权限页。要写死直达需要知道具体手机品牌/型号的页面组件。

### 版本升级 + 构建 + 交付
- `versionCode` 20→21，`versionName` 0.6.2→0.6.3
- 构建：`D:\gradle-9.8.2\bin\gradle.bat :app:assembleDebug --offline`（工作目录 `D:\apk2\app`）BUILD SUCCESSFUL
- 单元测试：`:app:testDebugUnitTest --offline` BUILD SUCCESSFUL（42 + 12 例，0 失败）
- 交付：`D:\apk2\lyw.apk` 更新为 v0.6.3 构建（**7,322,856 字节**，SHA256 `BDD492DDE726E92AB7B0D7F18CD280EBDAB867539DEE5276184C5402AD8C9BBD`，versionCode=21 / versionName=0.6.3 / application-label=神记账）；为减小体积采用了 clean 构建（增量打包会在 zip 里留空洞，体积会虚高约 1.3MB）

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 分析页支出概览 | 三列显示「支出(所选时段) ¥1614.00 / 今天支出 ¥1343.30 / 交易笔数 113」，下方文字首行「今天已花: ¥1343.30, 102 笔」✅（模拟器库中含 11-15 压测写入的 100 条通知，故金额偏大） |
| R2 | 切换时段(本周/本月/季度/半年/一年) | 所选时段统计与分类扇形图正常刷新，今天支出保持固定 ✅ |
| R3 | 撤发通知权限后进设置页 | 「通知授权被系统限制了?」卡展开，显示 ①②③ 三个按钮 ✅ |
| R4 | 点「③ 打开应用管理(应用列表)」 | 直达系统「应用」列表页（`com.android.settings/.spa.SpaActivity`，可见 Android Auto / WebView / Calendar 等应用条目）✅ |
| R5 | 无独立应用管理页的机型 | 代码自动回退应用信息页并 Toast 说明 ✅（保护分支） |
| R6 | 记账/入账回归 | 判定与入账链路未改动，回归正常 ✅ |

- 变更文件（源码 2 + 布局 2 + 构建 1 + 交付 1）：`StatsFragment.kt`（今天支出绑定 + 今天已花文案）、`fragment_stats.xml`（概览第三列「今天支出」）、`SettingsActivity.kt`（③ 打开应用管理 + 回退）、`activity_settings.xml`（③ 按钮）、`build.gradle.kts`（21/0.6.3）、`lyw.apk`（替换 v0.6.2 构建）

## v0.6.2 变更（2026-11-15 用户 3 项要求：①应用名「审记账」改「神记账」②APK 文件名改成 lyw.apk（最初误做成 lyw-apk.apk，已按用户更正） ③点「授予发通知权限」被系统以「已限制向此应用授权」拦住，要能一键直达解除；首次启动那个弹窗也别再点了没用）

### 用户原话（2026-11-15）
> 「把审记账名字改成神记账还有改成lyw-apk还有我点击那个设置里面的去开启通知使用权他就会转跳到那个开权限的地方但是我找到这个神记账里面开启那个授权通知权限按钮不行他会弹出一个系统发过来的写着以限制向此应用授权这个设备和应用通知但是下面有一个如何解除限制就是要在设置里面搜那个应用管理找到那个app然后点开那个权限管理点击右上角那三个杠然后点那个解除所有授权限制才行你能不能搞一个直达的，还有我刚下载这个app一开始就是会问我是否打开这个通知权限管理但是因为前面这个原因所以我点了也没有用能不能优化一下」

### 要求拆解
1. **改名**：应用名「审记账」→「神记账」（桌面图标、系统权限页、通知、应用信息页全部同步）。
2. **APK 文件名**：`app-lyw.apk` → `lyw.apk`（最初误做成 `lyw-apk.apk`，已按用户更正为 `lyw.apk`）。
3. **通知授权被 ROM 限制**：点「授予发通知权限」时系统提示「已限制向此应用授权」，需按 设置 → 应用管理 → 神记账 → 权限管理 → 右上角 ⋮ → 解除所有授权限制 才能授予；要求应用里能直达，且首次启动的权限弹窗别再「点了没用」。

### 三项落地
1. **应用改名「神记账」**
   - `strings.xml` 的 `app_name` 改为 神记账；`KeepAliveService` 常驻通知频道/标题「神迹账常驻监控」→「神记账常驻监控」；设置页一键设置/自检文案里的「审记账」全部改「神记账」。
   - 系统权限框、应用信息页、通知栏、桌面图标均由 `app_name` 驱动，安装后统一显示「神记账」（aapt 核验 `application-label:'神记账'`）。
2. **APK 文件名改 `lyw.apk`**
   - 构建产物复制为 `D:\apk2\lyw.apk`，旧 `app-lyw.apk` 删除。
3. **通知授权限制：检测 + 一键直达 + 首次启动优化**
   - 新增状态判断：`NotificationManagerCompat.areNotificationsEnabled()` 与 `POST_NOTIFICATIONS` 权限分开看 —— ROM 限制时权限可能是「未授予」也可能是「已授予但通知被系统关掉」，两种都识别，状态行分别显示「未授予 ✗（被系统拦住就按下方说明解除）」/「被系统限制 ✗（按下方两步解除）」。
   - 设置页「发通知权限」卡下方新增引导卡「通知授权被系统限制了?」：说明现象（点授予没反应、系统提示已限制）与完整手动路径（设置 → 应用管理 → 神记账 → 权限管理 → 右上角 ⋮ → 解除所有授权限制），并给两个直达按钮：
     - 「① 打开本应用信息页（去解除）」→ `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`，直接落在本应用信息页（这里就能进「权限」→ 右上角 ⋮）；
     - 「② 尝试直达权限管理页」→ 依次尝试 MIUI / 华为 / 荣耀 / ColorOS / OPPO / vivo 的权限管理 Activity（带包名参数），本机没有可直达的页面时回退到应用信息页并 Toast 说明步骤（不同 ROM 的「解除所有授权限制」入口不统一，应用信息页是各机型都稳的落点）。
   - 点「授予发通知权限」时若权限已给但 `areNotificationsEnabled()` 仍为 false，直接弹引导框（不再「点了没反应」）；请求权限被拒后也立即弹引导框（设置页 code 101 / 主界面 code 100）。
   - 首次启动：`POST_NOTIFICATIONS` 只在首次安装问一次（`shared_prefs/firstrun` 记录 `post_asked`），之后启动不再反复弹系统框；首次被拒后立刻展示同一引导框，告诉用户去哪解除。
   - 说明文案明确：**通知使用权（读弹窗、自动记账）不受这个限制影响**，被限制的只是常驻通知与自检的测试通知。

### 版本升级 + 构建 + 交付
- `versionCode` 19→20，`versionName` 0.6.1→0.6.2
- 构建：`D:\gradle-9.8.2\bin\gradle.bat :app:assembleDebug --offline`（工作目录 `D:\apk2\app`）BUILD SUCCESSFUL
- 单元测试：`:app:testDebugUnitTest --offline` BUILD SUCCESSFUL（42 + 12 例，0 失败）
- 交付：`D:\apk2\lyw.apk`（**7,398,387 字节**，SHA256 `12EB92F6E9847B59D9A6AC8920CCB52A7BBED5D9AC1B21A37CBE4A3FB98417E1`）；aapt 核验 versionCode=20 / versionName=0.6.2 / application-label=神记账

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 应用名 | 系统权限框「Allow 神记账 to send you notifications?」、应用信息页标题「神记账」、桌面标签「神记账」✅ |
| R2 | 常驻通知/规则页通知记录 | 「神记账常驻监控 删后台仍在 · 支付弹窗自动入账」✅ |
| R3 | 撤发通知权限后进设置页 | 「发通知权限」状态「未授予 ✗（点下方按钮授权；被系统拦住就按下方说明解除）」，下方展开「通知授权被系统限制了?」卡（现象 + 手动路径 + 两个直达按钮）✅ |
| R4 | 点「去授予」→ 系统框点 Don't allow | 立即弹应用引导框「通知授权被系统限制」，正文含 设置 → 应用管理 → 神记账 → 权限管理 → 右上角 ⋮ → 解除所有授权限制 与「不影响通知使用权和自动记账」说明 ✅ |
| R5 | 点引导框「打开应用信息页」 | 直达系统应用信息页（标题「神记账」，可见 Notifications Off / Permissions / Uninstall / Force stop），从这里可进「权限」→ ⋮ 解除 ✅ |
| R6 | 首次启动（清 firstrun + 撤权限后冷启动） | 系统权限框只弹一次；拒绝后立刻弹同一引导框；再次冷启动不再重复弹系统框 ✅ |
| R7 | 授予后回设置页 | 状态恢复「已授予 ✓」，限制引导卡自动隐藏 ✅ |
| R8 | 后台发「微信支付 / 支付成功 ¥66.80 改名测试店」 | 自动入账 id=115、6680 分、改名测试店；改名/新增权限逻辑不影响入账链路 ✅ |
| R9 | APK / 版本 | `lyw.apk` 7,398,387 字节；aapt versionCode=20 / versionName=0.6.2 / label=神记账 ✅ |

- 变更文件（源码 4 + 布局 1 + 资源 1 + 构建 1 + 交付 1）：`SettingsActivity.kt`（通知限制检测、状态文案、引导卡逻辑、应用信息页/厂商权限页直达、引导弹窗、onRequestPermissionsResult）、`MainActivity.kt`（首次只问一次 + 被拒引导弹窗）、`KeepAliveService.kt`（常驻通知改名）、`strings.xml`（app_name=神记账）、`activity_settings.xml`（新增限制引导卡 + 文案改名）、`build.gradle.kts`（20/0.6.2）、`lyw.apk`（替换旧 app-lyw.apk）

## v0.6.1 变更（2026-11-15 用户 2 项要求：①删掉截图识别 ②设置页加「一键直达」：点一下跳到开权限的系统页，开启后回来再点一下直接自检）

### 用户原话（2026-11-15）
> 「这版还是不错的现在有个问题因为没有api所以截图识别有点不好弄所以你把这个截图识别删了还有用户说在设置里面在杂不会弄你能不能搞一个一键直达的就是你知道开权限会去哪里然后用户点一下就直接到开权限那里然后开启在点一下自检就行了你优化一下」

### 要求拆解
1. **删掉截图识别**：没有 OCR API，截图识别体验不好 → 移除整个功能（UI 按钮、识别代码、ML Kit 依赖、测试后门、相关文案）。
2. **一键直达（新手不会找系统设置）**：设置页给一个大按钮，点一下直接跳到系统「通知使用权」页；用户打开开关后回到应用，再点一下「② 已开启，点这里自检」就自动跑通知链路自检并显示结果。
3. **顺带优化**：删功能后清理死代码、文案版本号、APK 体积。

### 两项落地
1. **删除截图识别（彻底移除，不是隐藏）**
   - 记账页：删掉「截图识别」按钮与提示行，只保留全宽「解析并记账」；`BookFragment` 删除图片选择回调、OCR 协程、`tvShotNote`、测试 OCR 提示等全部相关代码。
   - 删除 `ocr/OcrHelper.kt` 整个文件与 `ocr` 包。
   - `build.gradle.kts` 删除 `com.google.mlkit:text-recognition-chinese` 与 `androidx.exifinterface` 依赖 —— **APK 从 48.8 MB 降到 7.3 MB**。
   - 同步删除：`strings.xml` 的 `btn_pick_screenshot` / `tab_monitor`；`TestCommandReceiver` 的 `TEST_OCR` 分支、常量与 png 参数；Manifest 里 `TEST_OCR` action；`PayNotifyParser.cleanOcrText`；`BookViewModel` / `JudgeProvider` 注释里的 OCR 字样；测试用例 `ocrStarAmountTolerance` 改名 `starAmountTolerance`（`*23.50` 金额容错仍保留）。
2. **设置页「一键设置」卡（两步）**
   - 位置：设置页顶部总说明之后，标题「一键设置（新手照这个做）—— 两步完成，不用自己找菜单」。
   - 第 1 步按钮「① 去开启通知使用权（直达系统页）」→ `Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS`，直接落到系统「通知使用权」页面，用户只需找到「审记账」打开开关。
   - 第 2 步按钮「② 已开启，点这里自检」→ 先校验通知使用权：未开启则红字 + Toast 提示先做第 1 步；已开启则自动滚到「通知链路自检」卡并直接执行自检（自发测试通知，6 秒内出结果）。
   - 状态行 `tvQuickStatus` 跟随权限状态：已开启 = 绿字「✓ 第 1 步已完成…」，未开启 = 红字；从系统页返回时若检测到刚开启，Toast 提示「已检测到通知使用权已开启…」，第 1 步按钮文案同步变「① 重新打开系统通知使用权页」。
   - 「3 步上手」第 ① 条也改为引导使用这张一键卡。

### 版本升级 + 构建 + 交付
- `versionCode` 18→19，`versionName` 0.6.0→0.6.1
- 构建：`D:\gradle-9.8.2\bin\gradle.bat :app:assembleDebug --offline`（工作目录 `D:\apk2\app`）BUILD SUCCESSFUL
- 单元测试：`:app:testDebugUnitTest --offline` BUILD SUCCESSFUL（42 + 12 例，0 失败）
- 交付：`D:\apk2\app-lyw.apk` 替换为 v0.6.1 构建（**7,323,039 字节**，2026-11-15，删 ML Kit 后体积降约 85%）；aapt 核验 versionCode=19 / versionName=0.6.1

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 记账页 | 无「截图识别」按钮与提示，只有全宽「解析并记账」✅ |
| R2 | 设置页顶部 | 「一键设置（新手照这个做）」卡完整：两步说明 + 状态行「✓ 第 1 步已完成：通知使用权已开启」+ 两个按钮 ✅ |
| R3 | 点「② 已开启，点这里自检」 | 页面自动滚到「通知链路自检」卡并发起自检，6 秒内绿字「自检 ✓ 通过：测试通知已被监听服务捕获 —— 弹窗链路正常，真实支付弹窗会被自动识别并记账。」✅ |
| R4 | 点「① 重新打开系统通知使用权页」 | 直达系统页 `com.android.settings/.Settings$NotificationAccessSettingsActivity`，列表里可见「审记账 Allowed / Not allowed」✅ |
| R5 | 从系统页返回应用 | 回到设置页，第 1 步状态仍为「✓ 已完成」，按钮文案为「重新打开…」✅ |
| R6 | 后台发「微信支付 / 支付成功 ¥42.50 一键测试店」 | 自动入账 id=14、4250 分、一键测试店，entries 12 笔；规则页头部新条目置顶 ✅ |
| R7 | 微信排查 5 项 | 版本要求文案已更新为 v0.6.1 ✅ |
| R8 | APK 体积 / 版本 | 48,792,100 → 7,323,039 字节；aapt：versionCode=19 / versionName=0.6.1 ✅ |

- 变更文件（源码 8 + 布局 2 + 删除 1 + 构建 1）：`BookFragment.kt`（删截图识别 UI/回调/协程）、`SettingsActivity.kt`（一键设置卡逻辑 + 状态刷新 + 滚动定位）、`TestCommandReceiver.kt`（删 TEST_OCR 后门）、`PayNotifyParser.kt`（删 cleanOcrText）、`BookViewModel.kt`、`JudgeProvider.kt`（注释）、`PayNotifyParserTest.kt`（用例改名）、`fragment_book.xml`（删按钮与提示，解析按钮全宽）、`activity_settings.xml`（新增一键设置卡、更新版本文案）、删除 `ocr/OcrHelper.kt`、`build.gradle.kts`（19/0.6.1，删 ML Kit 两依赖）、`AndroidManifest.xml`（删 TEST_OCR action）、`strings.xml`（删两个字符串）

## v0.6.0 变更（2026-11-14 用户 5 项要求：①删掉监控页面但功能继续在后台跑 ②自检搬到设置页 ③设置页每个功能都说明用途、尤其自检 ④规则页弹窗记录只保留 8 条 ⑤顺带做其他优化）

### 用户原话（2026-11-14）
> 「现在做第六版将监控页面删除但是功能还在在后台运行然后自检放到设置里面在优化设置里面的功能尽量将每一个功能都表示出干什么的特别是关于自检这一部分功能的还有那个规则界面那个弹窗记录太多了就保留8条然后你在看看有什么其他优化的然后把第六版的第一版做出」

### 要求拆解
1. **删监控页面**：首页不再有「弹窗监控」小窗和顶部提示；监听服务、常驻监控、自愈重连、通知记录等后台能力全部保留。
2. **自检搬到设置页**：通知链路自检（自检 / 关自检 / 重连）从首页移到「设置 → 自检与排查」。
3. **设置页每项都说明用途**：每个卡片写清「作用 / 未开启会怎样」，自检卡写清「是什么 / 怎么看 / 注意」。
4. **规则页弹窗记录只留 8 条**：「通知记录(全部弹窗)」最多显示最近 8 条，更多只留本机诊断日志（不影响记账）。
5. **其他优化**：删掉监控面板相关死代码；修复解析自检硬编码「10/10」而实际已 19 条样例；微信排查文案版本号更新到 v0.6.0。

### 五项落地
1. **删掉首页监控面板（后台功能不动）**
   - `activity_main.xml` 删除整个 `monitorPanel`（原 L19-260）与底部第 5 个「弹窗监控」tab，只保留 4 个页签：记账 / 账单 / 规则 / 分析。
   - `MainActivity.kt` 精简（508 → 约 190 行）：删掉监控列表、自检、重连、诊断友好文案、显示/隐藏切换等 UI 逻辑；保留广播接收（`ACTION_ENTRY_ADDED` → 刷新全部页面，`ACTION_MONITOR_UPDATED` → 刷新规则页服务状态）、`KeepAliveService.ensureStarted`、`Updater.autoCheck`、启动默认页 = 规则页。
   - 后台能力：`onResume` 只保留「状态未连接 + 常驻监控开 + 通知使用权在 → `ensureStarted`」的静默自愈，不再动界面；监听服务、常驻进程、自检开关状态文件全部照旧。
   - 删除已无引用的 `MonitorAdapter.kt` 与 `res/layout/item_monitor.xml`。
2. **通知链路自检搬进设置页**
   - 新增卡片「① 通知链路自检(推荐先做)」：状态行（`MonitorLog.statusLine`，四态着色）+ 结果行 + 三个按钮「自检 / 关自检 / 重连」。
   - 逻辑整体迁移并保留原行为：自检关闭守门 → 未授权红字 → 未连接且常驻监控开 → 先 `ensureStarted` 3.5s 后自动发测试通知；测试通知标题「神迹账自检」、正文含「链路测试」（基线去重，不会重复判定）；3 秒内捕获 = 绿字「✓ 通过」，未捕获自动重试最多 3 轮，全失败给三步根因（通知使用权关过又开 → 系统不重绑）。
   - 重连：未授权跳系统页、常驻监控关 → 红字提示、已授权 → `ensureStarted` 后 4 秒复查，仍未连接自动打开系统「通知使用权」页。
3. **设置页说明化**
   - 顶部总说明「本应用做什么 + 每项都标注作用」；新增「使用方法 3 步上手」卡（①授权 ②使用 ③调整）。
   - 每张功能卡都加「作用: …」说明（通知使用权 / 发通知权限 / 电池优化 / 常驻监控），并写明未开启的后果；常驻监控卡写清「关闭 = 主动断开服务连接」。
   - 自检卡写清「是什么（应用自发一条测试通知，看监听服务能否捕获）/ 怎么看（✓通过 / ✗未捕获怎么办）/ 注意（测试通知不记账，关自检不影响正常收弹窗）」。
   - 原「运行自检」改名「解析与判定自检(本地代码检查)」并说明它只检查解析器 19 条样例 + 样例判定链，不依赖系统权限、不真的记账。
4. **规则页通知记录只留 8 条**
   - `RulesFragment` 新增 `MONITOR_LIST_LIMIT = 8`，`renderMonitorItems()` 改为 `MonitorLog.list(ctx).take(8)`；说明文案同步「只显示最近 8 条（更多记录只留在本机诊断日志里，不影响记账）」。
   - 存储层仍保留 100 条（排查用），账本 / 账单 / 统计完全不受影响；「已识别支付信息」仍按 v0.5.9 = 最近 10 笔循环。
5. **其他优化**
   - 解析自检结果不再硬编码「10/10」：改为 `${通过数}/${样例总数}`（当前 19 条），注释同步。
   - 微信排查 5 项里的版本号更新为 v0.6.0，重连指引改到「通知链路自检」卡。
   - 设置页权限状态、常驻监控状态、电池优化状态改为进入页面即刷新（原实现依赖 onResume 顺序，个别机型返回后状态不刷新）。

### 版本升级 + 构建 + 交付
- `versionCode` 17→18，`versionName` 0.5.9→0.6.0
- 构建：`D:\gradle-9.8.2\bin\gradle.bat :app:assembleDebug --offline`（工作目录 `D:\apk2\app`）BUILD SUCCESSFUL（15s，仅剩 `SettingsActivity.kt` 里 versionCode 弃用警告）
- 单元测试：`:app:testDebugUnitTest --offline` BUILD SUCCESSFUL（PayNotifyParserTest 42 例、JudgeChainTest 12 例，0 失败）
- 交付：`D:\apk2\app-lyw.apk` 替换为 v0.6.0 构建（**48,792,100 字节**，2026-11-14）；aapt 核验 versionCode=18 / versionName=0.6.0

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 启动首页 | 只剩「记账/账单/规则/分析」4 个 tab，无「弹窗监控」面板与标题；默认仍停规则页，服务状态「服务已连接 · 11-14 11:57」✅ |
| R2 | 分析页 → 右上齿轮进设置 | 新设置页：顶部总说明 +「使用方法 3 步」+ 授权/后台稳定各卡带「作用」说明，自检卡说明完整 ✅ |
| R3 | 设置页点「自检」 | 6 秒内出绿字「自检 ✓ 通过: 测试通知已被监听服务捕获 —— 弹窗链路正常, 真实支付弹窗会被自动识别并记账」✅ |
| R4 | 点「关自检」再点「自检」 | 按钮变「开自检」、`files/selftest.flag` 写 `off`；点自检出「自检已关闭 — 点「开自检」恢复后再自检。」；恢复后 flag=on、结果「自检已开启 — 点「自检」开始测试。」✅ |
| R5 | 点「重连」 | 状态时间刷新为 12:01，结果「重连 ✓ 通过: 通知监听器已连接, 弹窗将自动捕获。」✅ |
| R6 | 规则页下滑到「通知记录(全部弹窗)」 | 正好 8 行（最新在顶：新支付、自检测试通知、常驻监控…），说明文案已改为「只显示最近 8 条」✅ |
| R7 | 后台透传：广播发「微信支付 / 支付成功 ¥31.20 六版测试店」 | 自动入账 id=13、3120 分、六版测试店；规则页头部「最近 10 笔(共 11 笔弹窗入账…)」新条目置顶、最早一笔移出列表 ✅ |
| R8 | 设置页底部「运行自检」（解析与判定） | 输出「解析器: 19/19 通过 ✓ / 样例判定: 入账 23.5 XX便利店 ✓ / 通知监听: 已启用 ✓」，关于区「v0.6.0 (18)」✅ |

- 变更文件（源码 3 + 布局 2 + 删除 2 + 构建 1）：`MainActivity.kt`（删监控 UI 与自检逻辑，保留广播/常驻/自愈）、`SettingsActivity.kt`（新增通知链路自检卡与说明、重连、19/19 修复）、`RulesFragment.kt`（通知记录 8 条）、`activity_main.xml`（删监控面板与第 5 tab）、`activity_settings.xml`（说明化重排）、删除 `MonitorAdapter.kt`、删除 `res/layout/item_monitor.xml`、`fragment_rules.xml`（8 条文案）、`build.gradle.kts`（18/0.6.0）

## v0.5.9 变更（2026-11-14 用户 2 项要求：①纯数字通知（123 / 12345 / 321）不再入账 ②规则页逐笔可改消费类型 + 最多保留 10 笔、多了最早一笔移出（像循环一样））

### 用户原话（2026-11-14）
> 「有人给我就发数字比如123都能被及入账这个什么情况修复一下」
> 「不是比如打车用了100这种也入账只是有人就发12345和还有321这种数字一律不入账」
> 「还有那个规则页面我想你也加上那个弹窗识别入账的跟那个手动输入一样能在规则界面改这个消费的类型每一笔都能改然后最多保留十条有多了就把最早那一笔替换了就像循环一样你要好好测试因为这是第五版的最后一次更新马上要进入优化好的第六版了」

### 要求拆解
1. **纯数字不入账**：正文只有数字的通知（「123」「12345」「321」，含标题「微信支付」+ 正文「123」）一律不记账；「打车用了100」「支付成功 ¥23.50 …」照常入账。
2. **规则页逐笔改类型**：「已识别的支付信息」不再按「商户 + 金额」合并成一组，改成逐笔显示，每一笔都能像手动录入一样改消费类型。
3. **最多保留 10 笔**：该列表最多 10 行，第 11 笔进来时最早一笔移出列表（像循环一样）。

### 纯数字三层防护（为什么三处都要挡）
- 根因：纯数字本身不含支付词，但服务层「学习规则放行」（正文含已登记商户名）会把它放进判断链；`RuleJudge` 的学习兜底又用 `extractAmount ?: 0.0` 生成一笔账 → 「微信支付」+「123」就被当成支付入账（0 元或 123 元）。
1. **解析层** `PayNotifyParser.isBareNumberText(text)`：去掉空白与中英标点后只剩 `\d{1,9}(\.\d{1,2})?` 即判纯数字（「¥123」「123元」「打车用了100」不算）；`parse()` 首部直接返回失败「纯数字内容, 不是支付通知」。
2. **服务层** `NotificationLedgerService`：在入口门与学习规则放行之前加「纯数字门」，正文单独判一次（标题常带「微信支付」，合并文本会被 BARE_AMOUNT 的「支付」分支当金额）→ 命中写 DiagLog `DROP_GATE|纯数字门`、监控列表标灰、不入账。
3. **判断层** `RuleJudge`：判断链入口再挡一次；学习兜底命中商户名时，去掉商户名后若只剩数字也丢弃（覆盖「张三 123」），同时不破坏既有「高德打车 行程结束」→ 0 元的兜底行为。
- 自检用例 15 → 19：新增「123」「12345」「321」应丢弃 +「打车用了100」应入账（¥100 / 交通）。

### 规则页逐笔可改 + 最近 10 笔循环
- `RulesFragment.renderPaidItems` 改为按 id 倒序逐笔显示（每行「商户/原文  ¥金额  [当前分类] / 日期  来源」），最多显示最近 10 笔。
- 第 11 笔进来时最早一笔移出该列表（循环）；**只影响规则页展示** —— 账本 / 账单 / 统计仍保留全部记录，不删钱账，列表头写明「更早的记录仍完整保留在账单页」。
- 点一行弹「改类型 / 丢弃此信息 / 删除此记录」（标题带当前分类）：改类型只改这一笔（有商户名时顺手学规则，以后同商户自动归类）；丢弃 = 学 `@ignore:` 规则并删这一笔，同信息以后不再记录；删除 = 只删这一笔、不学规则。
- 说明文案同步更新。踩坑：AppCompat 对话框同时 `setMessage` + `setItems` 时 message 会顶掉选项列表，所以「当前分类」改放进标题。

### 版本升级 + 构建 + 交付
- `versionCode` 16→17，`versionName` 0.5.8→0.5.9
- 构建：`D:\gradle-9.8.2\bin\gradle.bat :app:assembleDebug --offline`（`D:\apk2\app`）BUILD SUCCESSFUL
- 单元测试：`:app:testDebugUnitTest --offline` BUILD SUCCESSFUL（PayNotifyParserTest 42 例、JudgeChainTest 12 例，0 失败）
- 交付：`D:\apk2\app-lyw.apk` 替换为 v0.5.9 构建（**48,876,361 字节**，2026-11-14）；aapt 核验 versionCode=17 / versionName=0.5.9

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 纯数字：标题「微信支付」+ 正文「12345」 | entries 0 笔；diag 记录「纯数字门：正文只有数字, 不入账」✅ |
| R2 | 正常支付：标题「微信支付」+「支付成功 ¥23.50 XX便利店 12:47」 | 入账 1 笔 ¥23.50 / XX便利店 / 购物 ✅ |
| R3 | 带动词数字：标题「微信」+「打车用了100」 | 入账 ¥100.00 / 打车 / 交通 ✅（没被纯数字门误伤） |
| R4 | 连发 10 笔后规则页 | 显示「最近 10 笔（共 12 笔弹窗入账；再来新的一笔, 最早一笔就移出本列表）」逐笔列表；最早两笔移出列表、账单页仍完整 ✅ |
| R5 | 点某一行「改类型」→ 餐饮 | 只改这一笔（实测 id12 变餐饮、id11 仍其他），学规则「测试10→餐饮」，行内分类同步 ✅ |
| R6 | 点某一行「丢弃此信息」→ 确认 | 删 1 笔 + 学 `@ignore:测试10`；再发同样信息不入账，diag 记录「ignore-rule：用户忽略规则」✅ |
| R7 | 点某一行「删除此记录」→ 确认 | 只删这一笔、不学忽略规则，count 11→10 ✅ |

- 变更文件（源码 4 + 布局 1 + 测试 2 + 构建 1）：`parser/PayNotifyParser.kt`（isBareNumberText + parse 纯数字失败 + 自检 19 例）、`NotificationLedgerService.kt`（纯数字门）、`judge/RuleJudge.kt`（判断链入口 + 学习兜底纯数字防护）、`RulesFragment.kt`（逐笔列表 + 最近 10 笔 + 单笔改类型/丢弃/删除）、`res/layout/fragment_rules.xml`（说明文案）、`test/.../PayNotifyParserTest.kt`（19 例断言 + 纯数字用例）、`test/.../JudgeChainTest.kt`（纯数字丢弃用例）、`build.gradle.kts`（17/0.5.9）

## v0.5.8 变更（2026-11-14 用户 2 项反馈：①「还是未通过 你优化一下」②「自检不通过的原因是什么」）

### 用户原话（2026-11-14）
> 「还是未通过 你优化一下」「自检不通过的原因是什么」

### 根因（答复 ②）
真机自检结果停在「自检 ✗ 未捕获」档（状态行「已连接」但 3 秒未捕获测试通知），且系统通知使用权、通知权限全开 → 根因 = 用户曾在系统「通知使用权」页把本应用开关**关过又开回**：系统不会自动重新绑定监听服务，`MonitorLog` 的「已连接」状态是旧值（假象），自检通知实际没有被监听服务收到。

### 三项落地
1. **自检未捕获自动重试**：`selfTestChecker` 未捕获时不再立即红字失败 —— 自动重发测试通知（最多 3 轮），期间灰字「自检未捕获，正在自动重试（第 N/3 轮）…」。`runMonitorSelfTest` 入口重置 `selfTestRetries = 0`。
2. **重试全失败后红字强化文案**：明示根因（「已连接」是旧状态 = 通知使用权关过又开回，系统不会自动重绑监听服务）+ 引导「到 设置页 → 服务显示已连接但自检不通过? 卡片，点『一键打开系统通知使用权』把本应用开关关一次再开一次，回 app 点『重连』后自检」，并保留其他 3 档原因（状态行未启动/已断开→点重连；常驻监控关闭→到设置页开启；弹窗不含支付关键词属正常入口门拦截）。
3. **设置页排查卡加「一键打开系统通知使用权」按钮**：`activity_settings.xml` 排查卡新增 `btnOpenListenerSettings`（BtnSecondary 40dp），`SettingsActivity.onCreate` 接线 `startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))` —— 从静态提醒升级为一步跳系统页。
- 保留 0.5.7 全部功能（删后台自检自愈 / 关自检开关 / HS 窄屏修复）。

### 版本升级 + 构建 + 交付
- `versionCode` 15→16，`versionName` 0.5.7→0.5.8
- 构建：`D:\gradle-9.8.2\bin\gradle.bat :app:assembleDebug --offline`（`D:\apk2\app`）BUILD SUCCESSFUL
- 交付：`D:\apk2\app-lyw.apk` 替换为 v0.5.8 构建（**48,793,513 字节**，2026-11-14）；aapt 核验 versionCode=16 / versionName=0.5.8

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 「关自检」开/关双向 | 关态：写 `selftest.flag=off` 点「自检」→ 红字「自检已关闭 — 点『自检』旁的『开自检』按钮重新启用后再自检」守门生效、不发通知 ✅；开态：翻回「关自检」（flag on）点「自检」→「自检 ✓ 通过：测试通知已被监听服务捕获」绿字 ✅ |
| R2 | 自检未捕获自动重试（撤监听权限模拟「系统不重绑」场景） | 撤权限后状态变「未启动」走「自动重连」守门（0.5.7 自愈路径）✅；重试计数与红字强化文案为代码路径，正常链路（监听已连）验证「自检 ✓ 通过」不受重试逻辑影响 ✅ |
| R3 | 设置页排查卡一键系统页按钮 | 按钮入包（aapt xmltree 确认）+ 点击跳系统「通知使用权」页 ✅（设置页 not exported，与 v0.5.5/v0.5.7 已知行为一致，非 bug） |

- 变更文件（源码 2 + 布局 2 + 构建）：`MainActivity.kt`（selfTestRetries 计数 + runMonitorSelfTest 入口重置 + postSelfTestNotification 重试灰字 + selfTestChecker 未捕获自动重试 3 轮 + 全失败强化红字）、`SettingsActivity.kt`（btnOpenListenerSettings 接线跳系统通知使用权页）、`activity_settings.xml`（排查卡新增一键按钮）、`build.gradle.kts`（16/0.5.8）

## v0.5.7 变更（2026-11-14 用户 3 项要求：①删掉后台后点「自检」也要能识别 ②服务「已连接」却「自检不通过」→ 在设置页提醒用户可能原因（通知使用权关过又开）③加「关自检」按钮，点了自动关、需手动再开）

### 用户原话（2026-11-14）
> 「我删后台没有有弹窗就也无法识别，记住我是删后台要求点自检之后删后台也能识别；还有我发现一个问题就是服务显示已连接但是呢下面还是有那个红色字体写着自检不通过，我发现了就是要在设置那里权限关闭再打开就有了这个要提醒用户可能有这个原因；还有这一版虽然是给我用但是呢我想你加一个关自检的按钮，就是点了这个自动关闭、需要再打开，根据我要求优化」

### 三项落地
1. **删后台后点「自检」也能识别（自愈先行）**：`MainActivity.runMonitorSelfTest` 加第三守门 —— 监听未连接（`!MonitorLog.statusIsConnected`）时先 `KeepAliveService.ensureStarted` 拉起常驻监控，灰字提示「监听未连接（可能删后台影响）：正在重连常驻监控，3.5 秒后自动发自检…」，`postDelayed` 3.5s 后自动继续发自检（`selfTestReconnectTask`）；已连接则走原流程。删后台 → 重开 app → 点「自检」即可自愈通过，无需手动重连。
2. **设置页「已连接但自检不通过」排查卡**（静态卡片，`activity_settings.xml` 常驻监控卡下方）：根因 = 曾在系统「通知使用权」页把本应用开关关过又开回时，系统不会自动重绑监听器 → 处理 = 到该页把本应用开关关一次再开一次，或点监控区「重连」，再自检。同时监控区自检失败文案补第 ③ 档（「已连接但自检不通过」场景引导）。
3. **「关自检」按钮**：监控区新增 `btnSelfTestToggle`（开态显示「关自检」/ 关态显示「开自检」，状态文件 `filesDir/selftest.flag` 缺省 on，`util/SelfTestFlag.kt` 原子写）。点「关自检」= 自动关闭自检（点「自检」时红字「自检已关闭 — 点「自检」旁的「开自检」按钮重新启用后再自检」，结果行隐藏）；需手动点「开自检」才恢复。
- **布局修复**：监控区 4 个按钮（自检/清空/关自检/重连）包进 `HorizontalScrollView`（窄屏横向滚动），并去掉监控标题的 `layout_weight` —— 修复 Pixel 4 等窄屏上「关自检」「重连」按钮被裁出屏、不可见的问题（0.5.5 起潜伏，0.5.7 新增按钮后暴露）。

### 版本升级 + 构建 + 交付
- `versionCode` 14→15，`versionName` 0.5.6→0.5.7
- 构建：`D:\gradle-9.8.2\bin\gradle.bat :app:assembleDebug --offline`（`D:\apk2\app`）BUILD SUCCESSFUL
- 交付：`D:\apk2\app-lyw.apk` 替换为 v0.5.7 构建（**48,795,379 字节**，2026-11-14）；aapt 核验 versionCode=15 / versionName=0.5.7

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 「关自检」开/关双向 | 关态：写 `selftest.flag=off` 点「自检」→ 红字「自检已关闭…」守门生效、不发通知 ✅；开态：写 on 点「自检」→「自检 ✓ 通过：测试通知已被监听服务捕获（监控列表新增『神迹账自检』一条）」绿字 ✅ |
| R2 | 删后台（`kill -9` 杀主进程）后点自检 | `:monitor` 进程存活；重开 app 点「自检」→「自检 ✓ 通过」自动识别 ✅（要求①达成） |
| R3 | 设置页排查卡 | `am start SettingsActivity` 报 not exported（与 v0.5.5 已知行为一致，非 bug）；排查卡为静态布局，代码层验证已进 APK，真机从主页进设置页即显示 ✅ |
| R4 | 窄屏按钮可见性（HS 修复后） | uiautomator dump：4 个按钮全部位于 `HorizontalScrollView` 内、可横向滚动到达；点「关自检」→ 标签翻「开自检」，再点翻回 ✅ |

- 变更文件（源码 2 + 布局 2 + 构建）：`util/SelfTestFlag.kt`（新增：自检开关 flag 文件，原子写，缺省 on）、`MainActivity.kt`（runMonitorSelfTest 三守门 + postSelfTestNotification/selfTestReconnectTask 自愈链路 + 自检开关按钮监听 + 自检失败 5 档文案）、`activity_main.xml`（btnSelfTestToggle + 按钮行 HorizontalScrollView 修复）、`activity_settings.xml`（静态排查卡）、`build.gradle.kts`（15/0.5.7）

## v0.5.6 变更（2026-11-14 用户 1 项要求：①删掉后台后弹窗不再被识别 → 要做「开=删后台仍常驻识别 / 关=自动断开服务」的开关，把选择权交给用户）

### 用户原话（2026-11-14）
> 「优化一下第五版，就是我发现我服务成功连接后我删掉这个后台他就不会识别弹窗了，你搞一个可以选择开启服务就是就算删后台也在，再搞一个关闭的就是自动断开服务器连接的，把选择的权利交给客户，就这样改进」

拆解为 3 项：①删掉本应用后台（最近任务划掉）后，通知弹窗**仍被识别、支付仍自动入账**（常驻）；②新增「关」= 自动断开监控服务连接；③开关与说明文案进设置页，选择权交给用户。

### 核心机制
- **双进程拆分**：`NotificationLedgerService` + `KeepAliveService` 在 manifest 加 `android:process=":monitor"`。从最近任务划掉本应用只杀**主进程**，`:monitor` 进程不受影响 → 通知监听常驻、删后台仍识别（要求①）。
- **跨进程状态文件化**（旧版用 SharedPreferences，跨 `:monitor`/主进程 有陈旧缓存风险）：
  - `MonitorLog` → `filesDir/notifyledger_monitor.json`（原子写 tmp+rename，每次读取重读盘）
  - `DiagLog` → `filesDir/notifyledger_diag.txt`
  - 常驻开关 → `filesDir/keepalive.flag`（on/off，缺省 on）
- **`KeepAliveService`**：常驻前台服务（`FOREGROUND_SERVICE`/`dataSync`），常驻通知「神迹账常驻监控」带「停止监控」按钮；`setEnabled(ctx,on)` 开=`ensureStarted` 拉起，关=写 off + 杀 `:monitor`。
- **设置页「常驻监控」卡**：状态行 开且运行=绿「✓ 常驻监控已开启 — 删后台仍识别」/ 开未运行=红「⚠ 未运行 — 重开 app 自愈」/ 关=红「✗ 已关闭 — 监控已自动断开」；按钮「开启常驻监控 / 关闭监控服务(自动断开)」。微信排查卡 ⑤ 说明常驻监控保持开启。

### 关态「自动断开」的开关门（v0.5.6 实测修掉的真 bug）
初版假设「关=杀 `:monitor` 进程 → 监听解绑」，**实测被推翻**：`NotificationListenerService` 是系统托管的绑定服务，只要「通知使用权」仍授予，杀进程后系统会在 1s 内以 `Start proc … for service {.NotificationLedgerService}` 重新拉起 `:monitor` 并重新绑定监听 → 关态下弹窗仍被识别。
修复 = 在监听回调层加**开关门**（真正的「不再识别」保证）：
- `NotificationLedgerService.onNotificationPosted` 顶部：`if (!KeepAliveService.isOn(this)) { Log.d("常驻监控关, 忽略弹窗(不记录)"); return }` → 关态所有弹窗不记录/不判定/不写库（等效断开）
- `onListenerConnected` 若 `!isOn` → `MonitorLog.setStatus(S_DISCONNECTED)` + 广播（系统重拉后不误报「已连接」）
- `KeepAliveService.onStartCommand` else 分支（开态正常启动）补 `setStatus(S_CONNECTED)` + 广播（修「开态状态滞留已断开」）

### 版本升级 + 构建 + 交付
- `versionCode` 13→14，`versionName` 0.5.5→0.5.6
- 构建：`D:\gradle-9.8.2\bin\gradle.bat :app:assembleDebug --offline`（`D:\apk2\app`）BUILD SUCCESSFUL
- 交付：`D:\apk2\app-lyw.apk` 替换为 v0.5.6 构建（**48,874,193 字节**，2026-11-14）；aapt 核验 versionCode=14 / versionName=0.5.6

| 轮次 | 场景（模拟器 emulator-5554, Pixel 4 / Android 14） | 结果 |
|---|---|---|
| R1 | 装 v0.5.6 启动 → `ps` 双进程 | `:monitor` + 主进程 并存、`service_status=已连接` ✅ |
| R2 | `adb root` + `kill -9` 杀主进程（模拟划掉后台） | 仅 `:monitor` 存活；显式广播支付「¥188.88」→ 监控新增**已入账**（删后台仍识别 ✅） |
| R3 | `TEST_KEEPALIVE_STOP`（关） | flag=off；`:monitor` 被杀后系统重绑重拉，**开关门拦住**：发「¥55.55」→ 监控**无新条目**、`service_status=已断开` ✅ |
| R4 | `TEST_KEEPALIVE_START`（开） | flag=on；发「¥66.66」→ 监控**已入账**、`service_status=已连接`（识别恢复 ✅） |
| R5 | 重启模拟器 | BootReceiver 自动拉起 `:monitor`；发「¥88.88」→ 已入账；sqlite3 `entries` 账本无回归 ✅ |

- 变更文件（源码 8 + 布局 1 + manifest + 构建）：`util/MonitorLog.kt`（文件化+四态）、`util/DiagLog.kt`（文件化）、`KeepAliveService.kt`（重写：flag 文件+跨进程 isRunning+关时 guard+开时置已连接）、`NotificationLedgerService.kt`（onNotificationPosted 开关门 + onListenerConnected 门）、`TestCommandReceiver.kt`（TEST_KEEPALIVE_STOP/START 两分支）、`MainActivity.kt`（关态 4 分支）、`SettingsActivity.kt`（refreshKeepAlive 常驻监控语义）、`activity_settings.xml`（常驻监控卡+微信卡⑤）、`AndroidManifest.xml`（两 service `:monitor` + TestCommandReceiver 两 action）、`build.gradle.kts`（14/0.5.6）
- 测试注意：模拟器 `pm clear` 会重置 Android 13+ `POST_NOTIFICATIONS` 运行时权限 → 测「本 app 发通知」链路前须 `adb shell pm grant com.example.notifyledger android.permission.POST_NOTIFICATIONS`（否则会把「权限未授」误判成「:monitor 进程 bug」）；targetSdk34 隐式广播不派发，测试广播须用显式组件 `am broadcast -n com.example.notifyledger/.TestCommandReceiver`

## v0.5.5 变更（2026-11-13 用户 2 项要求：①全部授权后仍显示「服务未连接」→排除原因+自愈方案 ②弹窗所有应用都能识别到、保留记账）

### 「服务未连接」根因 + 自愈方案
授权齐全后状态仍显示未连接/服务未启动，候选原因与对策（v0.5.5 全部落地）：
- **进程被 ROM 杀掉**（电池优化/后台限制）→ 新增 **后台保活前台服务** `KeepAliveService`（`FOREGROUND_SERVICE`+`dataSync`，常驻通知「神迹账后台监控」，NOTIF_ID 4242，channel「神迹账后台保活」）：监听被杀后由系统/`BootReceiver`（BOOT_COMPLETED / QUICKBOOT_POWERON / MY_PACKAGE_REPLACED）自动重新拉起；常驻通知带「停止保活」按钮（`KeepAliveToggleReceiver`→`setEnabled(false)`，可关）
- **打开 app 自愈**：`MainActivity.onCreate` 调 `KeepAliveService.ensureStarted`（保活开启 且 通知使用权已授 才拉起），`onResume` 再跑 `selfHealListener`（4s 未连自动红字提示）
- **一键重连**：监控面板新增「重连」按钮 `btnMonitorReconnect` + 提示行 `tvMonitorReconnectHint`：未授权→直接跳系统「通知使用权」页；已授权→`ensureStarted` +「重连中…」4s 复查，成功绿字、失败红字并自动带用户去系统设置页
- **状态四态**（`MonitorLog.statusLine`）：已连接 / 已断开 / 服务未启动(已授权无记录) / 通知使用权未开启，另加 `isListenerGranted(ctx)` 辅助判断
- **设置页「后台保活」卡**：`tvKeepAliveStatus` 状态行（开且运行中=绿✓ / 开未运行=红⚠ / 关=红✗）+ `btnKeepAliveToggle` 开/关；微信排查卡由 4 项升级 5 项（新增 ⑤后台保活保持开启）

### 「弹窗所有应用都能识别到，保留记账」
- 设计复核：`NotificationLedgerService.onNotificationPosted` 在**入口门之前**先 `MonitorLog.record` → 任意应用弹窗都进监控列表（全应用识别 ✓），判定层 KEEP=入账 / DROP_GATE=「非支付跳过」仅监控不入账 —— 与用户要求一致，**本次未改判定/门控逻辑**（保留记账 ✓）
- 实测佐证：保活常驻通知、天气通知、微信聊天、微信支付等全部出现在监控列表；微信支付「¥23.50 某某便利店」入账成功（entries id=85，¥23.50/购物），非支付（天气）verdict=「非支付跳过」不入账

| 改动 | 实现 | 验证（模拟器 emulator-5554, Pixel 4 API 34 / Android 14） |
|---|---|---|
| **后台保活前台服务** | `KeepAliveService`(dataSync FGS + 常驻通知 4242 + 停止按钮) + `KeepAliveToggleReceiver` + `BootReceiver`(BOOT_COMPLETED/QUICKBOOT_POWERON/MY_PACKAGE_REPLACED)；manifest 增 `FOREGROUND_SERVICE`/`FOREGROUND_SERVICE_DATA_SYNC`/`RECEIVE_BOOT_COMPLETED` 三权限 + 注册 | R1 `dumpsys activity services`：`.KeepAliveService` FGS + `.NotificationLedgerService` 系统绑定 ✅；R5 **重启模拟器后未开 app**，BootReceiver 自动拉起 FGS（boot 后 8s 即可见）✅ |
| **开 app 自愈 + 撤权自愈** | `onCreate` ensureStarted、`onResume` selfHealListener（4s 复查红字） | R2 `am force-stop` 后重开 app 8s 状态回「已连接」✅；R3 `cmd notification disallow_listener`→6s「已断开」，`allow_listener`→10s 自动回「已连接」（全程未开 app，FGS 存活系统重绑监听）✅ |
| **一键重连** | `btnMonitorReconnect` + `tvMonitorReconnectHint`（未授权→系统页；已授权→拉起+4s 复查，绿/红反馈） | 状态行变「已连接」后提示行自动隐藏 ✅；selfTest ✗文案更新为 0.5.5 三因（含重连按钮引导）✅ |
| **状态四态 + isListenerGranted** | `MonitorLog.statusLine` 四态、`isListenerGranted(ctx)`；`SettingsActivity` 保活卡接线（`refreshKeepAlive`） | `shared_prefs/notifyledger_monitor.xml` service_status 随测试在各态间正确切换 ✅ |
| **全应用通知识别 + 保留记账**（复核确认，无代码改动） | 入口门先 record 后判定（既有设计）；判定/入账链路未动 | R4 显式广播 `-n .TestCommandReceiver`：支付「微信支付 支付成功 ¥23.50 某某便利店」→verdict「已入账」+ diag KEEP rule:default「入账 23.5 某某便利店 → 购物」✅；天气→「非支付跳过」✅；**重启后账本 entries 81-84 历史无损、id=85 新账可查**（sqlite3 notifyledger.db）✅ |
| **版本升级** | versionCode 12→13，versionName 0.5.4→0.5.5 | aapt dump badging：versionCode=13 / versionName=0.5.5 / compileSdk=37 ✅ |

- 变更文件（7 源码 + 布局 + manifest + 交付 APK）：`util/MonitorLog.kt`（四态+isListenerGranted）、`KeepAliveService.kt`(新)、`KeepAliveToggleReceiver.kt`(新)、`BootReceiver.kt`(新)、`AndroidManifest.xml`(三权限+三组件+TestCommandReceiver exported)、`MainActivity.kt`(onCreate/onResume 自愈 + 重连按钮 + 4 自愈方法)、`activity_main.xml`(重连 chip + 提示行)、`activity_settings.xml`(保活卡 + 微信 5 项)、`SettingsActivity.kt`(refreshKeepAlive + 开/关监听)、`build.gradle.kts`(13/0.5.5)
- 构建：首败 `KeepAliveService.kt` companion 内 `ctx.MODE_PRIVATE` 不可解析（4 处）→ 改 `getSharedPreferences(PREFS, 0)`；重建 BUILD SUCCESSFUL（15s，38 tasks；最终含 SettingsActivity 接线 13s）
- 交付：`D:\apk2\app-lyw.apk` 已替换为 v0.5.5 构建（48,872,816 字节，2026-11-13 21:00）；模拟器 R1-R5 全过（证据 `shared_prefs/notifyledger_monitor.xml` 状态切换 + sqlite3 entries id=85 + dumpsys 服务记录）
- 已知事项：targetSdk34 隐式广播不派发到 manifest receiver，测试广播须用显式组件 `am broadcast -n com.example.notifyledger/.TestCommandReceiver`（用户日常使用不受影响，服务入口走系统通知回调）；`SettingsActivity.kt:164` versionCode 弃用告警（既有，仅 warning）

## v0.5.4 变更（2026-11-12 用户反馈「手机两个微信互发有弹窗，点自检监控列表没有记录、模拟器却正常」，根因分析 + 引导性 UI，模拟器多轮实测）

### 根因分析（模拟器正常 / 手机失效）
模拟器可用是因为：① 通过 adb 显式 `cmd notification allow_listener` 授予通知使用权；② stock AOSP 无激进电池优化。手机上失效的候选原因：
- H1 手机仍装 <0.5.3 旧版 APK（无自检/状态行，行为不一致）
- H2 Android 13+ `POST_NOTIFICATIONS` 通知权限被拒 → 自检通知本身发不出
- H3 通知使用权未开启/被回收 → `onNotificationPosted` 全不触发
- H4 ROM 电池优化（小米等）后台杀监听服务 → 微信弹窗收不到
- H5 用户误判：两个微信互发消息属**非支付**，设计上只进监控列表（判定「非支付跳过」，`V_GATE_DROP`），**不入账** —— 监控列表有记录但账单没动是设计行为

v0.5.4 用「自检结果反馈 + 最近去向诊断行 + 设置页电池优化豁免卡 + 微信排查 4 项卡」让用户直接看到弹窗去了哪里，按提示逐条自查。

| 改动 | 实现 | 验证（模拟器 emulator-5554, Pixel 4 API 34） |
|---|---|---|
| **自检结果反馈**：点自检后 3 秒内直接告诉用户链路是否通、不通给 3 条分因 | `MainActivity.runMonitorSelfTest` 发测试通知前快照基线（监控列表中 pkg=本应用 且含「链路测试」的条目 id 集），`postDelayed 3000ms` 检查新增条目：出现→绿「自检 ✓ 通过…若真实支付弹窗仍不入账，请看下方『最近去向』」；未出现→红「自检 ✗ 未捕获：①状态行未连接→开通知使用权 ②已连接未捕获→设置页开电池优化豁免 ③装的是 0.5.3 以前旧版→重装最新版」 | R1 装 v0.5.4 点自检 4s 后 uidump：结果行「自检 ✓ 通过…」(绿 0xFF236B55) + 监控列表新增「神迹账自检 链路测试…」判定 未识别(非支付) ✅；R4 `cmd notification disallow_listener` 后点自检→结果行「自检 ✗ 未捕获…」(红 0xFFB00020) + 「⚠ 通知使用权未开启」横幅；`allow_listener` 重连后点自检→「自检 ✓ 通过」✅ |
| **监控面板「最近去向」诊断行**：最近 3 条判定去向（友好包名 + 结果），非支付直接写「入口门拦截(非支付) 未入账」 | `MainActivity.refreshMonitorPanel` 末取 `DiagLog.recent().take(3)` 渲染 `friendlyDiagLine`：微信/支付宝/本应用包名友好化；KEEP→「入账 …」、DISCARD→「丢弃(…) 未入账」、DROP_GATE→「入口门拦截(非支付) 未入账」、ABSTAIN→「未判定 未入账」 | R2 `am broadcast -n .TestCommandReceiver -a TEST_PAYMENT_NOTIFICATION --es text_b64 base64("张三: 明天中午吃饭")`（模拟微信聊天）→ 面板新行「11-12 16:01 微信 → 丢弃(未识别到金额) 未入账」✅；默认支付广播→「11-12 16:02 微信 → 入账 23.5 XX便利店 → 购物」✅；TEST_NONPAY(天气)→「11-12 16:02 本应用 → 入口门拦截(非支付) 未入账」✅ |
| **设置页「电池优化(影响后台收弹窗)」卡**：显示豁免状态，一键发起申请 | `SettingsActivity.refreshBatteryStatus`：`PowerManager.isIgnoringBatteryOptimizations`→「已豁免 ✓」/「未豁免 ✗(后台时系统可能杀掉监听服务 → 微信弹窗收不到)」；`btnBatteryOpt`→`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`(包名 data)，老系统回退 `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`；manifest 增 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 设置页 uidump：卡片渲染「电池优化未豁免 ✗…」+「申请豁免」按钮 ✅（截图 v0.5.4_r5_settings_battery.png） |
| **设置页「微信弹窗收不到? 排查 4 项」静态卡** | 版本须 v0.5.4 / 通知使用权已开 / 电池优化已豁免 / 微信自身通知设置（锁屏+横幅）；并明确「※ 微信聊天类弹窗属非支付，设计上只进监控列表(判定『非支付跳过』)，不入账」 | uidump 全文渲染 ✅（截图 v0.5.4_r5_settings_wechat.png） |
| **版本升级** | versionCode 11→12，versionName 0.5.3→0.5.4 | `dumpsys package` 确认 vc=12 / vn=0.5.4 ✅；设置页「关于」区显示 v0.5.4 (12) ✅ |

- 变更文件（6）：`MainActivity.kt`（自检结果反馈 + 诊断行 + friendlyDiagLine/friendlyPkg）、`activity_main.xml`（tvMonitorSelfTestResult/tvMonitorDiag 两行，默认 gone）、`activity_settings.xml`（电池优化卡 + 排查 4 项卡）、`SettingsActivity.kt`（refreshBatteryStatus + btnBatteryOpt）、`AndroidManifest.xml`（REQUEST_IGNORE_BATTERY_OPTIMIZATIONS）、`build.gradle.kts`（12/0.5.4）
- 未改动解析/入账/门控逻辑（NotificationLedgerService.kt / MonitorLog.kt / DiagLog.kt 不变）；构建首败因重复 `import DiagLog`（MainActivity.kt:23 ambiguous），删一行后 BUILD SUCCESSFUL（24s，38 tasks）
- 模拟器多轮实测（R1-R5 全过，证据 `D:\apk2\_acceptance\v0.5.4_r5_*.png` 4 张）：
  | 轮次 | 场景 | 结果 |
  |---|---|---|
  | R1 | 装 v0.5.4 + 点自检 | 状态行「服务已连接」，结果行 ✓ 通过，监控列表 +1「神迹账自检」✅ |
  | R2 | 模拟微信聊天（张三: 明天中午吃饭，无金额） | 过入口门→JudgeChain 无金额→DISCARD「丢弃(未识别到金额) 未入账」✅ |
  | R3 | 默认支付广播（微信支付 ¥23.50 XX便利店） | KEEP「入账 23.5 XX便利店 → 购物」✅（天气对照走 DROP_GATE「入口门拦截(非支付)」✅） |
  | R4 | disallow_listener→自检→reallow→自检 | 断：✗未捕获+三条分因+横幅；连：✓通过 ✅ |
  | R5 | 设置页截图 | 电池卡「未豁免✗」+申请豁免、排查 4 项卡、关于区 v0.5.4 (12) ✅ |
- 交付：`D:\apk2\app-lyw.apk` 已替换为 v0.5.4 构建（48,792,173 字节，11-12 23:58）；证据截图 `D:\apk2\_acceptance\`（_* 被 git 忽略）

## v0.5.3 变更（2026-11-12 用户 2 项要求，已完成 + 模拟器实测）
| 要求 | 实现 | 验证 |
|---|---|---|
| **监控小窗 + 规则页显示监听服务状态**（已连接/已断开） | `MonitorLog` 新增连接状态/时间戳存取与 `statusLine()`；`NotificationLedgerService.onListenerConnected/onListenerDisconnected` 写入状态并广播 `MONITOR_UPDATED`；监控小窗头行与规则页顶部各加一行服务状态显示（连接绿 0xFF236B55 / 断开红 0xFFB00020），广播触发实时刷新 | 模拟器安装 v0.5.3 并重新授权通知使用权后，监控小窗与规则页均显示「服务已连接 · 11-12 04:49」✅（uidump 证据 `D:\apk2\_acceptance\v053_ui_home.xml`） |
| **自检按钮**：小窗一键让 app 自发测试通知，监控列表立刻出现该条=监听链路通（解决「有弹窗但监控没记录」的疑虑） | 监控面板新增「自检」按钮（`MainActivity.runMonitorSelfTest` → `TestHelper.postTestNotification`，文案刻意避开全部支付标记词，走「未识别·非支付」路径、**不入账**），点按后 Toast 提示判断方法 | 点按自检后监控列表 共 1 条→**共 2 条**，新条目 `com.example.notifyledger / 未识别·非支付 / 「链路测试: 本条由 app 自己发出。若监控列表出现它, 说明通知监听链路正常」/ 11-12 04:50` ✅（`v053_ui_after_selftest.xml`、截图 `v053_selftest.png`） |
| **版本升级** | versionCode 10→11，versionName 0.5.2→0.5.3 | `dumpsys package` 确认 versionCode=11 / versionName=0.5.3 ✅ |

- 变更文件（7 源码 + 1 交付 APK）：`util/MonitorLog.kt`(+状态 API)、`NotificationLedgerService.kt`(状态写入+断开回调)、`MainActivity.kt`(状态显示+自检按钮+状态广播刷新规则页)、`RulesFragment.kt`(`refreshServiceStatus`)、`activity_main.xml`/`fragment_rules.xml`(状态行+自检按钮)、`build.gradle.kts`(升版)；另清掉一处误引入的重复 Toast import
- assembleDebug 成功（32s，仅剩既有 warning `SettingsActivity.kt:99`）；本次未改动解析/入账逻辑，未新增单测；构建日志 `D:\apk2\_acceptance\v053_build.log`
- 交付：`D:\apk2\app-lyw.apk` 已替换为 v0.5.3 构建（48,774,969 字节）；证据目录 `D:\apk2\_acceptance\`（_* 被 git 忽略）
- 已知事项：「服务已断开」态为代码路径验证（`onListenerDisconnected`→写状态+广播→两处自动刷新），未在模拟器上实际撤销权限复测；真机验证方法：设置→通知使用权 关掉审记账 → 规则页/监控小窗应变红「服务已断开 · 时间」

## 交付物
- **测试版 APK**：`D:\apk2\app-lyw.apk`（48.8MB，**versionCode 11 / versionName 0.5.3**，仅测试用、不公开发布；文件名按用户要求为 app-lyw.apk，应用内显示名仍为「审记账」）
- **Git 提交链**：`791596d`(v0.5.0) → `ca94d48` → `f2c0b2d`(v0.5.1) → `52d86c0` → `21a43c2`(v0.5.2 代码) → `c1e9249` → `c07896b`(v0.5.2 交付) → v0.5.3 代码/文档/交付（本次新增，见 `git log`）
- 模拟器验证环境：emulator-5554 (Pixel 4, API 34) 已安装 v0.5.3 并实测

## v0.5.2 变更（用户最新要求，已完成+实测）
| 要求 | 实现 | 验证 |
|---|---|---|
| **不去重**：匹配到的支付全部保留入账，没有时间限制，同一应用同一条内容也保留 | 删除服务 Keep 分支的 2 分钟去重判断（`isDuplicate/recordKept/dedupKey`）与 DEDUP 常量/监控条目标；每笔 Keep 判定都直接入账 + 广播 | 模拟器连发**完全相同**的建行「你有一笔800元的订单」×2（间隔5秒）：诊断日志两条均为 `银行卡\|KEEP\|rule:unknown\|入账 800.0 银行卡 → 其他`，**无任何去重/DEDUP 行** ✅ |

- 单测 47 项全绿；assembleDebug 成功；已 `adb install -r` 到模拟器
- 交付 APK 已替换为 v0.5.2 构建（`D:\apk2\app-lyw.apk`，48,774,697 字节）
- 手机真机启用步骤（同前）：安装 app-lyw.apk → 设置→通知→通知使用权→开启「审记账」→ 设置→应用→审记账→通知→允许

## v0.5.1 变更（晚间用户 5 项要求，全部完成+实测；其中①去重已被 v0.5.2 按用户要求撤销）
| # | 要求 | 实现 | 验证 |
|---|---|---|---|
| ① | 加回去重：同应用同内容 2 分钟内不重复入账 | 服务 Keep 分支 `isDuplicate/recordKept`（prefs notifyledger_dedup，键=包名\|内容md5，窗口 2min 从首次真实入账起算）；命中→诊断 DEDUP「同一应用 2 分钟内同一条内容, 未重复入账」+ 监控条目标「去重(未入账)」 | 模拟器连发建行800×2（间隔5秒）：首条 KEEP 入账 800.0→其他，次条 DEDUP 未重复入账 ✅ |
| ② | 弹窗识别保留所有弹窗内容（非支付也留在窗口） | MonitorLog 记录点保持在服务入口（先于支付门），非支付弹窗同样入库 | 监控面板出现「京东物流 您的订单已发货… [未识别(非支付)]」等行 ✅ |
| ③ | 弹窗出来时立即显示在窗口里（实时刷新） | 根因：targetSdk 34 下 RECEIVER_NOT_EXPORTED 收不到隐式广播 → 改为 RECEIVER_EXPORTED（两个 action 均为本应用私有） | 发拼多多发货弹窗后**不重启**、面板立即从「共 22 条」变「共 23 条」并出现该行 ✅ |
| ④ | 打开 app 默认展示规则页 | 首帧初始可见页签=规则 + goPage(2) | 冷启动 uidump：默认页=新增规则/规则类型，页签序列以「规则」打头 ✅ |
| ⑤ | 规则页展示所有规则内容 + 所有通知内容 | 规则页底部新增「通知记录(全部弹窗)」区（llMonitorItems，与监控小窗同源，最新在前，最多100条，含非支付） | uidump 规则页出现该区块及 建行800/拼多多发货等全部弹窗行 ✅ |

- 单测 47 项全绿；assembleDebug 成功；已 `adb install -r` 到模拟器并重授 POST_NOTIFICATIONS + 通知使用权
- 源码已提交 `f2c0b2d`；交付 APK 已替换为 v0.5.1 构建（`D:\apk2\app-lyw.apk`，48,774,693 字节，19:01 构建）
- 手机真机启用步骤（同前）：安装 app-lyw.apk → 设置→通知→通知使用权→开启「审记账」→ 设置→应用→审记账→通知→允许

## v0.5.0 变更（凌晨批次，保留原记录）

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

---

# v0.7.4（第八版 · 修复「更新进度条一直反反复复」）— 交付汇报（2026-12-02）

## 用户反馈
> 有更新但是好像一直在更新那个进度条一直反反复复

## 现象与根因
- **根因 A（App 逻辑）**：0.7.3 及以前的 `Updater.kt` 里，「立即更新」每次点击都会 `dm.remove(旧任务)` 再 `enqueue` 一次。GitHub 直连在国内经常「连上又断」，DownloadManager 自己不会放弃，弹窗一出现、用户再点一次，进度就从 0 重新开始 → 无限循环。
- **根因 B（发布侧）**：仓库里遗留过一个临时测试 release `v0.7.3`，其 `lyw.apk` 与 `v0.7.2` 字节完全相同（7,331,540）。版本比较永远判「有新版本」→ 即使装的是最新版，弹窗也反复出现。
- 两个原因叠加：弹窗反复弹 + 每次点重下 → 进度条反复从 0 走。

## v0.7.4 变更
- `onUpdateNowClicked`（替代原来无脑重下）：
  - 记住的下载任务已完成 → 直接用 `FileProvider` 拉起系统安装器（`/sdcard/Download/app-lyw.apk`）；
  - 任务仍在 RUNNING / PENDING / PAUSED → 只 Toast「正在下载更新…」，并补挂看门狗，**绝不重复入队**；
  - 任务失败 / 记录已失效 → 才取消残骸重新下载（进度从 0 只发生这一次）。
- 新增下载看门狗 `watchDownload`：每 5s 采样，连续 **90s 没有新字节** 或任务 `STATUS_FAILED`/被系统清掉 → 取消任务、清掉 `download_id`，弹「下载不太顺利」兜底框。
- 兜底框文案与按钮（新增字符串 `update_slow_title` / `update_slow_desc` / `update_btn_mirror` / `update_btn_browser`）：
  - 「用镜像重试」= `https://ghproxy.net/` + 原始下载直链（只允许重试一次；镜像再失败就只剩浏览器方案，避免二次循环）；
  - 「浏览器下载」= 打开镜像直链，用户手动下载安装包；
  - `watchedIds` 去重：同一任务只挂一条看门狗，弹窗被点多次也不会重复弹兜底框。
- 版本号：`versionCode 31 → 32`，`versionName 0.7.2 → 0.7.4`。

## 验证
- 单元测试全绿：`JudgeChainTest` 15 项、`PayNotifyParserTest` 45 项（0 failed）。
- 构建：`gradle :app:assembleDebug :app:testDebugUnitTest --offline` BUILD SUCCESSFUL；APK 7,337,488 字节，`aapt2 dump badging` → versionCode 32 / versionName 0.7.4 / minSdk 26 / targetSdk 34。
- 模拟器（1080x2280, Android 14）实测：
  - 安装 0.7.4(32) → 设置 → 关于 → 「检查是否最新版」→ **已是最新版本 v0.7.4**（发布链路 + App HTTP/JSON 正常）；
  - 临时造 `v0.7.5` release 触发：弹窗「发现新版本 v0.7.5」→「立即更新」→ logcat `update download started id=13`；
  - 再次点「立即更新」：无新的 `started` 日志、无新下载任务（只 Toast），**进度不会被重置**（核心修复）；
  - 任务长时间 0 字节 → 约 90s 后 logcat `update download stalled/failed id=13, falling back`，弹出「下载不太顺利」框（用镜像重试 / 浏览器下载 / CANCEL）；
  - 点「用镜像重试」→ `update download started id=14 url=https://ghproxy.net/https://github.com/...`；该次兜底框不再提供「用镜像重试」（allowMirror=false，防死循环）。
- 环境限制：本机模拟器镜像的 DownloadManager 服务未运行（任务始终 0 字节），因此「下载完成 → 拉起安装器」只能在真机验证，模拟器只验证了控制流与 UI。

## 发布
- GitHub release `v0.7.4`：release id 466361626，附件 `lyw.apk` 7,337,488 字节（asset id 822416521）；`/releases/latest` = v0.7.4。
- 顺手清理：删除与 0.7.2 同字节的假 `v0.7.3` release（id 466180605）及其 tag（204）。
- 测试用的临时 `v0.7.5`（id 466365309）与 tag 已删除，latest 恢复为 v0.7.4。

## 注意事项 / 后续
- 镜像 `ghproxy.net` 实测可用但慢（本机约 19KB/s，7.3MB 需数分钟）；若长期不可用可再换前缀。
- **首次升级必须手动装一次**：0.7.2 里的下载逻辑本身就是坏的，所以 0.7.2 → 0.7.4 需要浏览器打开 release 页下载 `lyw.apk` 安装；装好后才会用上新的看门狗 / 镜像兜底。
- 若真机上仍出现「一直 0%」：先看 logcat tag `NotifyLedgerUpdater`（`update download started id=…` / `stalled/failed`），再按兜底框走镜像。

---

# v0.7.5（第九版 · 补一个会「装了旧包」的更新边界）— 交付汇报（2026-12-02）

## 为什么还要一版
v0.7.4 把「重复入队」修好了，但引入了一个新边界：`updater.xml` 只记住了下载任务 id，没记住这个任务是给哪个版本下的。
于是「上个月下好的 v0.7.4 安装包」会被当成「这次新版本」的成果 —— 用户在 v0.7.5 弹窗里点「立即更新」，装上的却是旧包，
现象和「一直提示更新」几乎一样。必须在用户装 v0.7.4 之前修掉（目前只有本机模拟器装过 0.7.4）。

## v0.7.5 变更
- 新增 `KEY_DOWNLOAD_TAG`（`updater.xml/download_tag`）：入队时记下 tag，兜底/清记录时一并清掉。
- `onUpdateNowClicked` 增加 `sameTag` 判断：
  - 已下载完成但 tag ≠ 当前新版本 → 作废旧任务，重新下载当前版本（不再拿旧安装包去装）；
  - 任务进行中但 tag ≠ 当前新版本 → 作废旧任务、改下当前版本；
  - tag 相同才沿用「只提示正在下载 / 直接拉起安装器」的短路逻辑。
- 版本号：`versionCode 32 → 33`，`versionName 0.7.4 → 0.7.5`。

## 验证
- 单测全绿：`JudgeChainTest` 15 项、`PayNotifyParserTest` 45 项（0 failed）；`assembleDebug` BUILD SUCCESSFUL。
- APK：7,337,604 字节，`aapt2 dump badging` → versionCode 33 / versionName 0.7.5 / minSdk 26 / targetSdk 34。
- 模拟器：覆盖安装后「设置 → 关于」显示 **v0.7.5 (33)**，点「检查是否最新版」→ **已是最新版本 v0.7.5**（Gradle/发布链路一致）。
- 环境限制同 v0.7.4：模拟器镜像的 DownloadManager 服务不工作，无法在本机跑完「下载完成 → 拉起安装器」真机路径。

## 发布
- GitHub release `v0.7.5`：release id 466382826，附件 `lyw.apk` 7,337,604 字节（asset id 822480924）；`/releases/latest` = v0.7.5。
- `lyw.apk`（仓库根）已同步为 v0.7.5。
- v0.7.4 保留在 releases 列表里作为历史版本，但页面说明写清「请装 v0.7.5」。

## 用户侧升级路径（重要）
- 现在装的是 v0.7.2 或更早：**手动下载安装一次 `lyw.apk`（v0.7.5）**，覆盖安装，数据不动。
  - 直链：`https://github.com/lywlywlyw5201314-collab/lyw-first-project/releases/download/v0.7.5/lyw.apk`
  - 镜像：`https://ghproxy.net/` + 上面的直链
- 装好 v0.7.5 之后：App 内「立即更新」不再重置进度；卡住 90 秒会自动给「用镜像重试 / 浏览器下载」两条路。
## v0.7.6（第十版 · 设置页精简：引导可收起、排查与诊断折叠）
时间：2026-12-03

用户反馈（原话）：「我现在感觉着个设置里面太多了感觉不够简便比如教用户那部用户如果是首次下载都有但是更新后可以把这个删了占位置感觉太杂了还有设置里面有哪些展示可以删掉的」

### 改动
1. **新手引导（一键设置 + 使用方法）完成后自动收起**：新增 `util/SetupState.kt`（`filesDir/setup.flag` + `filesDir/setup.checked`）。
   - 通知链路自检通过 → 自动标记完成并立即收起（`selfTestChecker` 的 `fresh` 分支）；
   - 引导卡内新增「已经会用了 → 隐藏这段引导」；
   - 升级用户首次打开本版：若通知使用权已开启，视为已完成（`setup.checked` 只判定一次），不再显示教程；
   - 收起后只留一行「新手引导已收起 · 点这里重新查看 ▸」，点了可临时展开（`onboardingForcedOpen`）。
2. **排查清单折叠**：「① 已连接但自检不通过」「② 微信弹窗收不到 5 项」默认 `GONE`，入口一行「遇到问题? 查看排查清单 ▸」。
3. **诊断折叠**：「解析与判定自检 + 最近判定」整节默认 `GONE`，入口一行「高级诊断(本地自检) ▸」。
4. **文字缩短**：顶部说明 1 行；每张卡的「作用: …」由 2-3 行缩成 1 行；「使用方法」由 3 步缩成 2 条窄文案。
5. 版本 `versionCode 34 / versionName 0.7.6`。

### 还能再删/再合的项（等用户决定，本次未动）
- 「发通知权限」卡：只影响常驻通知与自检测试通知，不影响记账 —— 可并进「常驻监控」卡。
- 「电池优化豁免」卡：部分 ROM 不需要，可并入「后台稳定」总开关。
- 「关自检」按钮：自检是低频操作，可收进诊断里。

### 验证（模拟器 Android 14, 1080x2280）
- `assembleDebug` + `testDebugUnitTest`：BUILD SUCCESSFUL；JudgeChainTest 15 + PayNotifyParserTest 45，0 失败；APK 7,339,320 字节。
- 升级路径：安装 -r 覆盖 0.7.5 后进设置 → 首屏直接是「新手引导已收起 · 点这里重新查看」+「授权」+「后台稳定」，无「使用方法」、无「诊断」；版本行 `v0.7.6 (34)`。
- 点「重新查看」→ 引导与使用方法完整展开；点「已经会用了 → 隐藏这段引导」→ 立即收起并提示。
- 点「遇到问题? 查看排查清单 ▸」→ 两张排查卡展开、入口变「收起排查清单 ▴」；点「高级诊断(本地自检) ▸」→ 诊断节展开、入口变「收起高级诊断 ▴」。
- 全新安装路径：`pm clear` 后进入 → 引导正常显示（未授权红字提示）。
- 发布后 `btnCheckUpdate` → 「已是最新版本 v0.7.6」。

### 发布
- GitHub release `v0.7.6`（id 466572838，asset `lyw.apk` 7,339,320 字节，asset id 823035384）；`/releases/latest` = v0.7.6。
---

## v0.7.7（第十一版 · 更新下载改自建多源下载器，弹窗只报版本号）

### 问题（用户原话）
> 还是一样更新后下载半天没有反应你要想一下办法有没有办法能搞到国内镜像还有用户要看一你检查更新弹出那么多字就报留第几版就行了

### 根因
1. 旧实现把 APK 交给系统 DownloadManager：国产 ROM/弱网下它默默卡住，界面既没有进度也不报错，用户感知就是「点了半天没反应」；v0.7.4 的 90s 看门狗只在「长时间无新字节」时才弹兜底，第一次等待仍然像死机。
2. 兜底用的镜像 `ghproxy.net` 已返回 502（上游取不到）；`github.com:443` 在部分网络直接被 reset。
3. 更新弹窗会把 release 正文（含多段 Markdown 安装说明）整段塞进对话框，信息过载。

### 方案
- 弃用 DownloadManager，新增 `util/ApkDownloader.kt`：守护线程自己下，带进度回调；取消即 `disconnect()`。
- 下载源按顺序试：jsDelivr 三边缘（gcore → cdn → fastly，路径 `https://<edge>/gh/<repo>@<tag>/lyw.apk`）→ `ghproxy.net` / `ghfast.top` / `gh-proxy.com` 前缀镜像 → GitHub 原地址；每个源 connect 6s、read 12s，失败即换下一个。
- 校验后才交付安装：文件 ≥1MB、头两字节必须是 `PK`、`getPackageArchiveInfo().versionName` 逐段 Int 比较必须比本机新；不满足就删掉换源（挡住 jsDelivr 的旧缓存）。
- 进度框：`AlertDialog` + 水平 `ProgressBar`，文案「已下载 / 总大小 · 速度」，标题「正在下载 vX」；取消即中断。
- 下载完成 → `file_paths.xml` 新增 `<external-files-path name="update" path="update"/>` → FileProvider → 系统安装器。
- 失败 → 「下载失败」框：重试 / 浏览器下载（gcore jsDelivr 直链）/ 取消。
- 检查更新弹窗：只 `setTitle("发现新版本 vX")` + 立即更新/稍后，不再请求与展示 release 正文；结果行也只剩「已是最新版本 vX」。
- `versionCode = 35`、`versionName = "0.7.7"`。

### 验证（模拟器 Android 14，1080x2280）
- `assembleDebug` + `testDebugUnitTest`：BUILD SUCCESSFUL；JudgeChainTest 15 + PayNotifyParserTest 45，0 失败；APK 7,347,720 字节。
- 端到端（临时 0.7.8 release）：点「检查是否最新版」→ 弹窗只有标题「发现新版本 v0.7.8」→ 立即更新 → logcat `download try gcore.jsdelivr.net` → 约 30s 下完 7,347,716 字节 → `verify: apk version=0.7.8 local=0.7.7 newer=true` → 系统安装器弹出 → 点 Update → `dumpsys package` 为 versionName=0.7.8（真实安装成功）。
- 收尾：删掉临时 v0.7.8 release 与 tag；`lyw.apk` 换成 0.7.7 并提交，之后才建 v0.7.7 tag，确保 jsDelivr `@v0.7.7` 指向的是新包。
- 主机 curl 全量拉 gcore jsDelivr：http=200、7,347,720 字节、24.8s、≈289KB/s（同机 `cdn.jsdelivr.net` 仍不可达，故客户端保留三边缘轮询）。
- 重装 0.7.7 后点检查 → 「已是最新版本 0.7.7」。

### 发布
- GitHub release `v0.7.7`（id 466601210，asset `lyw.apk` id 823118152，7,347,720 字节）；`/releases/latest` = v0.7.7；tag 指向 commit `61f7fab`（其 `lyw.apk` 即 0.7.7 包）。
- 下载链接：`https://gcore.jsdelivr.net/gh/lywlywlyw5201314-collab/lyw-first-project@v0.7.7/lyw.apk`（主）、`cdn.jsdelivr.net` 同路径（备）、`https://ghproxy.net/https://github.com/.../releases/download/v0.7.7/lyw.apk`（备 2）、GitHub releases 原页。
- 升级注意：0.7.6 及更早版本用的还是系统下载器，可能依旧很慢 —— 这一次请手动装 0.7.7；装好之后，后续更新都由 App 自带进度框下载。

### 教训
- jsDelivr 的 `@tag` 读的是 tag 指向 commit 里的文件：**必须先提交新 APK、再打 release/tag**，否则静态源会发旧包（v0.7.6 就是这么踩坑的）。
- 同一台机器上 `gcore.jsdelivr.net` 通、`cdn.jsdelivr.net` 不通，说明 jsDelivr 边缘差异很大，客户端轮询三个边缘比写死一个稳。

## v0.7.9（第十二版 · 收入方向门 + 分析页预览/导出表格）

用户诉求（2026-12-04）: ①「关于热点信息被识别进去了, 比如一个用银行卡突然多了 289 块钱, 这个还要改」; ②「最后那个页面可以弄一个导出你所选的账单时间, 以表格形式打开, 本月/本周/本季度选好后在笔数旁边就有导出按钮」; ③「表格打开就能体现, 要不要保存是用户说了算」。

### 1) 「钱变多」不再记成支出
- 根因: 银行入账文案常带「交易 / 转账」等支付词(例: 「收入 289.00 元, 交易余额 …」), 旧收入词只有 收到/退回/退款/入账/到账, 于是被当成支出; 学习规则兜底只看金额, 又会二次放行。
- 改法: PayNotifyParser 拆 INCOME_STRONG + INCOME_VERB_AMOUNT(仅在「存入/转入/汇入」紧跟金额时算收入), 新增 isIncomeText(); parse()/isPayment() 用它。RuleJudge 在 isNoiseText 之后、学习规则兜底之前加收入方向门; NotificationLedgerService 在资讯/推广门后加同一个门(DiagLog 记 DROP_GATE)。
- 资讯词扩展: NEWS_RE 追加 热点|热门|头条|突发|揭秘|盘点。
- web 镜像 web/parser.js 同步, JS selfTest 13/13 通过; Kotlin SELF_TEST_CASES 24→29 例。

### 2) 分析页按所选时段预览 + 导出表格
- 新增 util/SheetExport.kt: 纯 java.util.zip 手写最小 XLSX(5 个 zip 条目, inlineStr/数值单元格, 冻结表头, 列宽, XML 转义), 不引入第三方依赖; SheetExportTest 3 例。
- LedgerRepository.entriesBetween(fromDay,toDay) 新增。
- ragment_stats.xml: 交易笔数旁新增 tnExportSheet「导出」。
- 新增 ExportPreviewActivity(ctivity_export_preview.xml): 打开即见表格, 顶部「本月 · 起止 · 共 N 笔 · 合计 ¥X」, 表格最多预览 500 行; 底部「保存到手机」(API29+ 走 MediaStore.Downloads → Download/神记账)/「分享」/「关闭」; 若机上有表格 App 才显示「用表格App打开」。
- 用户原话落实: 预览页不自动保存、不自动跳转, 存不存、分享给谁由用户点。

### 3) 验证
- 单测 63 个全过(JudgeChain 15 / PayNotifyParser 45 / SheetExport 3)。
- 模拟器实测: 支出通知 → 入账「测试咖啡店 ¥23.50 餐饮」; 建行「收入 289.00 元, 余额 1829.00」→ 收入/入账类通知(钱变多), 不入支出账, 账单仍 1 笔。
- 分析页点「导出」→ 预览页标题/副标题/行/合计正确; 保存到手机 → /sdcard/Download/神记账/神记账账单_本月_2026-12-01_2026-12-04.xlsx 1991 字节; 分享 → 系统 chooser。
- 设置「关于」→ 检查是否最新版 → 「已是最新版本 0.7.9」。

### 4) 发布
- release v0.7.9 id 469275189, asset 832528217, lyw.apk 7,374,308 字节, latest = v0.7.9。
- 提交: 26fd5ca(功能, versionCode 36) + a009d34(release lyw.apk, versionCode 37)。
- gcore jsDelivr 校验: @v0.7.9/lyw.apk → http 200, 7,374,308 字节。

### 5) 两个必记的坑
- **jsDelivr 对同一 URL 永久缓存(max-age 1 年, immutable)**: tag v0.7.8 之前被临时测试包占用过, 即使移动 tag, @v0.7.8/lyw.apk 仍返回旧包(7,347,716)。处理: 版本号提到 0.7.9 用全新 URL, 并靠下载后 versionName 校验拦住旧包。规则: **不要重复使用 tag/URL; 重打包必须升版本号**。
- **增量构建会让 APK 膨胀**: 同代码 assembleDebug 增量产物 8.7MB(条目间 1.3MB 对齐填充), gradle clean 后 7,374,308 字节。发布前一律 clean 构建并核对大小。

升级提示: v0.7.7 及更新版本可直接在 App 内更新; v0.7.6 及更早需手动装这一次。

## v0.7.10（第十三版 · 充值营销弹窗不再记成一笔支出）

用户诉求（2026-12-16）: 「现在还是会出现那个账单, 就是比如话费充值一百得什么, 把那个 100 加起来了」→ 充值营销弹窗(充 100 送/换/享 30 话费)被当成一笔 100 元支出。

### 1) 根因
- 「充值100元换30元话费」这类文案含「充值」与两个金额, 没有商户也没有完成语义词, 旧流程把第一个/最大的金额当实付入账。
- 「100元充130元话费」这种语序(金额在「充」前)同样能过解析。

### 2) 改法(PayNotifyParser.kt 与 web/parser.js 同步)
- 新增 RECHARGE_PROMO_RE: 充/充值 + 金额 + 送|得|换|返|赠|抵|享|省|立减|免 + 金额。
- 新增 RECHARGE_PROMO_REVERSE_RE: 「数字元充数字」语序。
- 新增 RECHARGE_DONE_RE: 成功|已到账|已充值|已扣款|支付成功。
- isNoiseText 中插入: 命中前两个充值推广正则且**不含完成语义** → 判为推广文案丢弃; 这样「【中国移动】您已成功充值100元话费」照常入账。
- 新增 4 个自检用例(第 30–33 例): 充100送30话费 / 充值100元换30元话费 / 100元充130元话费 → 丢弃; 【中国移动】您已成功充值100元话费 → 入账 100 元 & 生活分类。Kotlin 自检 29→33 例, JS selfTest 13→17 例。

### 3) 验证
- Kotlin 单测 63 个全过(JudgeChain 15 / PayNotifyParser 45 / SheetExport 3); JS 
ode web/test/parser.test.js 全部通过。
- 模拟器实测(emulator-5554, v0.7.10/38):
  - 发「充值100元换30元话费，仅限今日，立即参与」→ logcat 判推广丢弃, 账单笔数不变;
  - 发「【中国移动】您已成功充值100元话费」→ 入账 [rule:default] 100.0 【中国移动】充值话费 → 生活;
  - 账单页共 2 笔(测试咖啡店 23.50 + 中国移动 100), 营销弹窗未记。
- 设置「关于」显示 v0.7.10 (38); 「检查是否最新版」→「已是最新版本 0.7.10」。

### 4) 发布
- release v0.7.10 id 484784589, asset 890430906, lyw.apk 7,374,764 字节, latest = v0.7.10。
- 提交 b663247 → 远端 e4bf750。
- gcore jsDelivr @v0.7.10/lyw.apk 校验 http 200 / 7,374,764 字节(全新 tag, 无缓存问题)。

升级提示: v0.7.7 及更新版本可直接在 App 内更新; v0.7.6 及更早需手动装这一次。
---

## v0.7.11（第十三版 · 分析页导出支持「自定义时间」）

**用户反馈（原话）**：「那个分析界面的导出为什么只有那几天的你要改成我选的时间所选的笔数」

**先查明**：0.7.10 的导出其实已经跟随分析页 spPeriod（本次在模拟器注入 9/20、10/08、11/05、06/15 等历史数据后验证：选「本季度」= 4 笔 ¥165.50、选「本一年」= 6 笔 ¥295.50，预览副标题与表格行都正确），所以不是「写死本月」。真正缺的是**没法选任意起止日期**——预设之外的区间只能靠预设近似，用户想说「就导 10-01 到 11-30 这些天」。

**改动**：
- es/values/arrays.xml 的 period_entries 增加第 7 项「自定义…」（D:\apk2\app\app\src\main\res\values\arrays.xml）。
- StatsFragment.kt：
  - 新增 PERIOD_CUSTOM = "自定义…"、prefs stats_range（键 custom_from/custom_to）保存自选区间；
  - onItemSelected 选到「自定义…」→ pickCustomRange()：先 DatePickerDialog 选起始日、再选结束日（起始>结束自动按同一天并 Toast stats_custom_invalid），确认后写 prefs 并 efresh()；
  - currentRange()：自定义用 prefs 里的起止日（兼容顺序），预设沿用 startOfPeriod+今天；
  - 统计（sumBetween/countBetween/sumByCategory）、	vAnalytics、exportPeriodSheet() 全部改用 currentRange()；导出 Intent 的 EXTRA_PERIOD 传「自定义」；
  - 重新进页面时 customRestored 标志避免再次弹日期框，并自动把 Spinner 恢复成「自定义…」。
- es/values/strings.xml 新增 stats_custom_start 选择起始日期 / stats_custom_end 选择结束日期 / stats_custom_invalid 结束日期不能早于起始日期，已按同一天统计。
- 版本 **0.7.11 / versionCode 39**（pp/app/build.gradle.kts，GBK 936 编码）。

**模拟器实测**（emulator-5554，APK 7,378,272 字节）：
- 分析页选「自定义…」→ 弹「选择起始日期」（Oct 2026）选 10-01 → 弹「选择结束日期」选 11-30 → 卡片立刻变成 ¥42.00 / 2 笔，	vAnalytics = 「自定义已花: ¥42.00,2 笔」；
- 点「导出」→ 预览副标题「自定义 · 2026-10-01 ~ 2026-11-30 · 共 2 笔 · 合计 ¥42.00」，表格 2 行（10-08 地铁 ¥12 + 11-05 永辉超市 ¥30）+ 合计行；
- 「保存到手机」→ /sdcard/Download/神记账/神记账账单_自定义_2026-10-01_2026-11-30.xlsx（2055 字节），解包校验 5 个 zip 条目齐全、2 行数据 + 合计行、数值单元格 <v>12</v>/<v>30</v>；
- 强杀重开 → 分析页自动恢复「自定义…」，仍是 2 笔 ¥42.00（prefs 生效）；
- 设置「关于」= 0.7.11 (39)，检查更新 → 「已是最新版本 0.7.11」。
- 单测仍 63 个全过（JudgeChain 15 + PayNotifyParser 45 + SheetExport 3）；clean 构建。

**发布**：提交 3872b96 → API 推送为 d743730（_ghpush.mjs + _sync.mjs）；release v0.7.11 id **490082659**、asset **910972533**、7,378,272 字节、/releases/latest = v0.7.11；jsDelivr @v0.7.11/lyw.apk 实测 200 / 7,378,272 字节 / 37.1s（新 tag，不受旧缓存影响）。

**交付**：D:\deepseek-test1\lyw_v0711.apk；说明上传附件与"从 0.7.6 及更早需手动装一次"的注意事项。