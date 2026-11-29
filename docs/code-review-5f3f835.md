# 代码评审 · `5f3f835`（M4 后台可用：前台服务 + 进程重启续传 + 权限降级）

> **评审对象**：commit `5f3f835`，14 文件 / +423 −27——`ChatService.kt`(+143)、`ChatController.kt`(+52)、`MainActivity.kt`(+38)、`ConversationListScreen.kt`(+30)、`RoomChatStore.kt`(+25)、`LanChatViewModel.kt`(+21)、`ServiceStatusText.kt`(19)、`AppNav.kt`(+10)、`ic_notification.xml`(11)、`ServiceStatusTextTest.kt`(34)、文档 3 份、2 张截图。
> **前置提交**：`9ece713`（协议层评审 R-106/107/108/114/120）——本提交依赖它的 `appendOutgoing` / `logger` / `helloReplyCooldownMs`。
> **方法**：独立 worktree 检出本提交与前置提交 → 两者分别构建 → 全量单测复跑并逐文件核对测试报告 → 逐行走查服务/权限/连接生命周期。
> **结论**：功能增量最大、工程判断最成熟的一次提交，**42 例数字经复跑核实无误**。
> 但**前置提交 `9ece713` 无法编译**，暴露提交原子性问题；另有 **3 个 P1**，其中最实际的是"服务只起不停"。

---

## 1 证据

| 项 | 命令（独立 worktree） | 结果 |
|---|---|---|
| 前置提交编译 | `9ece713` → `:app:compileDebugKotlin` | 🔴 **BUILD FAILED** — `RoomChatStore is not abstract and does not implement abstract member 'appendOutgoing'` |
| 本提交构建 | `5f3f835` → `:app:assembleDebug` | **BUILD SUCCESSFUL**（8s） |
| 全量单测 | `5f3f835` → `:protocol:test :app:testDebugUnitTest` | **BUILD SUCCESSFUL，42 例** |
| 逐文件明细 | `protocol/build/test-results/test/*.xml` | FrameCodec 11、PeerLinkReliability 14、ChatStoreContract 7、UdpTransport 2、UdpLoopback 1 = **35** |
| | `app/build/test-results/testDebugUnitTest/*.xml` | ServiceStatusText 4、Endpoint 3 = **7** |
| 失败用例 | `grep 'failures="[1-9]'` | **0** |

> 对照 commit message 的「全量 42 例单测全绿」与 `test-report.md` 的「42 个用例全绿（protocol 35 + app 7）」：**三项数字完全一致**。这是本项目历次提交中第一次做到 claim 与实测逐项对齐。

---

## 2 做得好的地方

1. **`ServiceStatusText` 抽成纯函数**是本提交最漂亮的一笔。前台服务里唯一能上 JVM 测的就是文案映射；把它从 `ChatService` 里摘出来，配 4 条断言。其中 `对方离线时不得声称即时送达` 是一条真正的负向断言——它锁住的不是代码行为，而是**不能撒谎**这个产品约束：
   ```kotlin
   assertTrue("不得在离线时声称即时送达", !text.contains("即时送达"))
   ```
2. **`connectMutex` 解决了真实竞态**。`ensureConnected` / `connect` / `restoreLastConnection` 三条路径确实可能并发（UI 连点、进入聊天页、服务 `START_STICKY` 重启）。`disconnectLocked` 的拆分方式正确：锁内调用不取锁的私有实现，避免 `Mutex` 非重入自锁。
3. **`ChatService.start` 吞掉 `ForegroundServiceStartNotAllowedException`**（`ChatService.kt:153-161`）并注释"此时链路仍能在前台工作，不能因此让连接失败"。Android 12+ 从后台拉起 FGS 会抛异常，这里选择降级而非崩溃，判断正确。
4. **D-012 的根因记录很诚实**：`permissionDenied` 用普通 `var` 导致 Compose 不重组。这类"代码写对了但不会生效"的 bug 最难自测发现，能定位到并写进日志，说明真的在跑。
5. **服务职责边界写清了**（`ChatService.kt:34-41`）：服务只钉进程、链路留在 `ChatController` 的进程级 scope，不搞两套生命周期。文档里也重复了这一点。

---

## 3 P0

### R-401 · 前置提交 `9ece713` 无法编译，`git bisect` 会在它上面断掉

- **实证**（独立 worktree，`:app:compileDebugKotlin`）：
  ```
  e: RoomChatStore.kt:19:1 Class 'RoomChatStore' is not abstract and does not
     implement abstract member 'appendOutgoing'.
  FAILURE: Build failed with an exception.  BUILD FAILED in 5s
  ```
- **根因**：`9ece713` 在 `ChatStore` 接口加了抽象方法 `appendOutgoing`（无默认实现），`MemoryChatStore` 补了实现，**但漏了 `RoomChatStore`**——那个 `override` 到本提交 `5f3f835` 才补上。
- **为什么测试没发现**：`:protocol` 不依赖 `:app`，所以 `9ece713` 的 `:protocol:test` 全绿；commit message 里「补用例：取号落库同事务」也确实存在并通过。**测试绿了，整个工程是坏的。**
- **影响**：任何按 commit 检出、`git bisect`、或 `git checkout 9ece713 && build` 的流程都会失败。评审/答辩现场若被要求"检出某个中间提交跑一下"，会直接翻车。
- **归因**：不是本提交的代码缺陷，是**提交纪律**问题——跨模块的接口变更必须让每个 commit 自洽。
- **建议**：提交前跑 `:app:assembleDebug`（而非只跑 `:protocol:test`）；或加一条 pre-commit/CI 检查。`review.md §5` 的合并门禁目前只写「协议层单测全绿」，建议补一条「`assembleDebug` 通过」。

---

## 4 P1

### R-402 · 通知权限状态只在 `onCreate` 检查一次，用户从系统设置改回来不会更新

- **位置**：`MainActivity.kt:51-63`（`requestNotificationPermissionIfNeeded`）
  ```kotlin
  if (Build.VERSION.SDK_INT < TIRAMISU) return
  val granted = checkSelfPermission(...) == GRANTED
  if (!granted) notificationPermission.launch(...)
  ```
- **问题**：只在 `onCreate` 调一次。真实场景：用户拒绝 → 出现降级横幅 → 去系统设置里打开通知 → 回到 App。此时 `permissionDenied` 仍是 `true`，**横幅还在**，与实际状态相反。
- **为什么是必然路径而非边缘情况**：Android 的通知权限一旦被用户"拒绝两次"就不再弹系统对话框，只能走设置页。所以"去设置里开"是唯一补救路径，必然发生。
- **建议**：`onResume` 里重算一次（`notificationDenied = !granted && 已询问过`），或在永久拒绝时把横幅改成"去设置开启"的可点击文案。
- **附**：`permissionDenied` 初始值 `false` 同时兼任"未询问"和"已授予"两种语义，只因两者 UI 表现相同才没出事。建议改三态或加注释。

### R-403 · `restoreLastConnection` 存在双调用路径，靠三层防护"恰好对"

- **位置**：`AppNav.kt:53-56` 与 `ChatService.kt:63-72`
  ```kotlin
  // AppNav
  LaunchedEffect(Unit) { vm.restoreLastConnection() }
  // ChatService.onStartCommand
  if (link.activeConvId.value == null) { scope.launch { link.restoreLastConnection() } }
  ```
- **冷启动路径**（App 先起）：`AppNav` 恢复成功 → ViewModel `ChatService.start()` → 服务 `onStartCommand` → `activeConvId` 已非 null → 跳过恢复。**安全**。
- **反向路径**（服务先被 `START_STICKY` 拉起，Activity 未起）：服务内 `restoreLastConnection()` 进入 `withContext(Dispatchers.IO)`（需数十毫秒）→ 期间用户点开 App → `AppNav` 的 `LaunchedEffect` 也调一次。此时 `link` 可能仍为 `null`（`restoreLastConnection` 的 `if (link != null) return null` 在**取锁之前**判断）。
- **实际结果**：`connectMutex` 串行化 → 第二次调用进入后命中幂等分支（`link != null && activeConvId == target && status is Connected`）→ 返回 `success`。**不会建两个 socket，行为正确**。
- **问题性质**：目前靠三层防护（前置判空 + 幂等分支 + `startForegroundService` 幂等）叠出正确结果，但这是"恰好对"而非设计保证。建议把 `restoreLastConnection` 纳入 `connectMutex`，或明确注释"允许并发调用、幂等"。

### R-404 · `ChatService.stop()` 从未被调用，链路断开后服务与通知一直挂着

- **位置**：`ChatService.kt:163-165` 定义了 `stop(context)`；全仓 `git grep "ChatService.stop"` **零命中**。且 UI 上**没有任何"断开连接"入口**（`git grep "断开\|退出\|disconnect"` 在 `ui/` 与 `MainActivity` 均为空）。
- **后果**：
  - 用户切换对端（`connect` 新地址）→ `disconnectLocked()` 关掉旧链路 → 服务仍在运行
  - `ServiceStatusText` 有「等待连接」分支，但服务永不自行停止
  - 用户只能去系统设置里强停 App
- **与文档的冲突**：`implementation-log.md` 的 M4 表格写「端口占用：服务恢复失败会 `stopSelf()`，不会留下一个'通知写着已连接、实际没链路'的僵尸服务」。`stopSelf()` 确实只在**启动时无可恢复链路**这一条路径调用（`ChatService.kt:70`），**不覆盖"运行中链路断开"**。文档的这句承诺比实现强。
- **建议**：服务观察 `activeConvId == null && status is Idle` 持续 N 秒后 `stopSelf()`；或在设置页加"断开连接"按钮。至少在 `implementation-log` 登记这个缺口。

---

## 5 P2

| 编号 | 位置 | 问题 | 建议 |
|---|---|---|---|
| R-405 | `RoomChatStore.kt:73-96` vs `:50-69` | `appendOutgoing` 与 `saveOutgoing` 几乎逐行相同，只差"事务内自取号"。`9ece713` 加 `appendOutgoing` 后 `PeerLink.send` 改用新方法，`saveOutgoing` 在 `app/src/main` 与 `protocol/src/main` **只剩实现与接口声明，无生产调用方**（仅测试在用） | 从 `ChatStore` 删除 `saveOutgoing`；或 `@Deprecated("用 appendOutgoing，避免取号与落库分离")` |
| R-406 | `RoomChatStore.kt:93` | `appendOutgoing` 里 `messageDao.insertIgnore(entity)` 后 `find(msgId)?.toModel() ?: entity.toModel()`。`insertIgnore` 返回 `-1`（msgId 已存在）时静默返回**旧的那条**，而 `PeerLink.send` 以为新消息已落库 | msgId 是 UUID 实际不撞，但契约上应 `require(rowId != -1L)` |
| R-407 | `MainActivity.kt:33,47` | `permissionDenied` 作为 UI 状态放在 Activity，再当参数传进 `LanChatRoot`，违反项目自己在 `AppNav.kt` 注释里写的「数据全部来自 ViewModel」；且不是 `rememberSaveable`，进程回收后状态丢失（靠 `onCreate` 重查自愈，但走"重新弹窗"路径） | 放进 `LanChatViewModel` 或独立 `PermissionViewModel`，与 `status`/`online` 同级。顺带解决 R-402 |
| R-408 | `ChatService.kt:104-111` | `startInForeground` 没有 try/catch，与 `ChatService.start` 的防御不一致。`startForeground()` 本身在 Android 12+ 也可能抛 `ForegroundServiceStartNotAllowedException`（`START_STICKY` 重启时机不合法时），14+ 还可能因缺权限抛 `SecurityException`。一旦抛出，`onStartCommand` 直接崩，`scope.launch` 的恢复逻辑根本没机会执行 | 内部 try/catch，失败时 `stopSelf()` + 记日志，让"服务起不来"降级为"后台保活失效" |
| R-409 | `docs/test-report.md` 新增「限制 3」 | 承认"Room 实现…目前只覆盖内存版"，**这句是诚实的**。但与 `implementation-log.md` 的「单测 42 全绿」口径不一致：一份说"只有内存版"，另一份把 42 例当作 G3 证据 | 在 M4 门禁结论处加一行"其中 Room 实现无自动化覆盖，见 test-report 限制 3" |

---

## 6 P3

| 编号 | 位置 | 问题 |
|---|---|---|
| R-410 | `ChatService.kt:44,89-95` | `Dispatchers.Main.immediate` 收集 `combine(status, online, activeConvId)`，每次状态变化都 `manager.notify()`。心跳 10s + 每条消息多次状态切换，通知刷新频繁。虽 `IMPORTANCE_LOW` 不响，建议 `if (text == lastText) return` 去重 |
| R-411 | `ChatService.kt:64-72` | 只在 `activeConvId == null` 时恢复。若服务被杀重启而 `ChatController` 仍存活、但链路已 `Error`（如端口被占），则不恢复也不 `stopSelf()`，服务永远显示错误文案 |
| R-412 | `ChatService.kt:163` | `stop(context)` 是 `public` 但无调用方（即 R-404）。要么接上 UI，要么删掉，避免"看起来有停止能力"的假象 |
| R-413 | `MainActivity.kt:28-30` | `registerForActivityResult` 作为属性初始化在 `ComponentActivity` 里是允许的（必须在 `onCreate` 前注册），写法没问题；仅提醒 `notificationPermission` 与 `permissionDenied` 的初始化顺序依赖属性声明顺序 |

---

## 7 测试覆盖分析

| 被测对象 | 用例 | 断言强度 | 盲区 |
|---|---|---|---|
| 通知文案映射 | `ServiceStatusTextTest` 4 例 | 强（含负向断言"不得声称即时送达"） | 文案真值只此一处；UI 侧渲染未测 |
| 地址解析 | `EndpointTest` 3 例（`91a80d3` 引入） | 强 | — |
| 取号落库同事务 | `ChatStoreContractTest.取号与落库同一事务返回连续序号` | 强 | 只测 Memory，Room 版仍无（承 R-301） |
| 关闭后重绑同端口 | `UdpTransportTest.关闭后可重新绑定同一端口` | 强 | — |
| **`ChatService` 生命周期** | **无** | — | R-404/R-408/R-411 全在此层，只能人工验证（Android 平台限制） |
| **`ChatController` 连接竞态** | **无** | — | `connectMutex` 的正确性没有一条 JVM 用例；可用 fake store + fake transport 覆盖 |
| **权限状态机** | **无** | — | R-402/R-407 |

> 关于「`ChatService` 核心承诺（熄屏不被杀、`START_STICKY` 恢复）只能人工验证」：这是 Android 平台的客观限制，不是实现问题。正因如此，`ServiceStatusTextTest` 的定位应写明它是"可回归的**文案**子集"，而非"M4 有自动化测试"。`test-report.md` 把人工验证列在"验证方式"栏，这个区分是清楚的，保持即可。

---

## 8 已核对通过

| 检查点 | 结论 |
|---|---|
| R1 `:protocol` 无 Android 依赖 | 通过：`logger` 用 `(String) -> Unit` 回调注入，协议层未引入 Android |
| 清单权限完整性 | 通过：`FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_CONNECTED_DEVICE` + `CHANGE_NETWORK_STATE` + `POST_NOTIFICATIONS` 齐全（`R-006` 闭环） |
| `foregroundServiceType="connectedDevice"` + `exported="false"` | 通过 |
| `startForeground` 在 5 秒内调用 | 通过：`onStartCommand` 第一行业务代码即调用 |
| 通知渠道创建幂等 | 通过：`getNotificationChannel != null` 提前返回 |
| 小图标规范 | 通过：白色前景 + 透明背景 vector，符合系统着色要求 |
| `PendingIntent` flags | 通过：`FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE`（Android 12+ 强制） |
| 服务 scope 生命周期 | 通过：`onDestroy` 里 `observeJob.cancel()` + `scope.cancel()` |
| `connect` 幂等分支 | 通过：同对端且 `Connected` 时直接返回，不重建 socket |
| `disconnectLocked` 拆分 | 通过：避免 `Mutex` 非重入自锁 |
| 文档与实测数字一致 | 通过：42 = 35 + 7，逐文件核对无误 |

---

## 9 建议的关闭顺序

1. **R-401**（补 `assembleDebug` 门禁，防止再出现跨模块漏实现）→ 2. **R-404**（服务只起不停）→ 3. **R-402**（权限 `onResume` 重算）→ 4. **R-408**（`startForeground` 降级）→ 5. **R-405/R-406**（`saveOutgoing` 收口）→ 6. P2/P3 按迭代清理。

> 放行 M5 的最小条件：R-401 的门禁规则落地 + R-404 关闭（不能留一个永不停止的服务）。

---

## 10 与历史评审的关系

| 历史问题 | 本提交状态 |
|---|---|
| `64a13ce` R-006（FGS 缺 `CHANGE_NETWORK_STATE`） | ✅ 已关闭（清单齐全 + 服务实装验证） |
| `64a13ce` R-022（配了 runner 无 androidTest 依赖） | ❌ 仍未处理 |
| `60d7d94` R-106（取号+落库非同一事务） | ✅ 由 `9ece713` 的 `appendOutgoing` 关闭（但 `9ece713` 编译失败 → R-401） |
| `60d7d94` R-107（协议层零日志） | ✅ 由 `9ece713` 的 `logger` 关闭，本提交接到 Logcat |
| `60d7d94` R-108（HELLO 只回一次） | ✅ 由 `9ece713` 的 `helloReplyCooldownMs` 关闭 |
| `60d7d94` R-109（ACK/transmit 竞态） | ✅ 已修（`transmit` 写状态前复核 `pending`）→ 由 `50ccb09` |
| `60d7d94` R-110（`pending` 无上限） | ❌ 仍未处理，已列入 M5 |
| `60d7d94` R-117（弱网开关未接线） | ❌ 仍未处理（`FAULT_INJECTION` 至今无人读） |
| `d751677` R-301（Room 无合同用例） | ⚠️ 承认（`test-report` 限制 3），未修 |
| `d751677` R-302（重复键无测试） | ❌ 仍未修 |
| `fdb88f4` R-206（草稿丢失） | ❌ 仍未修 |
| `fdb88f4` R-210（来源不校验） | ❌ 仍未修 |

> 累计观察：`fdb88f4` R-206/R-210、`d751677` R-302、`60d7d94` R-110/R-117 已连续 3–5 个 commit 未处理。均不阻塞 M4 门禁，但**草稿丢失**是用户直接可感知的体验缺陷，建议明确纳入 M5「边界与异常」，而不是继续堆功能。
