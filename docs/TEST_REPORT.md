# LocalLedger 1.0.0-rc29 测试报告

日期：2026-12-03。本版缩小胶囊尺寸并将显示时间设为两秒；尚无目标设备可见性实测。

## rc27 本次实跑结果

- 本次重新运行全量套件：**2452 项断言、场景及架构检查通过，0 失败、无跳过**；不是设备试验次数。
- 原支付解析、采集、账本、固定文案与诊断回归：2277 项；`CapsuleRuntimeTest`：74 项；Shell：6 场景；隐私隔离和看门狗：8 项；迷你胶囊外观/时长及独立退出：12 项；WebUI 契约：75 项。
- 新增两秒退出故障注入：将真实到期线程代码体编译到主机 Android Process stub，以缩短的主机时间验证主线程阻塞时仍独立退出；**不是 Android 实机显示两秒的测量**。
- 完整源码 API35 编译、D8 min-api34、ZIP/DEX 完整性、版本一致性、Shell/JS 语法及源码解压重建证据见 `rc27-release-verification.txt`。只有全部检查通过才发布；该日志与最终源码一同封包。
- 与 rc26 加固源码逐字对比确认支付解析、采集、账本存储和字体初始化文件未改。

## rc27 改动检查

- `CapsuleLayout`：宽度根据 rc26 实际布局值缩为三分之一；高度 26dp；显示时长 2000ms。
- `CapsuleMain`：固定短标题居中绘制；到期独立终止，保留会话检查与最大寿命保护。
- WebUI：强制纯白浅色主题。系统栏颜色由宿主管理器决定，页面色仅与之匹配。
- 付款解析、采集规则、账本格式与账本数据不修改。

## 尚未验证

目标 ROM 的 Root SurfaceControl 实际显示、用户目视可见性及真实支付采集均未验证。缓冲事务提交不能代替设备显示验证；无需为测试额外付款。

---

## 以下为 rc26 及更早历史报告（不是本次测试结论）

### LocalLedger 1.0.0-rc26 测试报告

## rc26 本次实跑（不是沿用旧报告）

- 原解析/采集/账本/文案/诊断测试：2277 项断言通过。
- `CapsuleRuntimeTest`：73 项通过，含惰性字体初始化、结果协议、锁屏/息屏/非主用户 gate、竖横屏几何及无效参数、公开提示模式白名单、任意原始文案拒绝及无金额文案。纯 JDK fixture，不运行 SurfaceFlinger。
- `capsule_isolation_test.py`：8 项通过。其中 7 项为源码架构约束，1 项把真实看门狗代码体编译到 Android Process stub，注入持有日志类锁/模拟 fsync 卡住，验证仍会硬退出；不是设备杀进程实测。
- WebUI 契约：73 项通过，含最近自检与常驻诊断分开保留、首帧提交不等于可见、失败/超时细节、振动未知不伪造。
- Shell：status 只读 2 个场景；notifytest 4 个场景，含提交结果、无输出、超时及并发输出隔离。假 app_process 不会创建 Android 图层。
- 合计 **2437 项断言/场景/架构检查通过，0 失败、无跳过**（2277 + 73 + 8 + 73 + 6）。不是 2437 次设备试验；其中静态检查与模拟场景已在上方单列。
- 全部源码使用 API35 android.jar 编译通过；D8 `--min-api 34` 成功。只有既有 deprecated API 的 javac 提示。
- 最终归档与源码解压重建检查见 `rc26-release-verification.txt`：ZIP 完整性、DEX 长度/SHA-1/Adler32、关键类与版本、模块与源码逐项对应、源码解压全测和模块字节一致重建。

## 修复范围与依据

- 上一轮用户截图实际阻断为 `ADD_VIEW IllegalStateException Unknown pid=… uid=2000`。AOSP Android16 `Session` 构造函数会查询窗口进程表，未找到就抛该错误；字体初始化不能解决此处。
- 本版彻底移除胶囊 WindowManager.addView/ViewRootImpl 链路及 su-to-Shell staging，使用 Root SurfaceControl.Builder + BLASTBufferQueue，合并首缓冲与位置/层级/可见性事务，等提交回调才报告 SHOWN。
- 模块不伪造系统进程登记、不安装 APK、不修改 SELinux/AppOps、不读支付私有数据库。亮屏、未锁屏、主用户才显示；约 6 秒后收起，会话或方向变化退出，另有 14 秒进程寿命限制。
- 保留 rc25 字体初始化。对比 rc25 源码确认 PaymentParser、ScreenCollector、SafeCollector、SessionGate、Stores、LedgerStore、FileLedgerStore、SafeFiles、Csv、NotifyText 均未修改。RootMain 只改版本与通知自检调用（改为固定 TEST 模式）。
- 会话撤销存在非原子竞态，独立图层只接收 BOOKED/REVIEW/MIXED/TEST 固定模式，不传入、不绘制金额/商户/笔数/原始交易文本，详情只留在账本。14 秒硬退出先直接 kill 自身，不做日志/fsync/cleanup；结果只写首次终态，避免消费后重建文件。
- 最新一次通知自检与常驻状态分开显示。Shell 输出文件按 PID 隔离并预打开；父控制器超时时只回收直接启动的测试 PID。

官方核验源码（Android16 分支，核验于 2026-12-03）：
- https://github.com/aosp-mirror/platform_frameworks_base/blob/android16-release/services/core/java/com/android/server/wm/Session.java
- https://github.com/aosp-mirror/platform_frameworks_base/blob/android16-release/core/java/android/view/SurfaceControl.java
- https://github.com/aosp-mirror/platform_frameworks_base/blob/android16-release/graphics/java/android/graphics/BLASTBufferQueue.java

## 尚未验证，不能据此承诺

未在目标设备安装、未调用设备 Root、未验证管理器真实桥接或图层肉眼可见性。SHOWN 仅表示合成器事务已提交，不是屏幕呈现证据；ROM 权限/隐藏 API/合成策略仍有兼容风险。会话轮询不是锁屏瞬时原子隔离，不能承诺零毫秒撤销。没有真实付款试验，不能声称记账漏记已解决。

覆盖安装保留账本，先导出 CSV。用 README 所述内置“发送测试通知”验收，不写测试账、不需要付款。

---

## 以下为 rc25 及更早历史报告（不是本版验收结果）

### LocalLedger 1.0.0-rc25 测试报告

日期：2026-12-03

## rc25 本次实跑结果

- 原解析/采集/账本/文案/诊断测试：2277 项断言通过。
- `CapsuleRuntimeTest`：24 项通过（模拟未绑定 Application 的惰性字体，完整初始化、重复初始化、半初始化、异常链、结果格式、等长度旧 payload 内容变化）。这是纯 JDK fixture，不等价于 Android 真机字体引擎验证。
- WebUI 契约：66 项通过，含首帧文案、失败阶段、超时详情、不伪造振动。
- Shell status 只读回归：2 个场景通过；Shell `notifytest`：3 个场景通过（首帧结果、子进程无输出、超时未知振动）。使用隔离的假 app_process，不启动实际 Android 进程。
- 合计：**2372 项断言/场景通过，0 失败**。其中原逻辑 2277、胶囊 24、WebUI 66、Shell 5。
- Java 全源码使用 API 35 android.jar 编译通过；D8 `--min-api 34` 通过，无之前高于 D8 支持版本的 min-api 警告；只有既有 deprecated API 的 javac 提示。
- 模块 ZIP 包含非空 `ledger.jar/classes.dex`；源码包排除构建依赖、二进制 payload、缓存、账本、私钥。
- 与上传的 rc24 逐文件比较：PaymentParser、ScreenCollector、SafeCollector、SessionGate、Stores、LedgerStore、FileLedgerStore 等采集/识别/数据代码未改；RootMain 仅版本、通知自检等待预算和相关注释变更。

## 修复依据与范围

1. AOSP Android 16 `Typeface.createFromFile(File)` 经 `Builder.build()` 调用 `CustomFallbackBuilder.build()`；后者会解引用 `getSystemDefaultTypeface(...).native_instance`。因此 rc24 所称“createFromFile 完全绕过系统 font map”不成立。
2. 框架 `loadPreinstalledSystemFontMap()` 通过 `setSystemFontMap(Map)` 同时填充默认 face、公开 DEFAULT 常量和 sDefaults；本版在 Context/View/Paint 前执行并校验，不手动给 final 字段赋值。
3. `wm.addView()` 后的异步遍历可能失败；改为第一次 onDraw 文本绘制完成后报告 `SHOWN ..._FRAME`。后续 ROM 合成/遮挡仍不能凭此证明可见。
4. 子进程等待 1.2s 改为协调的 5.2s；自检 6.5s、Shell 约8s。TIMEOUT 不计入永久失败熔断；明确失败才计数。
5. staging 不再按“文件长度相同”跳过更新；按 SHA-256 内容比较，临时文件原子发布；请求 UUID 结果隔离，Shell UID 校验和 su 语法失败回退。
6. 修正“悬浮窗无需权限”“HandlerThread 一定绕过输入法检查”等未经证实的源码注释。仍使用已有 Shell 权限，不修改 AppOps/SELinux/设备设置。

官方核验源码：
- https://github.com/aosp-mirror/platform_frameworks_base/blob/android16-release/graphics/java/android/graphics/Typeface.java
- https://github.com/aosp-mirror/platform_frameworks_base/blob/android16-release/core/java/android/view/WindowManagerImpl.java
- https://github.com/aosp-mirror/platform_frameworks_base/blob/android16-release/core/java/android/view/inputmethod/InputMethodManager.java
- https://github.com/aosp-mirror/platform_frameworks_base/blob/android16-release/packages/Shell/AndroidManifest.xml

## 尚未验证（重要）

未在用户目标设备安装、未执行 Root/管理器桥接/真实悬浮窗渲染，未进行真实付款。未知具体 ROM 是否允许该 Shell overlay，也未验证升级后的后台子进程生命周期。离线通过不能声称用户的胶囊已经可见，更不能声称已解决此前漏记。使用 README 内置通知自检即可继续验证，无需额外付款。

---

## rc24 原报告（历史，非本次测试结论）

以下沿用上传源码中的原始记录，历史总数和旧方案结论不作为 rc25 验收依据。

原报告日期：2026-12-02

## 自动化结果

| 项目 | 结果 |
|---|---:|
| PaymentParserTest | 1003 passed / 0 failed |
| PaymentParserNewFormatsTest | 165 passed / 0 failed |
| PaymentParserPendingTransferTest | 239 passed / 0 failed |
| PaymentParserPromotionTest | 685 passed / 0 failed |
| AlipayServiceCardsTest | 21 passed / 0 failed（新增截图原文：拼多多服务消息列表 4 张卡 + 统计区不入账） |
| AlipaySuccessPageTest | 12 passed / 0 failed |
| TransferPagesTest | 22 passed / 0 failed（重复标题、成功行在待确认下方、「支付奖励」广告区） |
| NotifyTextTest | 23 assertions passed（新增收起态胶囊短文本，含 7 字上限校验） |
| SafeCollectorTest | 26 assertions passed（可见输入框跳过，不判整页失败） |
| ScreenCollectorTest | 22 assertions passed（新增聊天 Activity 与结果页证据判定） |
| CoreTest | 18 assertions passed |
| DiagnosticCodesTest | 5 assertions passed |
| FileLedgerStoreTest | 31 assertions passed（去重、墓碑、待确认、导出、重开） |
| StoresTest | 5 assertions passed（SQLite 不可用时的文件后端回退） |
| WebUI 契约测试（`node tests/webui_contract_test.js`） | 62 passed（阶段文案映射 + 流体云状态呈现） |
| Shell-only status regression | 2 passed |
| DEX 编译（`--min-api 34`）与模块 ZIP | passed；`ledger.jar` 存在且非空，`WindowManager` / `GradientDrawable` / `addView` / `SHOWN` / `capsule` 均已进 DEX |

总计：**2277 项解析器/采集器/账本断言 + 58 项状态与前端契约断言通过，0 失败**。

## 已覆盖

- 微信/支付宝成功页、付款/转账、待对方确认收款、订单号和重复识别。
- 支付宝“支付有礼”尾区与实际交易核心的隔离；促销金额不会成为入账金额。
- 退款、失败、转入、收入、聊天、跨包节点、重复成功、多金额和外国币种的拒绝或待确认。
- `isAccessibilityDataSensitive`、password、editable、foreign package、深度/节点数/文本长度上限。
- Root-only 持久目录、符号链接拒绝、SQLite 事务、去重墓碑、候选确认、CSV 转义和表格公式注入防护。
- 本版新增启动诊断隔离测试，确认仅写入有界状态码/异常类别，不将异常消息序列化。
- rc12 的 `notifytest` 命令、通知渠道与 Toast 兜底已编译进 DEX 并做字符串校验；Toast 与通知的真实可见性只能在目标设备上验证，自动化测试不能替代。自动化测试不等价于设备上的 Root/SELinux/UI 兼容性验证。

## 尚未完成的验收

- `bootcheck` 的 Java 代码路径已由 DEX 编译和接口回归覆盖，但尚未在目标设备执行；其执行需要一次真实管理器 Root 桥接调用。
- `bootcheck` 只检查系统上下文、Power/Keyguard 服务与当前用户方法查找；成功不代表 UiAutomation 可连接或支付页面可读取。
- 未在用户手机上安装模块或执行 Root 命令。
- 没有真实付款，也没有读取微信/支付宝私有数据库或私有文件。
- 没有在目标 SukiSU/KernelSU WebUI 中验证真实 `window.ksu.exec` 回调。
- 没有在目标 ROM 上验证 UiAutomation 注册、SELinux、节点可见性和长期运行。
- 因此不能宣称已经解决该设备的漏记；模块会把不兼容显示为固定错误并安全退出。

- rc15 的采集端修复（`activeRoot` 空值重试、事件驱动扫描、前缀匹配）依赖 Android 运行时，无法在纯 JDK 环境单测；已通过 DEX 字符串校验和全量回归确认未破坏解析/拦截/去重路径。真机需按 README 的「停在结果页 3 秒后刷新诊断」步骤验证「最近读到窗口」。

- rc16 的流体云胶囊依赖 Android 16 Live Updates，API 36 方法通过反射调用（`setShortCriticalText` / `canPostPromotedNotifications`），已校验字符串进入 DEX。真实升格只能在目标设备验证：诊断页「记账通知」的流体云状态会给出系统资格结论。

- rc24：修复测试卡死（删除 10s sleep、报告窗口收窄、control.sh 加 8s 轮询上限）；胶囊改为纯 Canvas 自绘 + Typeface.createFromFile()；新增连续 3 次失败熔断。
- rc23：修复 Typeface 未初始化——反射安装 `SystemFonts` 字体表并补齐 `sDefaults`，避免 TextView attach 时的 `Typeface.mStyle` NPE。
- rc22：定位并修复 `IllegalStateException(No InputMethodManager...)`——`addView` 在 main Looper 上触发 `InputMethodManager.getInstance()`；改为 HandlerThread 上绘制；胶囊只在 shell 子进程渲染；诊断输出完整 message；WebUI 修文案重复并加沉浸式状态栏配置。
- rc21：修复 addView 的 IllegalStateException（同一 View 反复添加）；每次尝试新建 View；WindowManager 显式绑定默认 display；诊断输出完整异常 message；新增 CapsuleMain shell 子进程兜底（su 2000 + com.android.shell 的 SYSTEM_ALERT_WINDOW）。
- rc20：取消通知栏通知，改沉浸式状态栏胶囊；删除通知/Toast 全链路；胶囊优先 TYPE_TOAST(2005) 无需权限，多类型兜底并逐层上报异常名；停留 7 秒；attach() 不再依赖通知服务。
- rc19：修复屏幕提示失败（SecurityException）——`Toast.addCallback()` 在 API 30+ 后台无窗口进程抛异常，吞掉了 `toast.show()`；现隔离 callback 并保证 show() 执行，提示顶部居中。
- rc18 胶囊改用系统级窗口（STATUS_BAR_PANEL / SYSTEM_ALERT / SYSTEM_OVERLAY）+ 锁屏标志 + 12 秒停留 + 测试进程驻留 8 秒；层级与可见性只能在真机验证，诊断行上报最终类型或每层异常名。
- rc17 放弃流体云（应用白名单 + API 36 反射在真机报 NoSuchMethodException），改为 WindowManager 自绘胶囊。悬浮窗的真实可见性只能在目标设备验证：诊断页「记账通知」的胶囊状态会给出「已显示 / 显示失败（异常名）」结论。旧的流体云状态 token 保留兼容渲染。
