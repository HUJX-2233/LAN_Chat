# 代码评审 · `60d7d94`（P2P 可靠传输协议层）

> **评审对象**：commit `60d7d94`，新增 5 文件 / 838 行——`PeerLink.kt`(345)、`PeerLinkConfig.kt`(24)、`UdpTransport.kt`(116)、`FaultInjector.kt`(28)、`PeerLinkReliabilityTest.kt`(325)。
> **方法**：独立 worktree 检出该提交 → 逐行走查协议层 → 单测强制重跑 → 对照 development.md §4.3/§6/§7 与 test-plan §5-B。
> **结论**：本提交是**整个项目质量最高的一块**，退避节奏、幂等、续传、双向并发都有可执行证据（22/22 复跑全绿）。
> 但有 **1 个 P0、6 个 P1**：最要紧的是「ACK 的语义是已持久化」这句注释在一条代码路径上不成立，
> 其次是**唯一的真实传输实现零测试且端口占用检测失效**、以及**一处会让调度协程空转的防御缺口**。

---

## 1 证据

| 项 | 命令（在 `60d7d94` 的独立 worktree 上） | 结果 |
|---|---|---|
| 单测 | `gradlew.bat --offline :protocol:test --rerun-tasks` | **22 / 22 PASSED**（5s；编解码 11 + 可靠性 11） |
| 纯 JVM | `git grep "import android" -- protocol` | 无匹配，R1 仍成立 |
| 依赖 | `protocol/build.gradle.kts` | 只有 `kotlinx-coroutines-core` + junit/coroutines-test |

---

## 2 P0

### R-101 · 「ACK = 已持久化」在一处代码路径上不成立

- **位置**：`protocol/.../link/PeerLink.kt:195-209`
- **代码**：
  ```kotlin
  // 先去重落库（事务提交），再回 ACK：ACK 的语义是"我已持久化"。
  store.saveIncomingIfAbsent(...)          // 返回值被丢弃
  sendFrame(Frame.ack(deviceId, msgId, clock.now()))
  ```
- **问题**：`saveIncomingIfAbsent` 返回 `false` 时仍照常回 ACK。`false` 在这份代码库里**不只有"重复"一种含义**——`RoomChatStore` 那边 `UNIQUE(convId, seq, outgoing)` 冲突（同 seq 不同 msgId）也返回 `false`（见上一轮评审 R-001）。于是这条路径变成：**消息没落库，却告诉对端"我收到了"**，发送方转 ✓✓。
- **触发**：对端重装/清数据后 `seq` 从 1 重来，或旧 IP 分给新设备。上一轮已确认该磁盘路径会丢消息，本提交让它叠加了"假 ACK"。
- **建议**：不要用 `Boolean` 承载两种语义。最小改动是让存储层只按 `msgId` 去重（撞号也照样入库），这样 `false` 恒等于"重复"，这里的 ACK 就重新成立；更稳妥的是让 `saveIncomingIfAbsent` 返回三态（INSERTED / DUPLICATE / REJECTED），`REJECTED` 时不回 ACK、并计入日志。
- **回归用例**：注入两条 `msgId` 不同、`seq` 相同的 DATA，断言 B 端落库 2 条；再造一条存储层拒绝的消息，断言**没有** ACK 发出。

---

## 3 P1

### R-102 · 编码失败会让调度协程 100% CPU 空转

- **位置**：`PeerLink.kt:278-280` 与 `259-276`
- **问题**：`transmit()` 在 `FrameCodec.encode(...)` 返回 null 时直接 `return`，既不推进 `attempts` 也不推进 `nextRetryAt`；`schedulerLoop` 下一轮仍把同一条判定为"到期"，且循环体内没有任何挂起点 → **死循环空转，一个核跑满，链路彻底停摆**。
- **触发面**：`send()` 有前置探测（`PeerLink.kt:110`）挡住了新消息；但 `resumePending()` 从库里读出的行**不做校验**（正文 > 300 码点、msgId > 64 字符、body 含非法内容等），库一旦被手工改过或将来加迁移就会中招。概率低，后果重（ANR 级）。
- **建议**：失败分支写 `nextRetryAt = now + config.slowRetryMs`；或把该条从 `pending` 移除并记一条"无法编码"的失败日志，避免静默空转。

### R-103 · 唯一的真实传输实现零测试，且端口占用检测被 SO_REUSEADDR 关掉

- **位置**：`protocol/.../transport/UdpTransport.kt:104-114`（`socket.reuseAddress = true` 在 `bind` 之前）
- **问题一**：Linux 的 UDP 下 `SO_REUSEADDR` 允许**第二个 socket 绑同一端口**（后绑定者抢包），不会抛 `BindException`。于是 `UdpTransport.open` 文档里写的 "@throws BindException 端口已被占用" 在实际平台上不可靠，F-02 用例（端口占用要提示）无法通过；更糟的是两个 socket 静默抢包，表现为"偶发收不到消息"，是最难查的一类问题。
- **问题二**：`PeerLinkReliabilityTest` 全程用 `BusTransport`（内存总线），`UdpTransport` **一行测试都没有**——收包循环、`close()` 的幂等、阻塞 `receive` 被 `socket.close()` 打断、缓冲溢出，全部未验证。
- **建议**：去掉 `reuseAddress = true`（默认 false 才会真正报 `BindException`），确需复用再做成参数；补一条**真实 socket** 的 loopback 集成用例：同机两端口、收发一条、`close()` 后无残留线程、重复 `close()` 不抛、端口占用抛 `BindException`。

### R-104 · 跨协程共享的四个字段没有同步

- **位置**：`PeerLink.kt:71-74` 声明，读写散在 `179`/`185`/`228-255`/`307`
- **问题**：`Mutex` 只保护了 `pending`。`lastReceivedAt`、`peerHelloReceived`、`lastResendAllAt`、`cooldownPullScheduled` 被**收包协程、心跳协程和冷却回调协程**并发读写（后者来自 `linkScope.launch`，是第三个上下文）。后果不是必现崩溃，而是"冷却期偶发失效/重复补发"这类难复现的行为差异。
- **建议**：这四个字段并进 `mutex`，或改用 `AtomicLong`/`AtomicBoolean`；评审清单 §3.2 的"共享状态必须有明确同步策略，不能看起来没事"正是针对这点。

### R-105 · 退避节奏只在"对端完全静默"时成立，测试没覆盖"在线但丢包"

- **位置**：`PeerLink.kt:218-219`（任意帧都调 `pullForwardPending`）与测试 `b02`/`b05`
- **问题**：对端在线时，**每一条收到的帧（含每 10 秒的 PONG）都会把全部未确认消息提前重发一次**。`b05` 精确断言的 `1/2/4/8/16/30` 之所以成立，是因为那个用例里对端**彻底静默**；`b02`（30% 丢包、对端在线）只断言最终全部 ACKED，不断言任何时刻。于是 development.md §6.2 的两条规则（固定退避 vs 收到任意帧立即补发）在有心跳时互相覆盖，而**没有任何用例守住这个边界**。
- **影响**：逻辑上仍满足"不丢失"，但实际发包量高于文档描述；积压 20 条时，每次心跳会多推 20 个包。答辩若被问"真的按 1/2/4/8/16/30 吗"，现有证据只能回答"对端静默时是"。
- **建议**：明确一处口径并写进文档/用例——(a) 认为"任意帧补发"优先于退避，则把 §6.2 的措辞改成"仅在无对端流量时按此节奏"；(b) 只想在"对方重新上线"时补发，则把条件从"任意帧"收窄为"离线→在线跳变"或 HELLO。

### R-106 · `nextSeq` 与 `saveOutgoing` 不是同一个事务，与契约不符

- **位置**：`PeerLink.kt:113-114`、`ChatStore` 接口
- **问题**：development.md §5 把"`nextSeq` + `saveOutgoing`"列为**必须原子**的一处边界，但接口把它们拆成两个 `suspend` 方法，实现只能各开各的事务。进程在两者之间挂掉会烧掉一个序号（对排序无害），但"契约写了三处原子、代码只做到两处"是评审会直接抓的点。
- **建议**：接口合并成 `appendOutgoing(convId, msgId, body, ts): ChatMessage`，由存储在**一个** `withTransaction` 里取号+落库；或把 §5 改成"允许空号，只需单调"。

### R-107 · 协议层零日志，演示时说不出时序

- **位置**：`PeerLink.kt` 全文（无任何日志出口）
- **问题**：development.md §9 明确要求"按链路打 `send/recv/ack/retry/heartbeat` 五类事件，演示时能讲时序"，§9 的禁止项也不包含日志。现在协议层一句日志都没有：丢包重传、离线补发这些"看不见的卖点"在真机上无法自证。
- **建议**：注入 `Logger`（如 `val log: (String) -> Unit = {}`），保持 `:protocol` 纯 JVM；五类事件各打一行，真机联调时用 `adb logcat` 直接讲时序。

---

## 4 P2

| 编号 | 位置 | 问题 | 建议 |
|---|---|---|---|
| R-108 | `PeerLink.kt:183-189` | HELLO 只回一次：对端重启后我方 `peerHelloReceived` 已是 true，不再回 HELLO → 对端永远拿不到我方设备名（PING/PONG 不携带）；双方首个 HELLO 同时丢失时也无法自愈 | 收到 HELLO 一律回一次（带冷却），或把 `name` 捎带在 PING 上 |
| R-109 | `PeerLink.kt:222-226` vs `290-298` | ACK 与 transmit 竞态：ACK 先写 ACKED，transmit 后写 SENT，目前靠 store 的"终态守卫"兜住 | 写状态前重新校验 `pending` 仍含该 msgId，把保证收回协议层内部 |
| R-110 | `PeerLink.kt:228-255` | `pending` 无容量上限；补发无批量上限，一次可发全部积压 | 加 pending 上限 + 单轮批量（如 20 条/轮） |
| R-111 | `PeerLink.kt:130-140` | `resendNow` 用 `attempts <= 0` 近似"未发出"，与文档的"只对 SENT/RETRYING 生效"存在瞬间不一致 | 直接用状态判断，或让 PENDING 也能"催" |
| R-112 | `PeerLink.kt:143-152` | `close()` 会关闭传入的 `Transport`；`job.cancel()` 后不等待，正在进行的 `store.updateStatus` 会被取消 | 明确"一个 Transport 只能给一个 PeerLink"并写进注释；或让 transport 由调用方持有 |
| R-113 | `PeerLink.kt:156-175` | 收包回调里同步做 DB 写入与回 ACK，收包与落库串行；配合 256 容量 + `DROP_OLDEST`，突发时会丢包并触发多余重传 | 收包与落库解耦（有界队列 + 单写者），或至少加大缓冲 |
| R-114 | `UdpTransport.kt:90-92` | 非关闭状态下的 `SocketException` 只 `if (socket.isClosed) return`，否则立刻重进循环，可能忙等 | 非关闭原因时也退避一下再重试 |
| R-115 | `UdpTransport.kt:34-37` | `tryEmit + DROP_OLDEST`：突发时丢的是队列里最旧的包（可能是 DATA） | 缓冲不足时用 `SUSPEND`，或按类型分优先级 |
| R-116 | `PeerLink.kt:58-59` | `linkScope` 继承调用方 dispatcher；传 Main 就会把 DB IO 跑在主线程（类本身没有约束） | 在 KDoc 里写明"必须传 IO 调度器"，或内部 `+ Dispatchers.IO`（测试用注入 clock 规避） |
| R-117 | `transport/FaultInjector.kt:23-27` | 弱网开关没有任何生产注入点（`BuildConfig.FAULT_INJECTION` 至今无人读），test-plan §6 的"应用内弱网开关"实际不可用 | W4 前把 `UdpTransport.open(..., injector = if (FAULT_INJECTION) ... else null)` 接上 |
| R-118 | `protocol/src/main/.../testing/MemoryChatStore.kt` | 测试替身放在 `src/main`，随产物一起发布 | 可接受，但建议在 README/开发文档里注明"这是给 JVM 测试与本机双端点演示用的" |
| R-119 | 测试 `c02` | "重启"复用了同一个 `BusTransport`（其 `close()` 是空操作），而真实 `UdpTransport` 关闭后 socket 已不可用，重启要重新 bind（可能被占用） | 用真实 transport 补一条"关掉再重开"的用例，或注明这是替身差异 |
| R-120 | `PeerLinkConfig.kt:16-17` | `retryDelayMs` 无参数校验，`attempts <= 0` 时取第一档（当前只在 `attempts >= 1` 处调用，暂无风险） | 加 `require(attempts >= 1)` 或 KDoc 说明 |

---

## 5 测试覆盖分析（这 11 条到底证明了什么）

| 质量目标 | 用例 | 断言强度 | 盲区 |
|---|---|---|---|
| 不丢失（正常网络） | b01 | 强（20 条全 ACKED + seq 1..20） | — |
| 不丢失（30% 丢包） | b02 | 中（只断言终态） | 不断言重传节奏；对端在线时退避被 pullForward 覆盖（R-105） |
| 不乱序 | b03 | 强（倒序注入后按 seq 升序） | 只测入站，双端合并乱序未测 |
| 不重复 | b04 / b08 | 强（重复包只落 1 条且每条都回 ACK） | — |
| 自动重发节奏 | b05 | 强（精确断言 0/1/3/7/15/31/61s） | 对端完全静默才有此节奏 |
| 上线即补发 | b06 / b08 | 强 | — |
| 重启续传 | c02 | 中 | "重启"不真实（R-119） |
| 在线判定 | heartbeat | 强（30s 静默 → 40s 判离线） | 单向可达（能收不能发）场景未测 |
| 坏包不中断链路 | a05 | 中（空包/非 JSON/4KB） | 变体少，但编解码层已另测 11 例 |

**未覆盖且值得补的**：`start()` 重复调用的幂等、`send()` 的非法入参（空/301 字）、`resendNow` 的实际效果、`close()` 之后不再发包、`saveIncomingIfAbsent` 返回 false 时是否仍回 ACK（R-101 的回归用例）。

---

## 6 已核对通过

| 检查点 | 结论 |
|---|---|
| §6.2 退避表（静默场景） | 通过，b05 精确到秒 |
| §6.3 先落库后回 ACK 的**顺序** | 通过（代码顺序与注释一致；问题在返回值，见 R-101） |
| §6.4 任意帧触发补发 + 1s 冷却 + 冷却期不丢请求（D-002） | 通过，b06/b08 覆盖 |
| §6.5 重启读 `pendingOutgoing` | 通过，c02 覆盖 |
| §6.6 心跳与在线判定（10s / 30s / 40s 判离线） | 通过 |
| §7 四态、无失败出口 | 通过（b05 断言仍停在 RETRYING 且非终态） |
| §3.2 启动幂等 / 取消 / 收包异常隔离 | 通过（`AtomicBoolean` + `SupervisorJob` + 收包 try/catch） |
| 错误策略 | 基本通过：解析失败丢弃、发送失败吞掉计入重传、无未捕获异常逃逸 |
| 时钟抽象 | 通过：`now()` 只做展示、`elapsed()` 单调计时，测试可注入虚拟时间 |

---

## 7 建议的关闭顺序

1. **R-101**（存储层去重只认 msgId，协议层补三态）→ 2. **R-103**（去掉 reuseAddress + 真实 socket 集成用例）→ 3. **R-102**（失败分支推进重试时间）→ 4. **R-104**（共享字段入锁）→ 5. **R-105 + R-107**（定退避口径、补日志）→ 6. 其余 P2 按迭代清理。

> 放行 W4 真机联调的最小条件：R-101/R-102/R-103 关闭，且补上"真实 socket 收发包 + 端口占用"两条用例。

---

### 范围外观察（评审时工作区已到 `fdb88f4`）

工作区未提交改动里已经修掉了本轮的 `reuseAddress` 与 `InetAddress` 缓存（R-103 的一半），并删掉了 `MemoryChatStore` 的 `duplicateSeq` 判定；但 **`RoomChatStore` 的唯一索引还在**，所以 R-101 和"两个实现语义不一致"仍然成立。本文结论以 `60d7d94` 的提交内容为准。
