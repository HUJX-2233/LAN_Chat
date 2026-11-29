# 代码评审 · 截止 `64a13ce`

> **评审对象**：commit `64a13ce`（feat: W1 工程骨架、协议契约与静态界面），共 49 文件 / 3514 行。
> 该提交**之后**的内容不在本轮范围内：`60d7d94`（`PeerLink` / `UdpTransport` / `FaultInjector` / 可靠性测试）与工作树里未提交的 M2 接线。
> **方法**：独立 worktree 检出该提交 → 静态走查全部源码 → 构建与单测复跑。
> **结论**：M1 的结构性门禁（能装、能跑、契约落地、R1/R2/R3）**达标**；问题集中在数据层，
> 有 **1 个 P0 + 5 个 P1**，其中 3 个属于"现在不改、W2 之后要付迁移成本"的类型。

---

## 1 证据

| 项 | 命令（在 `64a13ce` 的独立 worktree 上） | 结果 |
|---|---|---|
| 构建 | `gradlew.bat --offline :app:assembleDebug` | **BUILD SUCCESSFUL**（26s） |
| 单测 | `gradlew.bat --offline :protocol:test --rerun-tasks` | **11 / 11 PASSED**（6s，A 组编解码 + HELLO name + 四态枚举） |
| R1 | `git grep "import android" 64a13ce -- protocol` | 无匹配，`:protocol` 保持纯 JVM |
| R2 | 模块依赖 | 只有 `app → protocol`，无反向 |

---

## 2 P0（不关闭则"不丢失"承诺不成立）

### R-001 · 唯一索引把"去重"扩大成"撞号即丢"，且契约注释与实际行为不一致

- **位置**：`app/src/main/kotlin/com/lanchat/data/entity/Entities.kt:34`、`app/src/main/kotlin/com/lanchat/data/RoomChatStore.kt:88-108`、`protocol/src/main/kotlin/com/lanchat/protocol/testing/MemoryChatStore.kt:86-88`
- **契约原文**：`ChatStore.kt:34-38` 与 development.md §4.1 都写明「**msgId 已存在**返回 false，这是去重的**唯一**实现点」。
- **实际实现**：`messages` 上加了 `UNIQUE(convId, seq, outgoing)`，入库冲突就返回 false 并丢弃；`MemoryChatStore` 里多了一句 `duplicateSeq` 判定，语义与 Room 版对齐但同样超出契约。
- **后果**：同一会话内，**不同 msgId 但同 seq 的消息会被静默丢弃**。对端重装/清数据后 `lastSeq` 归 1，或旧的 IP 被分给新设备（会话标识是 `peer@ip:port`，`Prefs.kt:43`），后续消息全部撞号丢失。等 `60d7d94` 的 `PeerLink` 接上以后，"丢"还会叠加"仍回 ACK"，发送方显示已送达——这正是 P0-4「ACK 必须是已持久化」被反向实现。
- **为什么此刻必修**：现在还没有任何设备装过带数据的版本，改索引零成本；一旦进入 W4 真机联调，再改就要写 v1→v2 迁移（见 R-005）。
- **建议**：删掉 `unique = true`，`(convId, seq)` 保留普通索引供排序；去重只认 `msgId` 主键。若确实想发现"对端重号"，让存储层返回三态（INSERTED / DUPLICATE / SEQ_CONFLICT），由调用方决定是否回 ACK（SEQ_CONFLICT 不得回 ACK）。
- **回归用例**：同会话先入 `(m-old, seq=1)` 再入 `(m-new, seq=1)`，两次都返回 true、库里 2 条，列表按 `(seq, tsSent, msgId)` 仍可稳定排序。

---

## 3 P1

### R-002 · `saveIncomingIfAbsent` 的 `false` 有双重语义，调用方无法区分

- **位置**：`protocol/.../store/ChatStore.kt:34-38`、两个实现同上。
- **问题**：`false` 既表示"这条消息我已经有了"（可以安全回 ACK），又表示"序号冲突我拒绝了"（**不能**回 ACK）。合同里没写清楚，两个实现各写各的，后续接入 `PeerLink` 时必然按"重复"处理。
- **建议**：同 R-001 的三态返回值；或拆成 `exists(msgId)` + `insert`，把判断放回调用方。

### R-003 · 数据层零测试，两个实现的"语义一致"只靠人工

- **位置**：`app/build.gradle.kts:80-81`（配了 junit / coroutines-test），但 `app/src/test` 与 `app/src/androidTest` 均为空；本提交的 11 个用例全部在 `protocol` 且只覆盖编解码。
- **问题**：`RoomChatStore` 自称"语义与 MemoryChatStore 一致"，而承担"去重 / 三处事务边界 / 终态不可回退 / 排序"的**恰恰是这两个实现**，一行断言都没有。R-001 就是典型的"没测试就分叉"。
- **建议**：抽一个 `ChatStoreContractTest`（纯 JVM，跑 `MemoryChatStore`）：重复 msgId、撞号、终态回退、并发取号不重号、排序、pendingOutgoing 过滤。Room 版先用 Robolectric 或 instrumented 跑同一套断言。
- **验收**：合同用例全绿，且 Room 与 Memory 跑的是同一份断言。

### R-004 · 本提交内的文档描述了**尚未提交**的代码

- **位置**：`docs/implementation-log.md:62-69`
- **问题**：文档写「M1 期间交付的协议层（原计划 W2–W3，提前完成）」，逐条列出 `PeerLink`（ACK/重传/心跳/续传）、`UdpTransport`、`FaultInjector` 与 `PeerLinkReliabilityTest` 11 例。但**这些文件不在 `64a13ce` 里**，它们出现在下一个提交 `60d7d94`。按此提交检出，`:protocol:test` 只有 11 个编解码用例，文档里那 11 个可靠性用例一个都不存在。
- **影响**：评审/答辩时直接被问住——"你说的这 11 个用例在哪"。也会误导组员按 commit 定位问题。
- **建议**：把「M1 期间交付的协议层」整段移到 `60d7d94` 的日志里；或在 `64a13ce` 里明确标注"已在下一提交完成，见 60d7d94"。

### R-005 · 数据库没有迁移/降级策略

- **位置**：`app/src/main/kotlin/com/lanchat/data/LanChatDatabase.kt:27-30`（只有 `Room.databaseBuilder(...).build()`）
- **问题**：schema 一改（R-001 的修复就要改），已安装的旧版本启动即崩 `IllegalStateException: Room cannot verify the data integrity`。
- **建议**：二选一并写进 development.md——(a) 从 v1 起就写 Migration；(b) 明确"课程期内加 `fallbackToDestructiveMigration()`，允许清库"，并在答辩口径里说明。选 (b) 也要现在加，否则改 schema 当天才发现。

### R-006 · 清单里的前台服务类型缺 Android 14+ 的前置权限

- **位置**：`app/src/main/AndroidManifest.xml:7-9`
- **问题**：声明了 `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_CONNECTED_DEVICE`，但 `connectedDevice` 在 targetSdk 34+ 还要求**至少一个** `CHANGE_NETWORK_STATE` / `CHANGE_WIFI_STATE` / `CHANGE_WIFI_MULTICAST_STATE` / `BLUETOOTH_*` / `NFC` / `UWB_RANGING`。
- **影响**：本提交的 `ChatService` 还是空壳（`ChatService.kt:11-28`）所以不会崩；W4 一写 `startForeground(..., connectedDevice)`，Android 14/15 上立刻 `SecurityException: Starting FGS with type connectedDevice ...`。
- **建议**：补 `CHANGE_NETWORK_STATE`（本应用只需感知网络变化，无需改 WiFi）。顺手把通知渠道、`POST_NOTIFICATIONS` 运行时申请也列进 W4 清单。

---

## 4 P2（不影响 M1 门禁，按迭代清理）

| 编号 | 位置 | 问题 | 建议 |
|---|---|---|---|
| R-007 | `app/build.gradle.kts:22-31` | `FAULT_INJECTION` 两个 buildConfigField 在本提交无人读取（`FaultInjector` 在下一提交才有） | 保留但标注"W3 起生效"，避免被当成已实现 |
| R-008 | `app/build.gradle.kts:69-70` | `lifecycle-runtime-compose` / `lifecycle-viewmodel-compose` 在 M1 无任何引用 | 可延到 W2 再引 |
| R-009 | `data/entity/Entities.kt:50-59`、`data/dao/Daos.kt:71-83` | `PeerEntity` / `PeerDao` 建了但无人使用，是死表 | 接上在线状态，或先删 |
| R-010 | `data/Prefs.kt:12-15` | `deviceId` 的 getter 在首启并发调用会生成两个 UUID | 改成 `by lazy` 一次初始化 |
| R-011 | `data/Prefs.kt:43` | 会话标识 `peer@ip:port` 不含 deviceId，对端换 IP 后历史分裂 | W2 拿到 HELLO 的 deviceId 后做一次会话合并 |
| R-012 | `ui/components/Components.kt:54` | `name.hashCode().absoluteValue % size`：`Int.MIN_VALUE` 的绝对值仍是负数 → 负下标崩溃 | `Math.floorMod(hash, size)` |
| R-013 | `ui/util/TimeFormat.kt:11-12` | 共享静态 `SimpleDateFormat`（非线程安全）；`private val clock` 与 `fun clock()` 同名 | 用 `java.time.format.DateTimeFormatter`（minSdk 26 可用），属性改名 `time` |
| R-014 | `data/RoomChatStore.kt:69` vs `105` | 出站 `updateLastMsgAt` 无条件覆盖，入站 `raiseLastMsgAt` 取大 | 统一取大 |
| R-015 | `protocol/.../testing/MemoryChatStore.kt:113-131` | `observeMessages` / `observeConversations` 在锁外遍历可变 Map | 读也在锁内，或改用并发容器 |
| R-016 | `ui/theme/Theme.kt:60` | `isSystemInDarkTheme()` 空调用只为消除未用 import，深色主题静默不生效 | 删掉该行与 import，或真做深色主题 |
| R-017 | `res/values/strings.xml` | 只有 `app_name`，全部文案硬编码在 Kotlin | 至少把复用文案抽到资源 |
| R-018 | `protocol/.../FrameCodec.kt:48`、`213` | `String(bytes,…)` 不会抛，try/catch 是死代码；`FlatJson` 重复键后者覆盖 | 删死 catch；重复键按非法包处理 |
| R-019 | `protocol/.../Protocol.kt:26` | `MAX_SEQ` 未被任何代码使用 | 删除或在校验里用上 |
| R-020 | `ui/ChatScreen.kt:81-86` | `LaunchedEffect(messages.size)` 无条件滚到底，用户上翻看历史时会被拽回 | 只在"已在底部"时自动滚动 |
| R-021 | `ui/ConversationListScreen.kt:80`、`ui/ConnectScreen.kt:93` | 复制本机地址没有任何反馈 | 复制后给 Toast/Snackbar |
| R-022 | `app/build.gradle.kts:18` | 配了 `testInstrumentationRunner` 却没有任何 `androidTest` 依赖 | W4 前补，或先移除声明 |
| R-023 | `ui/ConnectScreen.kt:83-90` | "连接"按钮只做地址校验（`DemoState.connect`），并不真连 | M1 范围内正常，演示时口头说明是静态原型 |

---

## 5 已核对通过

| 检查点 | 结论 |
|---|---|
| R1 `:protocol` 无 Android 依赖 | 通过（`git grep "import android"` 无匹配） |
| R2 依赖方向 `app → protocol` | 通过 |
| §3.1 版本不符丢弃 / 坏包返回 null / 1200 字节上限 / 中文·引号·换行·emoji 往返 / 缺字段非法 | 通过（A 组 11 例，强制重跑全绿） |
| §3.3 事务边界（取号、落库、状态+attempts） | 结构上正确：三处都在 `db.withTransaction` 内 |
| §3.5 排序责任在数据层 | 通过（`MessageDao` 的 `ORDER BY seq, tsSent, msgId`；UI 不排序） |
| §3.5 四态视觉差异 / 空态 / 长文本 / LazyColumn+key | 通过 |
| Edge-to-edge（D-001） | 通过（`enableEdgeToEdge` + `systemBarsPadding`） |
| Room schema 导出 | 通过（`app/schemas/.../1.json` 已入库） |
| .gitignore | 通过（`build/`、`.gradle/`、`local.properties`、`tools/` 均已排除） |

---

## 6 建议的关闭顺序

1. **R-001 + R-005**（改索引同时定迁移策略，一次改完）→ 2. **R-003**（抽合同测试，锁住 R-001）→ 3. **R-004**（修文档，明早评审要用）→ 4. **R-002**（返回值三态化）→ 5. **R-006**（W4 前必须）→ 6. P2 按迭代推进。

> 放行 W2 的最小条件：P0 关闭 + R-003 的合同用例至少覆盖"重复 msgId / 撞号 / 终态回退"三条。

---

## 7 范围外的一处实时观察（2026-11-29 20:55）

评审期间工作区仍在推进（已到 `fdb88f4`），其中三处改动与本文结论相关，**但只改了一半**：

| 文件 | 现状 | 与本文的关系 |
|---|---|---|
| `protocol/.../MemoryChatStore.kt` | 已删掉 `duplicateSeq` 判定，去重只认 msgId | 正是 R-001 的方向 |
| `protocol/.../UdpTransport.kt` | `reuseAddress` 改为参数、默认 false，并缓存 InetAddress | 修掉了"端口占用检测失效" |
| `app/.../data/entity/Entities.kt:34` + `RoomChatStore.kt:88-108` | **仍是 `UNIQUE(convId, seq, outgoing)`，冲突即丢** | R-001 的**生产实现没改** |

后果：两个 `ChatStore` 实现现在**语义不一致**——同 seq 不同 msgId 在测试替身里能落库，在真机上仍被丢弃。R-003 想防的就是这件事。建议按 R-001 把 Room 侧一起改，并补那条"撞号仍入库"的合同用例。

> 本文其余结论均以 `64a13ce` 的提交内容为准，不受工作区后续改动影响。
