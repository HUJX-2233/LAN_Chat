# 代码评审 · `fdb88f4`（M2 单链路打通）

> **评审对象**：commit `fdb88f4`，11 文件 / +482 −139——`ChatController.kt`(141)、`LanChatViewModel.kt`(118)、`AppNav.kt`(90)、`ChatScreen.kt`(22)、`ConnectScreen.kt`(8)、`AppGraph.kt`(9)、删除 `DemoState.kt`(108)、新增 `UdpLoopbackIntegrationTest.kt`(93)、`implementation-log.md`(32)、两张截图。
> **方法**：独立 worktree 检出该提交 → 构建与单测复跑 → 逐行走查新增链路层与 UI 接线 → 对照 `plan.md` P2 / `development.md` §5-§6 / `test-plan.md` B 组。
> **结论**：分层方向正确（Transport/PeerLink 生命周期上收到 `ChatController`，ViewModel 只做映射，Compose 只读 `StateFlow`），
> 但**门禁结论与实现有三处不符**：commit message 声称的"端口占用可操作"与实现相反、G1 的三条证据中一条不可复现、
> 一条存在已知盲区。另有 **1 个 P0（继承缺陷，本提交使其进入验收路径）、5 个 P1**。

---

## 1 证据

| 项 | 命令（在 `fdb88f4` 的独立 worktree 上） | 结果 |
|---|---|---|
| 构建 | `gradlew.bat --offline :app:assembleDebug` | **BUILD SUCCESSFUL**（5s，含 24 个 FROM-CACHE） |
| 单测 | `gradlew.bat --offline :protocol:test` | **23 / 23 PASSED**（编解码 11 + 可靠性 11 + 回环集成 1） |
| app 单测 | — | **`app/src/test` 为空目录**，链路层与 UI 接线零测试 |
| 纯 JVM | `git grep "import android" -- protocol` | 无匹配，R1 仍成立 |

> 对照 `implementation-log.md` 的「23 个 protocol 单测全绿」：**与复跑一致**。这一项没有虚报。

---

## 2 P0

### R-201 · 去重回执导致「回了 ACK 却丢消息」

- **位置**：`app/.../data/entity/Entities.kt:34`（基线 `64a13ce` 引入）、`app/.../data/RoomChatStore.kt:81-108`、`protocol/.../link/PeerLink.kt:200-208`
- **代码**：
  ```kotlin
  store.saveIncomingIfAbsent(...)              // 可能返回 false（未落库）
  sendFrame(Frame.ack(deviceId, msgId, ...))   // 仍然回"我已持久化"
  ```
- **问题**：`messages` 表有 `UNIQUE(convId, seq, outgoing)`。`saveIncomingIfAbsent` 只按 `msgId` 判重，`insertIgnore` 返回 `-1` 时返回 `false`，而 `PeerLink` **丢弃返回值无条件回 ACK**。
- **触发**：对端重装 App 后 `deviceId` 变、`lastSeq` 归零从 `seq=1` 重发；或 DHCP 让同 IP:端口 换了设备。此时 `convId`（`peer@ip:port`）不变、库里已有入向 `seq=1..N`，新消息全部撞索引被丢弃，对端却显示 ✓✓。
- **归因**：代码在 `64a13ce` 就存在（与 `60d7d94` 评审 R-101 同一处），但**本提交才把它接进真实 Room 路径并宣布 G1 通过**，所以计为验收漏网。
- **建议**：`saveIncomingIfAbsent` 返回三态（INSERTED / DUPLICATE / REJECTED），只有前两者回 ACK。
- **回归用例**：注入两条 `msgId` 不同、`seq` 相同的 DATA → 断言对端落库 2 条；再造一条存储层拒绝的消息 → 断言**没有** ACK 发出。
- **实际处置**：`50ccb09` 删唯一索引 + DB v2 迁移止血；「丢弃也回 ACK」的语义漏洞在 `50ccb09` 里靠"false 恒等于重复"的注释闭合。

---

## 3 P1

### R-202 · 连接失败时 socket 与 PeerLink 泄漏，且吞掉协程取消

- **位置**：`app/.../link/ChatController.kt:63-110`（`connect`）
- **三个问题叠在一起**：
  1. `val udp = UdpTransport.open(prefs.localPort)`（:68）已是 `val`，`catch` 里拿不到 → `store.openConversation` 或 `PeerLink` 构造抛异常时**端口被占死**（:106 的 `catch (e: Exception)` 不关 socket）。
  2. `peerLink.start()`（:91）在 `link = peerLink`（:93）**之前**调用；若之后抛异常，已启动的收包/心跳协程无人关闭，继续向对端发包。
  3. `CancellationException` 是 `Exception` 子类，被 :106 捕获后转成 `Result.failure` —— **取消信号被吞**，违反结构化并发，socket 同样泄漏。
- **建议**：`var udp` + 两处 `udp?.close()`；显式 `catch (e: CancellationException) { throw e }` 置于 `Exception` 之前；`start()` 挪到状态赋值之后。
- **实际处置**：`50ccb09` 全部修复。

### R-203 · 「端口占用提示」不可达：`reuseAddress = true` 让 F-02 失效

- **位置**：`protocol/.../transport/UdpTransport.kt:110`（`socket.reuseAddress = true`，由 `60d7d94` 引入，本提交依赖它）
- **问题**：commit message 与 `implementation-log.md` 都声称"端口占用可操作"，`ChatController.kt:102` 也专门写了 `BindException` 分支。但 Linux/Android 下 UDP 的 `SO_REUSEADDR` 允许**多个 socket 绑同一端口并静默抢包** —— 第二个实例 `bind` 会成功，`BindException` 永不抛出，:102 是死代码。实际表现是消息随机丢失。
- **为什么算 P1**：这是「声称的能力与实现相反」，比单纯 bug 更该修；且失败模式（丰发收不到消息）是最难定位的一类。
- **实际处置**：`50ccb09` 改为参数、默认 `false`。

### R-204 · 打开历史会话时没有链路，横幅却说"每 30 秒自动重试"

- **位置**：`app/.../ui/AppNav.kt:90`、`app/.../ui/ChatScreen.kt:92,158,273`
- **问题**：进程重启后 Room 里会话还在，点进聊天页时 `link == null && activeConvId == null`：
  - `online = online && activeConvId == convId`（AppNav:90）→ `false` → 显示离线横幅
  - 横幅文案是 **"对方已离线，消息每 30 秒自动重试，收到即确认"**（ChatScreen:158），但没有任何 `PeerLink` 在跑
  - 输入框仍可点（ChatScreen:273 只判 `isNotBlank && !overLimit`），发送抛 `IllegalStateException("请先建立连接")` 变成 Toast
  - 历史里 `PENDING` 的消息永远转圈，因为 `resumePending` 从未被调用
- **实际处置**：`50ccb09` 用 `ensureConnected` + `connected` 参数 + 禁用输入框修复。

### R-205 · `online` 采集协程每次重连泄漏一个

- **位置**：`app/.../link/ChatController.kt:99`
  ```kotlin
  scope.launch { peerLink.online.collect { _online.value = it } }
  ```
- **问题**：跑在进程级 `appScope`，Job 没有保存。`disconnect()` 不取消它，`StateFlow.collect` 永不自然结束 → 每次重连泄漏一个协程，并强引用旧的 `PeerLink`/`UdpTransport` 对象图。
- **实际处置**：`50ccb09` 增加 `onlineJob`。

### R-206 · 发送失败静默丢草稿

- **位置**：`app/.../ui/ChatScreen.kt:110-112`
  ```kotlin
  onSend = {
      onSend(draft)   // 可能失败：未连接 / 超 300 字 / 编码超单包
      draft = ""      // 无条件清空
  },
  ```
- **问题**：W1 的 `onSend` 是同步假数据写入，永远成功；本提交换成 `vm.send`（异步、可抛）后，`ChatScreen` 的假设没跟着改。用户打的字在失败时直接消失，没有任何重试入口。
- **建议**：`onSend` 返回 `Boolean`，或让 ViewModel 负责清空。
- **状态**：**截至 `5f3f835` 仍未修复**（同一代码迁移到 `ChatScreen.kt:121-124`）。

---

## 4 P2

| 编号 | 位置 | 问题 | 处置 |
|---|---|---|---|
| R-207 | `ChatScreen.kt:216` + `PeerLink.kt:134` | "催一下"对本条 `PENDING`（`attempts == 0`）无效：UI 用 `!isTerminal` 判显示，`resendNow` 用 `attempts <= 0` 判退出，点击零反馈 | `50ccb09` UI 侧补 `attempts > 0` |
| R-208 | `LanChatViewModel.kt:47-58` | 会话列表为**每一行**订阅全量消息流再 `lastOrNull()`：N 条会话 = N 次全表查询 | `50ccb09` 加 `observeLastMessage` |
| R-209 | `LanChatViewModel.kt:62-68` | `openConversation` 每次切会话新建 `StateFlow`（`viewModelScope` + `WhileSubscribed(5s)`），旧流不取消 → 累积永久订阅 | `50ccb09` 改为由 `selectedConv` 派生 |
| R-210 | `PeerLink.kt:178`（**仍未修复**） | 只校验 `frame.from == deviceId`，**不校验数据报来源**是否等于 `peerHost:peerPort`。固定端口 50001 下，内网任意主机发来的包都会被落库并回 ACK | 未处理；加一行 `datagram.host/port` 比对即可 |
| R-211 | `UdpLoopbackIntegrationTest.kt:32-34` | `convId` 用 `"peer-127.0.0.1:port"`，生产用 `Prefs.conversationId` 的 `"peer@host:port"` | 不影响断言，但降低"真实路径"保真度 |

---

## 5 P3

| 编号 | 位置 | 问题 |
|---|---|---|
| R-212 | `AppNav.kt:88` | `conversation?.peerName ?: prefs.peerName` 回落到**本机**设置名，语义错位（当前 `prefs.peerName` 无写入点，只显示"对端"）。`peerName` 实为死字段 |
| R-213 | `AppNav.kt:118-126` + `ChatController.kt:65` | `connecting`（local state）与 `EngineStatus.Connecting`（controller state）双轨；`vm.connect` 回调在协程被取消时不执行 → `connecting` 永久 `true`，按钮永久禁用 |
| R-214 | `LanChatViewModel.kt:72` | `connect/send` 用 callback 风格暴露 suspend，绕过已有的 `status: StateFlow`，配置变更后状态无法重建 |
| R-215 | `ChatScreen.kt:209` | `onResend: (String) -> Unit = {}` 默认空实现，漏接线的调用方会静默失效 |
| R-216 | `UdpLoopbackIntegrationTest.kt` | 用 `MemoryChatStore`，而它内联复刻了 `duplicateSeq` 丢弃逻辑（`MemoryChatStore.kt:86-88`）→ 测试与被测实现共享同一个错误契约（R-201），永远发现不了"seq 回退"场景 |

---

## 6 测试覆盖分析（这 23 条证明了什么）

| 被测对象 | 用例 | 断言强度 | 盲区 |
|---|---|---|---|
| 编解码 | FrameCodecTest 11 例 | 强 | 重复 JSON 键未覆盖（R-018 后续才处理） |
| PeerLink 可靠性 | PeerLinkReliabilityTest 11 例 | 强 | 见 `code-review-60d7d94.md` §5 |
| 真实 UDP 双端点互发 | UdpLoopbackIntegrationTest 1 例 | 中 | 用 MemoryChatStore，不覆盖 R-201；convId 格式与生产不同（R-211） |
| `ChatController` | **无** | — | R-202/204/205 全在此层，且均为纯 JVM 可测 |
| `LanChatViewModel` / `AppNav` | **无** | — | R-206/208/209/213 |

**结论**：`app` 层零测试是这份提交最大的体系性缺口。链路生命周期、错误分支、状态回落都集中在 `ChatController`，而它恰好一行断言都没有。建议注入 fake store + fake transport，把 R-202/204/205 变成可执行用例（M3 之前）。

---

## 7 已核对通过

| 检查点 | 结论 |
|---|---|
| R1 `:protocol` 无 Android 依赖 | 通过（`ChatController` 放在 `app`，协议层未被污染） |
| R2 依赖方向 `app → protocol` | 通过 |
| 分层职责（Controller / ViewModel / Compose） | 通过：Compose 只读 `StateFlow`，ViewModel 不判业务 |
| `AppGraph` 进程级 `appScope` | 通过：链路随进程销毁，不在 Composable 里持业务状态 |
| `DemoState` 彻底移除 | 通过（`git grep DemoState` 仅剩一处注释） |
| 消息顺序由数据层保证 | 通过（UI 不排序） |
| 50001 固定端口 + 复用同一 socket | 通过（`PeerLink` 双向发包走同一 `UdpTransport`） |
| 强杀重启历史还原 | 通过（人工验证；Room 持久化路径正确） |

---

## 8 关于门槛结论

`implementation-log.md` 的 G1 一节有三处值得肯定：**明确标注"以本机双端点替代双真机"（I-07）**、记录环境限制（E-004 adb 不支持中文注入）、把证据分了三层。这比含糊宣布"通过"诚实。

但有三处需要补：

1. **"模拟器 App ↔ 宿主 Node 对端"的脚本没有进仓库**。全树 `git ls-tree` 搜不到 host peer 脚本（`tools/` 被 `.gitignore` 排除），这条验证**不可复现、不可复核**，只剩两张截图和一段文字。建议把脚本提交到 `tools/host-peer/`（或至少贴进 `implementation-log`）。
2. **`UdpLoopbackIntegrationTest` 覆盖不到 R-201**（见 R-216）：测试与实现共享同一错误契约。
3. **`ChatController`/`AppNav` 零测试**：R-202、R-204、R-205 全在未覆盖层。

> 判定：作为"打通"里程碑，代码组织与数据流设计合格；但 commit message 里"端口占用可操作"与实现相反，G1 证据中一条不可复现、一条有已知盲区，且 R-201 让 ACK 失去"已持久化"语义 —— 当时下"G1 通过"下得过早。后续 `50ccb09` 修掉大部分机制问题，但 **R-206（草稿丢失）与 R-210（来源不校验）在当前 HEAD 仍存在**。

---

## 9 建议的关闭顺序

1. **R-201**（存储层去重只认 msgId + 协议层三态）→ 2. **R-202**（socket/协程泄漏）→ 3. **R-203**（去掉 `reuseAddress`）→ 4. **R-204**（无链路时的 UI 语义）→ 5. **R-206**（草稿不丢）→ 6. R-210 与 P2/P3 按迭代清理。

> 放行 M3 的最小条件：R-201/R-202/R-203/R-204 关闭，且补上 `ChatController` 的第一条 JVM 用例。
