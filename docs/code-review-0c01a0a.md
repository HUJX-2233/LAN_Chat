# 代码评审 · `0c01a0a`（M5 边界收敛：发送窗口 + 分页历史 + F 组用例）

> **评审对象**：commit `0c01a0a`，14 文件 / +665 −35——`PeerLink.kt`(+84)、`PeerLinkBoundaryTest.kt`(360)、`LanChatViewModel.kt`(+63)、`ChatStoreContractTest.kt`(+41)、`ChatScreen.kt`(+17)、`PeerLinkConfig.kt`(+13)、`implementation-log.md`(+34)、`test-report.md`(+35)、`MemoryChatStore.kt`(+16)、`ChatController.kt`(+11)、`ChatStore.kt`(+9)、`Daos.kt`(+8)、`RoomChatStore.kt`(+6)、`AppNav.kt`(+3)。
> **方法**：独立 worktree 检出该提交 → 构建 + 全量单测复跑并逐文件核对报告 → 逐行走查发送窗口/回捞/分页三条新路径 → **另写临时探针实测分页游标语义**（已删除，未入库）。
> **结论**：发送窗口与批量节奏的实现质量高，测试也是历次提交里最扎实的（13 例边界用例包含真实的积压/回捞/续号场景）。
> 但**分页游标存在一个可复现的数据丢失缺陷**：入站与出站共用同一 `seq` 空间，`seq < cursor` 的游标在切割点落在同一 seq 组中间时会静默跳过消息。
> 有 **1 个 P0、2 个 P1**。

---

## 1 证据

| 项 | 命令（在 `0c01a0a` 的独立 worktree 上） | 结果 |
|---|---|---|
| 构建 | `gradlew.bat --offline :app:assembleDebug` | **BUILD SUCCESSFUL**（6s） |
| 全量单测 | `gradlew.bat --offline :protocol:test :app:testDebugUnitTest` | **BUILD SUCCESSFUL，57 例** |
| 逐文件明细 | `protocol/build/test-results/test/*.xml` | FrameCodec 11、PeerLinkReliability 14、**PeerLinkBoundary 13**、ChatStoreContract **9**、UdpTransport 2、UdpLoopback 1 = **50** |
| | `app/build/test-results/testDebugUnitTest/*.xml` | ServiceStatusText 4、Endpoint 3 = **7** |
| 失败用例 | `grep 'failures="[1-9]\|errors="[1-9]'` | **0** |
| 分页语义探针 | 临时 JUnit（已删除） | 🔴 **复现丢消息**，见 R-501 |

> 对照 commit message 的「57 例全绿（protocol 50 + app 7）」与 `implementation-log` 的「57 个全绿（protocol 50 + app 7）」：**逐项一致，无虚报**。这是连续第二个 commit 做到 claim 与实测对齐。

---

## 2 做得好的地方

1. **发送窗口的语义是"延迟"而不是"拒绝"**。`maxPending` 满时不丢消息、不报错，而是把消息留在库里 `PENDING`，等窗口腾出空位再由 `refillFromStoreIfNeeded()` 按 seq 捞回。这符合 `review.md` P0-5「不设失败终态」的承诺，是正确的取舍。
2. **"正常路径零额外查询"是真的**。`refillFromStoreIfNeeded` 第一行就用 `pendingOverflow && pending.size < maxPending` 短路，没有溢出时一次查询都不发。这个细节体现对性能的自觉。
3. **批量节奏的注释指向了正确的风险**（`PeerLink.kt:320`）："打满一轮：停一下再继续，避免对端收包队列被突发打爆（R-113/R-115）"。`pullForwardPending` 会一次性把所有 pending 的 `nextRetryAt` 提前，叠加 `maxPending` 后确实可能瞬时打出 200 个包，这里补 `batchPacingMs` 是对的。
4. **`isStarted` 改为 `started && !closed`** 修掉了一个语义不一致：关闭后仍报"已启动"会让调用方误判。`d06_关闭后立即发送被拒绝而不是静默丢失` 这条用例把它锁住了。
5. **`PeerLinkBoundaryTest` 的 `r010_对端恢复应答后窗口外积压会全部补发并确认` 是真正的端到端断言**：不只验证"没丢"，还验证"seq 不得因回捞而改变"。这是最容易写错的地方（回捞时重排序会破坏 seq）。
6. **`f03_301字被拒绝且恰好300字通过`** 采用边界两侧对照（300 通过 / 301 拒绝 / emoji 按字节拒绝），比只测拒绝一侧强得多。

---

## 3 P0

### R-501 · 分页游标用 `seq < beforeSeq`，但入站与出站共用同一 `seq` 空间 → 静默丢消息

- **位置**：
  - `app/.../data/dao/Daos.kt:54`：`WHERE convId = :convId AND seq < :beforeSeq`
  - `app/.../data/RoomChatStore.kt:148-149`、`protocol/.../testing/MemoryChatStore.kt:145-152`
  - `app/.../ui/vm/LanChatViewModel.kt:104,113`：游标取 `page.first().seq`

- **根因**：`seq` 是**每台设备各自单调**的（`design.md §4 D3`：「以 `(senderDeviceId, seq)` 逻辑序号为主序」），但实际表结构（`Entities.kt`）**只有 `seq`，没有 `senderDeviceId`**。于是同一会话里：
  - 我方出站消息 seq = 1, 2, 3…
  - 对端入站消息 seq = 1, 2, 3…
  - 两串独立增长，**同一 seq 在表里对应 2 行**（`saveIncomingIfAbsent` 不推进 `lastSeq`，`nextSeq` 只增我方）

  而 `messagesBefore` 用 `seq < cursor` 做游标，游标是"本页最早一行的 seq"。若这一页的最后一行恰好是某个 seq 组的**第二行**，那么该组的**第一行就被 `seq < cursor` 排除**，且在后续翻页中再也不会出现（后续所有查询都 `< cursor`，而 cursor 已经等于那个 seq）。

- **实测复现**（临时 JUnit 探针，在 `0c01a0a` 的 worktree 上跑）：
  ```
  场景：40 轮双向对话（每轮 in-i + out-i，seq 1..40）+ 对端额外一条 in-41 → 共 81 行
  总行数=81
  首页 50 条, seq 16..41
  首页最早一行=out-16 (seq=16, outgoing=true)     ← 切点落在 seq=16 组的第二行
    翻页 -> 30 条, seq 1..15                        ← seq<16，in-16 被排除
  已取到=80/81
  漏掉=[in-16(seq=16)]                              ← 静默丢失
  ```
  再翻到最早时 `gathered` 稳定在 80 条，`in-16` 永远取不到。

- **为什么现有 57 例没发现**：两个分页合同用例（`最近N条只返回尾部且保持升序`、`上翻加载更早历史不重不漏`）**都只用 `saveIncomingIfAbsent` 单向写入**，seq 全唯一、无撞号：
  ```kotlin
  repeat(1000) { index ->
      store.saveIncomingIfAbsent("m-" + seq, CONV, seq, ...)   // 只有入站
  }
  ```
  这与"双向对话"的真实形态不同。`implementation-log` 的实测也是**单向灌 1000 条**（"宿主对端灌 1000 条…seq 1..1000 无空洞"），所以同样绕开了这个场景。

- **影响**：用户在双向对话里上翻历史时会**静默少看到消息**，且没有任何提示。这不是性能问题，是正确性问题——直接违背 `design.md` 质量目标「不乱序 / 不丢失」中"完整呈现"的部分。触发条件是"总行数为奇数"或"切点落在组中间"，在真实双向对话里**约有一半的翻页会命中**。

- **建议**（按改动量排序）：
  1. **游标改为复合键**：`WHERE (seq < :beforeSeq) OR (seq = :beforeSeq AND msgId < :beforeMsgId)`，DAO 与接口同时改成接收 `beforeSeq + beforeMsgId`。这与排序键 `(seq, tsSent, msgId)` 对齐，改动局部、语义正确。
  2. 或给表加 `senderDeviceId`（`design.md` 本来就要求），排序键改为 `(senderDeviceId, seq)`，游标也用复合键。改动大，但让实现回到设计文档。
  3. 不建议继续用 `seq` 单键 + `distinctBy { msgId }` 兜底——那只能掩盖重叠，不能解决跳过。

- **回归用例**：
  ```
  40 轮双向对话（每轮 in-i + out-i）+ 额外一条入站 → 81 行
  反复调 messagesBefore 直到空，断言 collected.msgId 集合 == 全量 msgId 集合
  ```
  这条用例在现有实现上会失败（漏 1 条），修好后应通过。

---

## 4 P1

### R-502 · `pendingOverflow` 在锁外赋值，存在丢失唤醒窗口

- **位置**：`protocol/.../link/PeerLink.kt:434`（`resumePending`）与 `:138`（`send`）
  ```kotlin
  // resumePending
  val deferred = mutex.withLock { /* ... 填充 pending ... */ deferredCount > 0 }
  if (deferred) pendingOverflow = true      // ← 锁外写
  signal.trySend(Unit)

  // 调度循环
  refillFromStoreIfNeeded()                  // 读 pendingOverflow（在锁内）
  ```
- **问题**：`pendingOverflow` 是普通 `var`，只有 `mutex` 保护读写（`:331`、`:350` 都在锁内），但 `:434` 在锁外写。竞态窗口：
  1. `resumePending` 在锁内填满 `pending`，判定 `deferred = true`，**退出锁**
  2. 调度循环此时跑到 `refillFromStoreIfNeeded()`，读到 `pendingOverflow = false`（还没写）→ 直接 return，不认为需要回捞
  3. `pendingOverflow = true` 写入
  4. `signal.trySend(Unit)` —— 但调度循环此刻**未必在等待 signal**

  第 4 步是关键：`schedulerLoop` 只在 `due.isEmpty()` 时 `withTimeoutOrNull(...) { signal.receive() }`。如果第 2 步之后 `due` 非空（刚好有待发消息），它会继续 `transmit` 而不消费 signal。`Channel.CONFLATED` 会保留这次 signal，下一轮空转时会消费——**多数情况下能自愈**。
- **实际风险等级**：因为 `CONFLATED` 通道 + 调度循环每轮都先调 `refillFromStoreIfNeeded`，最坏情况是"多等一个调度周期"。但若 `pending` 满且 `due` 一直非空（持续重传），signal 会被反复 `trySend` 覆盖，`pendingOverflow` 的写入最终会被下一轮 `refill` 读到——**不会永久卡死**。
- **为什么仍记为 P1**：这个字段的同步策略与文件里其它状态（`lastReceivedAt`、`cooldownPullScheduled` 都在锁内）不一致，属于 `review.md §3.2`「共享状态必须有明确同步策略，不能看起来没事」的典型。且 `send()` 路径（`:138`）是在锁内写的，两条路径写法不统一，维护者容易改错。
- **建议**：把 `:434` 移进 `mutex.withLock` 块内（返回 `Pair<Boolean, Boolean>` 或用一个 `MutableStateFlow`）。

### R-503 · UI 侧上翻加载存在重复触发与"加载中"闪烁

- **位置**：`app/.../ui/ChatScreen.kt:103-107`
  ```kotlin
  LaunchedEffect(listState, messages.size, hasMore) {
      if (!hasMore || messages.isEmpty()) return@LaunchedEffect
      snapshotFlow { listState.firstVisibleItemIndex }
          .collect { first -> if (first <= LOAD_OLDER_THRESHOLD) onLoadOlder() }
  }
  ```
- **问题一（重复触发）**：`firstVisibleItemIndex` 在 `<= 8` 的整个区间内**任何变化都会触发 `onLoadOlder()`**（例如 8→7→6 的滚动过程会连发 3 次）。`ViewModel.loadOlder()` 内部有 `loadingOlder` 卫语句挡住并发，所以不会重复请求，但每次滚动都白跑一次 `viewModelScope.launch`。建议加 `distinctUntilChanged` 后只在**进入阈值**时触发一次（例如 `filter { it <= threshold }` 配合 `conflate()`），或在 UI 侧记录"已请求过本轮"。
- **问题二（effect 重启丢订阅）**：`LaunchedEffect` 的 key 含 `messages.size`。每次加载完更早一页，`messages.size` 变化 → **effect 被取消重启动**，`snapshotFlow` 重新订阅。因为 `firstVisibleItemIndex` 在插入历史后通常仍 `<= 8`（列表被顶下去，位置保持），重启后会**立即再次触发 `onLoadOlder()`** —— 这实际上变成了"自动连翻"，用户想停也停不下来，直到 `hasMore` 变 false 或某页不足一页。
  - 这个行为在实测里表现为"上翻可一路翻到 #1"（日志如此描述），**但那是副作用而非设计**：用户滚到顶部后即使不再操作，列表也会自己把全部历史翻完。对千条历史意味着 20 次连续 DB 查询。
- **建议**：把 `messages.size` 从 key 里去掉（只留 `listState` 和 `hasMore`），并用一个 `remember { mutableStateOf(false) }` 标记"本轮已请求"，在 `messages` 变化后重置。

---

## 5 P2

| 编号 | 位置 | 问题 | 建议 |
|---|---|---|---|
| R-504 | `LanChatViewModel.kt:85` | `(older + recent).distinctBy { it.msgId }` 每次都全量拼接+去重+排序。千条历史时每次新消息到达都要重算整个列表（O(n log n)），且 `olderLoaded` 只增不减 | 改为只在 `olderLoaded` 变化时合并一次，或分成"头部/尾部"两段各自 StateFlow 后由 LazyColumn 拼接 |
| R-505 | `LanChatViewModel.kt:76` | `if (olderLoaded.value.isEmpty()) earliestLoaded.value = recent.firstOrNull()?.seq` —— 用 `olderLoaded` 是否为空来判"是否首屏"。若首屏恰好 0 条（新会话），`earliestLoaded` 保持 `null`，`loadOlder()` 直接 return（`:104`），`_hasMore` 却仍是 `true`（`:98`），UI 会永远显示"可加载"但点了没反应 | 首屏空时应把 `_hasMore = false` |
| R-506 | `ChatScreen.kt:95` | `firstComposition = info.totalItemsCount == 0` 恒为首次 true（`LaunchedEffect(latestMsgId)` 在首帧 layout 前执行）。**更正：我上一轮评审说这是缺陷，实际行为是"首次进入必定滚到底"，这正是期望行为**——`firstComposition` 起的作用是让空列表也能滚，虽有冗余但无害。真正的问题是它在每次 `latestMsgId` 变化时都重新计算 `layoutInfo`，多一次读 | 可删除 `firstComposition` 分支，或保留并注释"恒为 true 仅用于首次" |
| R-507 | `Daos.kt:49` | 子查询 + 外层排序的写法在 SQLite 上是两趟扫描，且 `LIMIT :limit` 无法被外层 `ORDER BY` 复用索引。千条时实测无问题（8 秒内 1000 条是**写入**性能，非分页查询），但 10 万条会退化 | 可接受；若后续加索引，考虑 `INDEX(convId, seq, tsSent, msgId)` 让排序完全走索引 |
| R-508 | `PeerLinkBoundaryTest.kt` f05 | `f05_连点五十次` 实际是**串行** `(1..50).map { link.send(...) }`（`suspend` 顺序调用），不是并发。用例名"连点"在 UI 语义上没问题（点击本身串行），但无法验证 `send()` 的并发安全性 | 若要验证并发，用 `async` 并发调用；若只测"连点"，在 KDoc 里注明"串行" |

---

## 6 P3

| 编号 | 位置 | 问题 |
|---|---|---|
| R-509 | `PeerLinkConfig.kt:39-42` | `init` 校验了 `maxPending`/`maxBatchPerRound`，但**没校验 `batchPacingMs >= 0`**，传负数会导致 `delay(负数)` 直接返回（Kotlin `delay` 对非正值不挂起），等于关闭节奏 |
| R-510 | `ChatController.kt:194` | `DEFAULT_PAGE_SIZE = 50` 放在 `ChatController.companion`，但它是纯 UI 分页参数，与链路无关；ViewModel 引用它形成 `ui → link` 的额外耦合 | 
| R-511 | `MessageDao.observeRecent` | 未加 `LIMIT` 参数校验：传 `limit <= 0` 时 SQLite 行为是"不限制"（负数）或返回空（0），与 `observeRecentMessages` 的语义不符 |
| R-512 | `docs/implementation-log.md` M5 表 | "上翻逐页追加，可一路翻到 #1" 把 R-503 的副作用描述成了特性。建议区分"能翻到"（能力）与"自动连翻"（行为） |

---

## 7 测试覆盖分析

| 质量目标 | 用例 | 断言强度 | 盲区 |
|---|---|---|---|
| 入参边界（空/301/超字节） | `f03` × 3 | 强（边界两侧 + 不落库断言） | — |
| 连点 50 次 | `f05` | 强（50 条 / seq 连续 / 无重复 msgId / 全离 PENDING） | 串行调用，非并发（R-508） |
| 积压不丢 | `r010_积压超过内存上限…` | 强（库里全在 / 窗口内持续重试） | — |
| 回捞后全部确认 | `r010_对端恢复应答后…` | 强（条数不减 + seq 不变） | — |
| 单轮批量 | `r110_单轮发送条数不超过配置上限` | 强（首轮恰好 5、间隔前不发、第二轮 ≤10） | — |
| 腾空位回捞 | `r010_腾出空位后…` | 中（`sentBodies.size >= 3`） | 未断言顺序 |
| 催一下（未发出无效） | `r111` | 强 | — |
| 关闭后拒绝发送 | `d06` | 强 | — |
| 重开续号 | `重新打开后…` | 强（seq 接着涨） | — |
| **双向对话分页** | **无** | — | **R-501 的 P0 就藏在这里** |
| **`pendingOverflow` 并发** | **无** | — | R-502 |
| **UI 加载去重** | **无** | — | R-503 |

> **这份测试的整体质量是历次提交里最高的**：13 例边界用例覆盖了积压、回捞、批量、续号四条真实路径，断言强度普遍到"条数 + seq + 状态"三重。唯一的系统性盲区是**分页只测了单向场景**——而这恰好是 `design.md` 里 `(senderDeviceId, seq)` 设计要求被忽略的地方。测试造数据的方式（只用 `saveIncomingIfAbsent`）无意中复刻了实现里的同一个错误假设。

---

## 8 已核对通过

| 检查点 | 结论 |
|---|---|
| 发送窗口不丢消息 | 通过：溢出留在库 `PENDING`，回捞不改变 seq |
| 正常路径零额外查询 | 通过：`refillFromStoreIfNeeded` 首行短路 |
| 单轮批量 + 节奏 | 通过：`maxBatchPerRound` / `batchPacingMs` 生效，有精确断言 |
| `resumePending` 受窗口约束 | 通过：启动时积压超限也只装 `maxPending` 条 |
| `isStarted` 语义 | 通过：关闭后为 false |
| 配置校验 | 基本通过：`maxPending`/`maxBatchPerRound` 有校验（`batchPacingMs` 缺，见 R-509） |
| Room 与 Memory 分页实现一致 | 通过：都是"倒序截断 + 升序返回"，游标语义一致（都有 R-501） |
| 自动滚动改为跟随最新 msgId | 通过：加载历史不再拽走用户（这一项修得对） |
| `selectConversation` 重置分页状态 | 通过：`olderLoaded`/`earliestLoaded`/`_hasMore` 都重置 |
| 文案与实测数字一致 | 通过：57 = 50 + 7 逐文件核实 |

---

## 9 建议的关闭顺序

1. **R-501**（分页游标改复合键 + 双向对话回归用例）→ 2. **R-503**（UI 加载去重，避免自动连翻）→ 3. **R-502**（`pendingOverflow` 入锁）→ 4. **R-505**（空会话 `hasMore`）→ 5. R-504/R-506/R-509 按迭代清理。

> 放行 M6 的最小条件：R-501 关闭，且补上"双向对话翻页不丢消息"的合同用例。**这一条必须补**——它同时是 `design.md` §5「以 `(senderDeviceId, seq)` 为排序键」的设计要求落地检查。

---

## 10 与历史评审的关系

| 历史问题 | 本提交状态 |
|---|---|
| `60d7d94` R-110（`pending` 无上限） | ✅ 已关闭（`maxPending` + `maxBatchPerRound`） |
| `64a13ce` R-018（消息查询无分页） | ⚠️ 部分（接口与 UI 已分页，但游标语义有 R-501） |
| `60d7d94` R-113/R-115（收包队列被突发打爆） | ⚠️ 缓解（`batchPacingMs`），未根治（对端 `DROP_OLDEST` 仍在） |
| `5f3f835` R-404（`ChatService.stop()` 未接线） | ❌ 未处理 |
| `5f3f835` R-402（权限只在 `onCreate` 检查） | ❌ 未处理 |
| `5f3f835` R-408（`startInForeground` 无 try/catch） | ❌ 未处理 |
| `d751677` R-301（Room 无合同用例） | ❌ 未处理（本提交新增的分页用例同样只跑 Memory） |
| `d751677` R-302（重复键无测试） | ❌ 未处理（`FrameCodecTest` 仍 11 例） |
| `fdb88f4` R-206（草稿丢失） | ❌ 未处理（`ChatScreen.kt:135` 仍 `onSend(draft); draft = ""`） |
| `fdb88f4` R-210（来源不校验） | ❌ 未处理（`PeerLink.kt:205` 仍只判 `frame.from`） |

> `implementation-log` 的遗留表把 R-020（来源校验）标为「design 范围外，写入报告'无认证'威胁模型」——这是一个**合理的范围决策**，但需要在 `test-report` 的威胁模型里真的写出来，否则答辩被问"同网段能不能伪造消息"时无法回答。目前 `test-report` 没有这一节。

---

## 11 更正上一轮评审

`code-review-5f3f835.md` R-…中我曾把 `ChatScreen.kt` 的 `firstComposition = info.totalItemsCount == 0` 判为"用错指标、恒为 true、起不到作用"。复核后更正：

- 它**确实恒为 true**，但**这不构成缺陷**——`firstComposition` 意图是"首次进入会话时滚到底"，而 `LaunchedEffect(latestMsgId)` 在首帧必然执行，恒为 true 正好实现了该意图。
- 真正的浪费是每次 `latestMsgId` 变化都重新读 `layoutInfo`，属性能微瑕（已降级为 R-506）。

这条更正不影响上一轮的 P1 结论（R-501 的 `snapshotFlow` 与它无关）。
