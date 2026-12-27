# LocalLedger 模块 WebUI

版本：`1.0.0-rc5` · 模块标识：`localledger_autobook` · Android 14（API 34）及以上。

## 入口与边界

- 将 `module/webroot/index.html`、`app.js`、`style.css` 随模块打包。安装后的入口是 `/data/adb/modules/localledger_autobook/webroot/index.html`；从 SukiSU / KernelSU 管理器的模块 WebUI 入口打开，而非安装独立 APK。
- 三个运行文件完全本地化，无 CDN、远程字体、远程库、统计服务、Service Worker 或网络请求。不要把此特权页面开放给外部不可信内容。
- 普通浏览器或不提供真实 `window.ksu.exec` 的环境固定显示“预览模式，未连接模块”，金额显示“—”，没有模拟账目；启停、导出和账目操作不可用。点击右上刷新可重新检测桥。
- 没有自动导入旧账功能。迁移前务必**先在旧应用中导出 CSV，妥善保存旧账**。WebUI 不读取、修改、卸载或启动旧 APK，旧账不会自动出现在模块账本。

## 已查官方桥接 API

查阅日期：2026-12-01。实现依据是官方源码而非仅参考原型。官方仓库主分支会变化，下面同时记录当时的提交标识以便复核。

1. KernelSU 官方 WebUI 文档：
   <https://kernelsu.org/guide/module-webui.html>
2. KernelSU 官方 JavaScript 包装实现：
   <https://github.com/tiann/KernelSU/blob/6e2a78db1368620e0e8baddd5c954b4b784d6ac8/js/index.js>
3. KernelSU 原生 WebViewInterface（已实际读取）：
   <https://github.com/tiann/KernelSU/blob/6e2a78db1368620e0e8baddd5c954b4b784d6ac8/manager/app/src/main/java/me/weishu/kernelsu/ui/webui/WebViewInterface.kt>
4. SukiSU-Ultra 官方同名接口（已实际读取）：
   <https://github.com/SukiSU-Ultra/SukiSU-Ultra/blob/1439545f12bffe0263690ba862139b70ee5f20cf/manager/app/src/main/java/com/sukisu/nova/ui/webui/WebViewInterface.kt>
5. SukiSU 官方桥注入位置 `addJavascriptInterface(webviewInterface, "ksu")`（已实际读取）：
   <https://github.com/SukiSU-Ultra/SukiSU-Ultra/blob/1439545f12bffe0263690ba862139b70ee5f20cf/manager/app/src/main/java/com/sukisu/nova/ui/webui/WebViewHelper.kt>

使用真实原生签名：

```js
window.ksu.exec(command, '{}', callbackName);
// 管理器稍后调用全局回调：window[callbackName](errno, stdout, stderr)
```

- 官方 JS 包的 `exec()` 返回 Promise，是对上面原生回调接口的封装；**原生 `window.ksu.exec()` 不能当作 Promise 使用，也不能把其返回值当 JSON**。
- 本实现自行注册唯一的全局回调，并且只在回调中 `errno === 0`、stdout 为一行 JSON、`ok === true` 且响应字段有效后采用数据。stderr 不展示、不记录；回调结束即删除。
- 空选项固定为 `'{}'`，绝不传入用户控制的 `cwd`、`env`、命令串或回调表达式。不使用同步单参数重载、不使用 `spawn`、不调用 `su -c`、不尝试其他猜测桥。
- 30 秒超时只代表“结果未知”，不等于命令取消。超时后暂停新根命令和轮询，不自动重试写操作；若原生迟到回调最终返回，会解除刷新限制并提示先人工刷新核对，不采用迟到账目结果。

### CSP 与原生回调兼容性

`connect-src 'none'`，并将 object/frame/worker/media/font 等来源关闭；脚本来源仅 `'self'`，没有外部地址及 `'unsafe-eval'`。`base-uri 'none'` 与 `form-action 'none'` 禁止修改基础地址和表单外发。

**有意为 `script-src` 保留 `'unsafe-inline'`**：核查的 KernelSU `WebViewInterface.exec` 使用 `webView.loadUrl("javascript: …callback…")` 送回结果，SukiSU 使用 `evaluateJavascript`。过度严格移除 inline 执行会在部分管理器中阻止官方原生回调，导致真实 Root exec 永远超时。应用本身不含内联脚本或内联事件、不使用 `eval`/动态函数、不把账目写入 HTML、不加载外部脚本；这里是为管理器桥接回调的兼容性取舍，不是把网络白名单放开。不要注入第三方 HTML 或脚本。

## 控制后端契约

所有执行命令只允许固定前缀：

```text
sh /data/adb/modules/localledger_autobook/control.sh <command>
```

| command | 行为及响应 |
| --- | --- |
| `status` | 纯 Shell 只读状态：`{ok:true,state:状态快照或null,bootstrap:自检快照或null,commandDiagnostic:最近受控命令故障或null,enabled:boolean,running:boolean}`；不启动 Java、不创建/改动数据目录；仅验证已有数据路径、属主及符号链接。|
| `start` | 显式启用自动启动并立即启动；`{ok:true,message:固定码}`；随后读取实际 status 与 ledger，不乐观伪装成功 |
| `stop` | 禁用自动启动并停止，不删账；同上；后端可能异步停止，未到达目标时只提示待核对 |
| `ledger` | `{ok:true,entries:[{id,created,cents,merchant,channel,kind,status,source}],truncated:boolean}`，最多 1000 笔 |
| `confirm <id>` | 待确认入账；成功后重新读取。不因界面点击就自动修改金额；如后端提供 `changed:false`，明确提示未改变记录 |
| `delete <id>` | 必须先点单条删除，再在模态框明确点“确认删除”；取消不会向后端发删除命令 |
| `export` | `{ok:true,csv:string}`，最多 10000 笔；只在用户显式点击“读取 CSV”后发出 |
| `diagnostics` | 与 status 相同的固定字段；只渲染固定状态/错误码、时间戳及计数，不显示姓名、金额、原始日志 |
| `bootcheck` | 一次性检查系统上下文、Power/Keyguard 服务及当前用户方法查找；返回有限阶段与异常类别。不会启用采集、扫描页面或访问账本。通过仅代表系统上下文检查通过，不代表 UiAutomation 或页面采集可用。|

`id` 只接受 `Number.isSafeInteger(id) && id > 0`，由已验证账目取得，并以十进制数字拼接。其他所有参数固定，无输入框可执行任意 shell。原生命令非零退出、非法 JSON 或 `ok:false` 都不视为成功。

首次安装尚无状态文件时，当前后端可能返回 `state:null`：界面明确标记快照未知，API 级别未知，不生成虚假版本或计数；仍允许用户显式启动，由控制后端强制 API 34 检查。若已返回 `sdk < 34` 则前端禁用启动。正式契约推荐始终返回包含 sdk 的状态对象。

账目接收：正安全整数 id、正整数分值、有效正整数时间戳、唯一 id、string 形式 merchant/channel/kind/source、`confirmed|pending` 状态。时间戳主约定为 epoch 毫秒，同时兼容 epoch 秒；展示及月份分组使用设备本地时区。付款/转账支持后端中文值及英文等价值，渠道支持中文、英文和对应包名；未知分类明确归入其他，绝不传入命令。

### 启动自检

在“模块 → 连接诊断”点击“启动自检”。这会显式启动一个短时 Root Java 进程，但不会设置 `enabled`、启动后台采集、创建 ledger SQLite 数据库、扫描微信/支付宝页面或读取账本。只检查主 Looper、ActivityThread/system Context、Power/Keyguard 服务和 `getCurrentUser` 方法查找；把最多 4 层的异常类型映射为固定码并写入 `/data/adb/localledger/bootstrap.json`（0600），不保存 message、堆栈、页面文本或帐户数据。应分别看失败的步骤、最外层和 causes。自检通过仅证明这组初始化操作可行，不证明 UiAutomation 注册、Root SELinux/Binder 权限或节点可见性。执行时管理器会短暂等待一次 Root 命令返回。

## 界面与统计口径

- 移动优先中文三页签：账本、待确认、模块；支持浅色/深色、系统字体、安全区、键盘导航与焦点提示。
- 账本显示金额、商户、渠道、付款/转账类型、时间；按月切换与渠道/类型筛选。汇总按分做安全整数求和，只包含该月 confirmed。转账同样作为支出显示，不宣称区分收入或净资产；候选金额不计入。
- 汇总口径为所选月份全部已确认，不随下方渠道/类型筛选改变，界面已明确标注。载入最多 1000 笔，一旦 `truncated:true`，在总额标题、明细和候选处明确提示不完整，不能当作全账本准确月报。
- 待确认显示所有已载入月份的候选，不跟随账本月份筛选；用户核对真实支付账单后才可确认入账。确认只是账本操作，不会发起付款/转账。
- 首屏最多渲染 50 条账目/候选，可点“显示更多”，避免 1000 条全部阻塞移动 WebView。
- 任何错误都会撤下已显示账目和金额，不把失联前缓存冒充实时数据；不使用 localStorage/IndexedDB 持久化财务信息。
- 单页面串行执行，无重叠轮询。仅在 `document.hidden === false` 时开始轮询；一轮 status、ledger 读取完成后至少 4000ms 才开始下一轮。隐藏即取消后续轮询，隐藏期间不会再发下一条自动命令；已交给原生的命令不能强制取消。弹窗与用户命令期间暂停轮询，恢复可见也等待 4 秒而非频繁切换立即刷。

## CSV 导出与隐私

1. 连接成功后点账本右上“导出 CSV”，再点“读取 CSV”。导出不受屏幕月份、渠道、类型过滤限制；最多 10000 笔。超过数量时后端可返回失败，前端不会假称全量成功。
2. 点“下载 CSV”使用 Blob URL、本地 `<a download>`；只在缺少 BOM 时添加一次 UTF-8 BOM。界面只提示“已发起下载请求”，**不把 click() 当作已保存到文件系统**。
3. 管理器 WebView 的下载处理不同，可能拒绝 Blob。清楚提示检查下载目录；失败可点“复制 CSV”。复制按钮显式调用 `navigator.clipboard.writeText`；接口受限时选中文本，提示用户长按手动复制。没有自动读剪贴板，也没有自动复制。
4. 导出对话框关闭后清空 CSV 文本和内存引用，撤销 Blob URL；读取期间关闭对话框，迟到数据不会重新填入。页面离开也清理账目与导出引用。
5. 页面不向 console 写入任何账目/回调内容，不显示 stdout/stderr 原始错误。不使用 innerHTML、insertAdjacentHTML 或动态 HTML 模板处理商户/金额，所有内容经 textContent/value 写入，`<img onerror=…>` 只会成为普通文本。
6. CSV 商户等文本在电子表格中有公式注入风险；请按文本字段导入。前端保持后端 CSV 原文，不偷偷修改账目；后端应负责 RFC 4180 引号及公式防护。

## 已执行验证

未安装模块、未请求/运行设备 Root、未执行 control.sh，也未触碰旧 APK。所有命令执行交互测试仅为 `/tmp` 下独立 Node VM 的内存测试桥，测试数据和测试桥不打包进 WebUI。

- `node --check module/webroot/app.js`：通过。
- rc5 连接诊断新增“账本后端”一行：`SQLite` / `文件（SQLite 不可用，已自动降级）` / `—`。该字段只读，来自 `status.json` 的 `backend`，不参与任何账目计算。
- rc4 修正状态码校验：`stage`/`error` 等改为 `^[A-Z][A-Z0-9_]{0,63}$` 形状校验，不再因新增诊断码（`TEXT_AVAILABLE`、`TEXT_NO_MATCH` 等）导致整页 schema 失败。
- rc3 新增 `bootcheck` 手动自检按钮，仅检查系统上下文，不启动采集或读取账本；只保存固定步骤/异常分类，不保留异常消息。状态快照额外读取有界 `bootstrap.json` 与 `command.json`。自检、Root 桥接、真实采集和 DOM 集成仍须目标设备验收。
- 内置浏览器以本地 `minis://` 打开真实页面，411px 宽移动预览截图人工检查通过：预览提示清晰、金额为“—”、无假账、筛选与汇总布局无横向溢出。无需 CDN 即可显示。
- 生产真实 Root bridge、具体 SukiSU/KernelSU 发行版原生回调、设备实际采集、WebView Blob 文件保存仍需由模块集成方在获授权测试机上验证；源码签名核实/内存模拟不等于真机验收。

### 集成方验收清单

- [ ] 在获授权 Android 14+ 设备的目标管理器里打开模块 WebUI；真实 status 回调成功，非普通网页伪桥。
- [ ] 无初始 status.json 时能明确看到未知快照并显式启用；API 34 检查由后端强制执行。
- [ ] start 启用自动启动且实际运行，stop 禁用自动启动且实际停止；异步状态未达到时不假称完成。
- [ ] 核对付款/转账/候选、月份边界、渠道筛选、truncate 提示及 confirmed/pending 口径。
- [ ] 删除取消无副作用；二次确认才删对应正整数 id；确认后从后端重新读取。
- [ ] 导出原文正确、含待确认状态、无重复 BOM；目标 WebView 可实际保存则检查文件，否则显式复制/手动复制可用。
- [ ] 页面隐藏停止后续轮询，断网仍可使用；日志中没有姓名、金额和账目输出。
