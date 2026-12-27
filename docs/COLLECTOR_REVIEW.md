# LocalLedger Root UiAutomation 纯模块采集复核

> 核验范围：Android 16（AOSP `android16-release`）、Root `app_process`/Java 反射、SukiSU/KernelSU 兼容路径。未在手机上安装模块、执行 root 命令或读取任何应用私有数据。资料核验时间：2026-12-01。

## 给父代理的短结论

**技术上可做“尽力而为”的纯模块采集，但不能把它当成稳定、官方支持的无障碍服务，也不能承诺支付页或任何敏感内容可得。** 现有 probe 的核心 flags 在 AOSP Android 16 中仍是有效值：`FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES=1`、`FLAG_NOT_ACCESSIBILITY_TOOL=4`；二者合用会请求 UiAutomation 不压制已有/新无障碍服务，并将 `isAccessibilityTool` 置为 false。前提是注册调用的实际 SELinux 域/UID 被系统授予 `RETRIEVE_WINDOW_CONTENT`；**UID 0 本身不是 Android 权限或 SELinux 的通行证**，所以 root `app_process` 在某些 SukiSU 配置上可能在 Binder 注册、节点交互或类加载处失败。

建议：可以继续做模块原型，但默认“不可用即安全退出”，不得放宽 SELinux、不得模拟残障服务、不得读取/持久化 editable/password/sensitive 文本。只在屏幕 interactive 且设备未锁定时，以白名单包名和窗口校验读取有限的非敏感文本；采用 `getRootInActiveWindow(0)` 和 `getChild(i, 0)`，限制节点数/深度/耗时，不执行 action、不注入输入、不截图。守护进程使用 Binder 死亡/异常重连和退避，停止时必定 `disconnect()`。APK 不需要，但这是依赖隐藏 API、内部权限和厂商 SELinux 的脆弱方案，必须提供“不可采集”状态而不是降级到读取应用私有数据。

## 1. AOSP API 与 flags

已直接核对 Android 16 和 Android 15 AOSP 源码：

* `UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES = 0x00000001`。AOSP 文档写明：已有 accessibility services 继续运行，新的也可以启动。
* `UiAutomation.FLAG_DONT_USE_ACCESSIBILITY = 0x00000002` 是另一种模式；**不要使用**，否则不会注册/使用无障碍树，不能满足本采集目标。
* `UiAutomation.FLAG_NOT_ACCESSIBILITY_TOOL = 0x00000004`。该标志在 Android 16 为 `@TestApi` 且 `@hide`，用途是让自动化连接的 `AccessibilityServiceInfo.isAccessibilityTool()` 为 false。它不是普通 SDK 稳定公开 API。
* `connectWithTimeout(int,long)`、`UiAutomation(Looper,IUiAutomationConnection)`、`IUiAutomationConnection` 和 `UiAutomationConnection` 均属隐藏/内部接口；反射能否通过取决于运行时 hidden-API 策略、类路径和厂商构建，不应视作 Android 公共兼容承诺。
* AOSP 的 `UiAutomationConnection.registerUiTestAutomationService()` 为连接创建带有 `CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT` 等能力的 UiTestAutomation 服务；这仍是系统自动化注册，不是用户在设置中启用的残障辅助服务。必须对外明确“不伪装无障碍/残障服务”。

现有 `flags = 4 | 1` 与 Android 16 AOSP 定义一致；`10000L` 作为连接超时属于调用方策略，不是系统保证。连接失败、超时、`SecurityException`、`IllegalStateException` 均应视为正常的“不支持”结果并退避，不应循环高速重试。

## 2. 权限、UID、SELinux 与冲突

Android 16 的 Binder 接口定义给 `registerUiTestAutomationService` 标注了 `@EnforcePermission("RETRIEVE_WINDOW_CONTENT")`。`UiAutomationConnection` 保存连接时的 `Binder.getCallingUid()`；后续高权限调用只信任拥有者 UID、system UID 或 UID 0。但这两点不能合并理解为“root 自动拥有所有权限”：

1. UID 0 可以通过连接对象的部分调用者检查；
2. 注册入口仍有 Android 权限检查；
3. SELinux 还会按进程域限制 Binder 调用、服务访问和文件访问；
4. root `app_process` 的 UID、进程域、环境和 `su` 实现由 SukiSU/ROM 决定，AOSP 源码不能证明每个设备都能注册。

因此上线前只允许做设备侧显式兼容探测（不读取目标应用私有数据）：记录 `id`/`id -Z`、连接阶段错误码和必要的 `logcat`/审计摘要，不输出 token 或隐私内容。不得用 `setenforce 0`、全局 permissive、广泛 `allow` 规则、修改系统 sepolicy 或 hook AccessibilityManager 来“修通”。若原生域拒绝，应报告“不兼容”，而不是放宽安全策略。

UiAutomation 是系统级单例资源：AOSP `UiAutomationManager` 在同一时刻只允许一个 UiAutomation 注册；已有测试自动化占用时可能抛 `IllegalStateException`。模块不能保证与正在运行的 instrumentation/UI test 同时存在。

### 是否会压制旧 AccessibilityService

这里的 flags 选择是正确方向。AOSP `UiAutomationManager.suppressingAccessibilityServicesLocked()` 的条件是：UiAutomation 正在使用 accessibility 子系统（或未使用该子系统）**且没有** `FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES`。因此传入 `1` 后，正常路径不会因本连接把旧服务移除，也允许新服务启动；AMS 在更新服务列表、输入过滤器和相关状态时都检查该 suppression 条件。

但应保留以下限定：

* `isAccessibilityTool=false` 不等于“完全没有系统影响”；连接仍是系统 UiTestAutomation，可能与另一自动化连接竞争，且会接收/查询无障碍框架资源。
* AOSP 生成的 UiAutomation service info 默认事件掩码很宽，模块应在可行时把事件接收需求降到最小，避免长期守护造成事件负载；本采集主要轮询根节点，不需要注入输入或监听全部事件。
* 不要调用 `FLAG_DONT_USE_ACCESSIBILITY`，也不要自行改写无障碍设置。即便旧服务不会被压制，厂商实现仍可能有未知差异，必须在目标 ROM 上做回归测试。

## 3. 非敏感采集边界

“有 root”不代表可以、应该或能够读出敏感 UI。Android 16 的 `View`/`AccessibilityNodeInfo` 仍有数据敏感性边界：

* `AccessibilityNodeInfo.isAccessibilityDataSensitive()` 对应 `View.isAccessibilityDataSensitive()`；View 文档明确说明，某些敏感数据只允许 `isAccessibilityTool=true` 的服务交互。
* AOSP View 文档还列出 `filterTouchesWhenObscured`、敏感父 View 等禁止非 tool 服务交互的情形。节点能否返回、返回哪些字段和可否交互取决于应用、窗口和系统路径，不能据此保证文本完整。
* `AccessibilityNodeInfo.isPassword()` 是必须拦截的明确标志。`isEditable()` 也必须拦截；同时拦截 `isAccessibilityDataSensitive()`、未知/异常节点、密码类/输入类 className 和明显凭据/验证码字段。
* 读取前先检查节点元数据，不能先把 `getText()`/`getContentDescription()` 写入日志再过滤。默认只保留经过包名、窗口、节点标志和业务解析器共同允许的短文本；不持久化原始树、content description、viewId、bounds 或截图。
* “非敏感”只是本模块的保守过滤结果，不是支付应用的安全承诺；微信/支付宝可能使用自绘、WebView、远程渲染、动态/加密文本，返回 null、空树或不完整树均属预期。

旧 probe 的 `isAccessibilityTool` 双重验证应保留，并在注册后再次取得 service info 验证为 false；若验证失败，立即断开，不继续扫描。该验证是身份约束，不是敏感内容授权。

## 4. 根节点、子节点、缓存与预取

Android 16 `UiAutomation.getRootInActiveWindow(int)` 接受 `AccessibilityNodeInfo` 预取策略；`AccessibilityNodeInfo.getChild(int, int)` 也接受策略。AOSP 定义中：

* `0` 表示不请求额外的 ancestors/siblings/descendants 预取；这是本用例比默认 hybrid 更保守的选择。
* 默认的 `getRootInActiveWindow()` 使用 hybrid 预取；不要使用默认无参版本。
* AOSP Android 16 定义了 `MAX_NUMBER_OF_PREFETCHED_NODES = 50`，并限制互斥的 descendants 策略组合。即使调用 `0`，单次远程节点请求仍然会返回所请求节点的可见元数据，不能当作隐私隔离。
* `getChild(i, 0)` 是比无参 `getChild(i)` 更合适的实现；仍须限制 `childCount`、最大深度、最大节点数、单轮截止时间，防止恶意/异常树造成 Binder 和内存压力。
* 不要把 `AccessibilityNodeInfo` 跨轮次长期缓存；窗口变化、服务断线或节点失效后应丢弃整棵树。只复制允许字段的短生命周期值，扫描结束清空引用。不要调用任何 action、focus、click、setText、gesture 或 input API。

建议扫描顺序：连接状态检查 → `PowerManager.isInteractive()` → `KeyguardManager.isKeyguardLocked()`/必要时 `isDeviceLocked()` → 获取根 → 根 packageName 精确白名单 → 根敏感/输入标志检查 → 有界 DFS/BFS，逐节点先检查标志再读取允许文本 → 丢弃整棵节点树。包名为空、与目标不符、窗口在锁屏/系统界面或根为 null 时跳过。

## 5. 屏幕熄灭、锁屏与生命周期

屏幕熄灭或锁屏时不要唤醒设备、解锁、注入输入或尝试绕过 keyguard。使用 `PowerManager.isInteractive()` 和 `KeyguardManager.isKeyguardLocked()`；设备凭据锁定状态可再用 `isDeviceLocked()` 作保守判断。任一状态不满足时，跳过本轮并等待有限退避。锁屏界面自身即使出现节点，也不能当作微信/支付宝内容。

守护进程应：

1. 在独立线程/Looper 上创建连接，避免阻塞服务主线程；
2. 对 connect 超时、Binder 异常、`RemoteException`、空根和服务死亡分别计数；
3. 连接建立后设置 Binder death/异常处理，断线时清空所有 node 引用；
4. 在退出、信号处理、异常 finally 中尽力调用 `disconnect()`，并停止回调线程；
5. 采用指数退避和上限（例如秒级到分钟级），连续失败后暂停，不能无限 fork/重启刷日志；
6. 与另一 UiAutomation/系统测试冲突时等待而非抢占；
7. 只写最小运行状态和非敏感统计，账本文件使用 root 所有者、目录 `0700`、文件至少 `0600`，避免把数据放到任何目标 APK 私有目录。

## 6. 纯模块与 SukiSU/KernelSU 部署

KernelSU 官方模块指南明确模块目录为 `/data/adb/modules/<module-id>`，常见脚本包括 `post-fs-data.sh`、`post-mount.sh`、`service.sh`（late-start service）和 `boot-completed.sh`。对长期 Java 守护，使用 `service.sh`/boot-completed 时机比 `post-fs-data.sh` 合适，因为 framework/accessibility 服务已经更可能就绪；启动脚本应 `exec` 一个受控守护并正确重定向日志，不能在早期启动阶段阻塞开机。

推荐结构与原则：

* 模块自身静态文件放 `/data/adb/modules/localledger/`；运行数据、PID、状态和账本放受限的独立目录（例如 `/data/adb/localledger/`，具体挂载/标签以设备实际结果为准），不改 `/system`，因此不需要 metamodule。
* 安装脚本只做校验、权限设置和启动；不要偷偷改无障碍设置，不要安装 APK，不要把模块伪装成 AccessibilityService XML。
* 守护可执行文件仅支持目标 ABI（当前 KernelSU 官方说明重点支持 `arm64-v8a`/`x86_64`）；启动前校验架构、文件 owner/mode 和 SELinux 上下文。
* 不建议新增或放宽 sepolicy。若 SukiSU/ROM 的域阻止 `app_process` 访问 `accessibility`/`window` Binder，保守失败；任何设备特定 allow 规则都必须由维护者审计、最小化并单独 opt-in，不能默认全局放开。
* SukiSU 是具体 fork/发行版，本文未能从 AOSP 推导其每个版本的模块挂载、root 域和策略行为；应把“模块目录与脚本兼容”视为 KernelSU 风格的经验，不视为 SukiSU 版本承诺。安装前确认目标 SukiSU 管理器实际支持 `/data/adb/modules`、`service.sh`、当前 ABI 和其 App Profile/root 限制。

### 不应做的事

* 不访问 `/data/data/<微信或支付宝>`、数据库、私有文件、进程内存或加密密钥；
* 不把 `su`、SELinux permissive、系统签名权限或隐藏 API 当成可读取敏感内容的理由；
* 不安装 APK、无障碍服务声明或辅助功能配置以绕过用户授权；
* 不通过 `screencap`、输入注入、解锁或覆盖层扩大采集范围；
* 不以“支付成功/支付密码/验证码必须采到”为守护重试条件。

## 7. D8、API 级别和 Android 16 运行

D8 是构建期 class-to-dex 工具；`--min-api` 是生成 dex 时声明/适配的最低运行 API，不是 Android 16 的“连接权限开关”，也不会把隐藏 API 变成公开 API。

建议编译策略：

* 以 API 36 的 `android.jar`/平台 stubs 编译，隐藏类通过受控 stubs 或反射隔离；不要把 Android 16 私有实现当作公共 SDK。
* 若产品只承诺 Android 16，`--min-api 36` 可以使用，但没有必要仅因运行在 Android 16 就强制这样设置。
* 若希望同一 dex 在 Android 15（API 35）或更老设备试运行，选择 `--min-api 35` 或 `26` 取决于实际支持下限；`--min-api 26` 不能保证隐藏 UiAutomation 连接在旧 ROM 上存在，只能表示 dex 层面允许该下限，并要求所有高版本调用做版本/反射保护。
* 对本项目更实用的是：`min-api 26`（若确实要覆盖 API 26+）或 `35`（若只覆盖 Android 15/16），运行时检测 `Build.VERSION.SDK_INT`、所需方法/字段和连接权限；Android 16 运行这两种 dex 没有“必须 min-api 36”的要求。
* API 36 特有方法（例如某些敏感性字段）应通过版本分支/反射获取，缺失则按敏感/不可用处理，而不是退回读取文本。

## 8. 最小安全验收清单

- [ ] `flags == 1 | 4`，且运行后 `isAccessibilityTool() == false`；失败即退出。
- [ ] `FLAG_DONT_USE_ACCESSIBILITY` 未设置；不修改系统无障碍设置。
- [ ] 设备侧确认连接调用权限和 SELinux 域；不使用 permissive 或广泛 allow。
- [ ] AOSP/ROM 上已有 AccessibilityService 在连接前后仍运行；无障碍设置、输入过滤器、TalkBack/旧服务回归通过。
- [ ] 同时启动 instrumentation/UI test 时能优雅等待单例冲突。
- [ ] 仅白名单包名；根/每个节点先做敏感、password、editable 和 className 检查。
- [ ] 只调用 `getRootInActiveWindow(0)`、`getChild(i, 0)`；有深度、节点、文本长度和时间上限；不 action、不注入、不截图。
- [ ] interactive 且未锁屏才扫描；熄屏/锁屏只跳过，不唤醒/解锁。
- [ ] 断线、系统重启、进程被杀、权限拒绝均能退避、清缓存、断开和恢复；不无限重启。
- [ ] 账本、日志和 PID 使用最小权限；日志不含原始树、password、editable、sensitive 或 token。
- [ ] 明确产品文案：结果可能为空或不完整，不保证微信/支付宝/支付页可得。

## 关键可信来源

### AOSP Android 16

1. `UiAutomation`（flags、隐藏 API、连接/断开、根节点）：
   https://android.googlesource.com/platform/frameworks/base/+/android16-release/core/java/android/app/UiAutomation.java
2. `UiAutomationConnection`（调用 UID、注册、`RETRIEVE_WINDOW_CONTENT` 路径、非 tool 标识、root 信任检查）：
   https://android.googlesource.com/platform/frameworks/base/+/android16-release/core/java/android/app/UiAutomationConnection.java
3. `UiAutomationManager`（单例、suppression 判定、owner death）：
   https://android.googlesource.com/platform/frameworks/base/+/android16-release/services/accessibility/java/com/android/server/accessibility/UiAutomationManager.java
4. `AccessibilityManagerService`（注册、服务列表和输入过滤器受 suppression 影响）：
   https://android.googlesource.com/platform/frameworks/base/+/android16-release/services/accessibility/java/com/android/server/accessibility/AccessibilityManagerService.java
5. `IAccessibilityManager.aidl`（`registerUiTestAutomationService` 的 `RETRIEVE_WINDOW_CONTENT` 注解）：
   https://android.googlesource.com/platform/frameworks/base/+/android16-release/core/java/android/view/accessibility/IAccessibilityManager.aidl
6. `AccessibilityNodeInfo`（预取策略、`getChild(index, strategy)`、节点敏感/password 标记）：
   https://android.googlesource.com/platform/frameworks/base/+/android16-release/core/java/android/view/accessibility/AccessibilityNodeInfo.java
7. `View`（`ACCESSIBILITY_DATA_SENSITIVE_*` 与非 tool 交互限制）：
   https://android.googlesource.com/platform/frameworks/base/+/android16-release/core/java/android/view/View.java

### Android 官方文档

8. UiAutomation API：
   https://developer.android.com/reference/android/app/UiAutomation
9. AccessibilityNodeInfo API：
   https://developer.android.com/reference/android/view/accessibility/AccessibilityNodeInfo
10. KeyguardManager：
    https://developer.android.com/reference/android/app/KeyguardManager
11. PowerManager：
    https://developer.android.com/reference/android/os/PowerManager
12. D8：
    https://developer.android.com/tools/d8

### KernelSU / SukiSU 兼容参考

13. KernelSU 官方模块指南（目录、脚本时机、BusyBox）：
    https://kernelsu.org/guide/module.html
14. KernelSU 官方仓库/兼容状态（GKI、ABI、模块机制）：
    https://github.com/tiann/KernelSU
15. SukiSU-Nova 源码入口（具体 fork 行为需按设备和版本另行核验）：
    https://github.com/SukiSU-Nova/SukiSU-Nova
