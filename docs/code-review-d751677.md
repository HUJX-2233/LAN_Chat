# 代码评审 · `d751677`（补 ChatStore 合同用例 + 清理 M1 评审 P2）

> **评审对象**：commit `d751677`，10 文件 / +138 −60——新增 `ChatStoreContractTest.kt`(89)、删除 `ChatStoreSeqTest.kt`(38)、`FrameCodec.kt`(12)、`MemoryChatStore.kt`(5)、`ChatStore.kt`(3)、`ChatScreen.kt`(7)、`ConnectScreen.kt`(8)、`ConversationListScreen.kt`(8)、`Theme.kt`(3)、`implementation-log.md`(25)。
> **方法**：独立 worktree 检出该提交 → 构建与单测复跑 → 逐行核对"已修清单"与 diff 的对应关系 → 对照上一轮 `code-review-64a13ce.md` 的 R-001/R-002/R-003 验收标准。
> **结论**：**本轮质量最高的提交**。它没有继续加功能，而是把 `fdb88f4` 的 P0（去重语义）用「契约注释 + 合同用例 + 迁移」固化，
> 方向完全正确。但**测试承诺未完全兑现**：合同用例声称覆盖 Room 却未配 `androidTestImplementation`，重复键拒绝这个行为变更零测试。
> 有 **0 个 P0、2 个 P1**。

---

## 1 证据

| 项 | 命令（在 `d751677` 的独立 worktree 上） | 结果 |
|---|---|---|
| 构建 | `gradlew.bat --offline :app:assembleDebug` | **BUILD SUCCESSFUL**（4s） |
| 单测 | `gradlew.bat --offline :protocol:test` | **30 / 30 PASSED**（编解码 11 + 可靠性 11 + 合同 6 + 传输 1 + 回环 1） |
| app 单测 | `:app:testDebugUnitTest` | **NO-SOURCE**（`app/src/test` 仍为空） |
| androidTest | `app/build.gradle.kts` | **无 `androidTestImplementation`，`app/src/androidTest` 为空** |

> 对照 commit message 的「30 个 protocol 单测全绿」：**与复跑完全一致**，无虚报。

---

## 2 做得好的地方

1. **契约先行**。`ChatStore.kt` 把「seq 不参与去重、返回 `true` 才允许回 ACK」写进接口文档，而不是只改实现。这正是 `R-002` 要求的"把判断依据写进契约"。
2. **删除 `ChatStoreSeqTest` 是正确决策**。新 `ChatStoreContractTest` 的 6 例完包含旧 2 例（同 seq 不同 msgId、同 msgId 重复投递），且补齐终态、并发取号、排序、pending 过滤。不养重复测试。
3. **`FrameCodec` 重复键拒绝是真正的安全加固**（`FrameCodec.kt:211`）：
   ```kotlin
   if (map.put(key, value) != null) throw ParseException()
   ```
   用 `LinkedHashMap` 的返回值判重，写法干净；注释点明「不同解析器对"后者覆盖"的处理不一致，会被用来绕过校验」，理由站得住。
4. **`MemoryChatStore` 并发容器**改得有判断力：`ConcurrentHashMap` 替代 `LinkedHashMap`，注释说明"流式读取与写入可能并发"。见 R-302 的保留意见。
5. **自动滚动不打断上翻**（`ChatScreen.kt:84-93`）解决了真实体验问题，`lastVisible >= messages.size - 2` 留了容差，边界考虑到位。见 R-303。

---

## 3 P1

### R-301 · 合同用例声称"Room 实现需跑同一组断言"，但 Room 根本没跑

- **位置**：`protocol/src/test/.../ChatStoreContractTest.kt:18` 的 KDoc
  ```
  * Room 实现需跑同一组断言（当前由模拟器真实链路抽验，见 implementation-log）。
  ```
- **问题**：这是**测试未兑现的承诺**。实际情况：
  - `app/src/androidTest` 是空目录，`app/build.gradle.kts` **连 `androidTestImplementation` 都没配**
  - `implementation-log.md` 的处理表写 `R-003 → 已补 ChatStoreContractTest 6 例`，但 `R-003` 的原文验收标准是「合同用例全绿，且 **Room 与 Memory 跑的是同一份断言**」
- **为什么这是实质缺陷**：`R-001`（P0）恰恰是 **Room 的 SQLite 唯一索引**造成的。`MemoryChatStore` 只是"对齐"了错误语义，它内部**根本没有索引**。用 Memory 实现证明 Room 修好了，逻辑上不成立。
- **现有"证据"的性质**：`50ccb09` 的 commit message 写「真实 Room 路径已验证」、日志写「模拟器真实 Room 路径」，但**没有任何可复现的自动化证据**——没有 instrumented test、没有 Robolectric、没有可执行脚本。人工点一次 ≠ 回归保障。
- **建议**（二选一）：
  - 加 Robolectric（纯 JVM、不需模拟器、CI 友好），把 `ChatStoreContractTest` 抽成 abstract base，Memory 与 Room 各继承一份
  - 或明确降级措辞：注释与日志改为"Room 实现**待补**合同用例，当前由人工抽验"
- **后续**：`5f3f835` 的 `test-report.md`「限制 3」承认了这一点（"目前只覆盖内存版"），但**仍未修**。

### R-302 · 重复键拒绝改了行为，但没有一行测试

- **位置**：`protocol/.../FrameCodec.kt:207-211`
- **问题**：新增的重复键拒绝是**协议接收路径上的行为变更**：以前 `{"v":1,"type":"PING","from":"a","from":"b"}` 会被后者覆盖后正常解析，现在整个包被丢弃。这是明确的安全决策，但：
  - `FrameCodecTest` 在 `fdb88f4` 与 `d751677` **都是 11 个 @Test，一个没加**（已核对）
  - `a05_坏包全部返回null且不抛异常` 的坏包清单不含重复键
  - `git grep 重复` 在测试目录**零命中**
- **矛盾点**：commit message 把这项列为独立改动，日志的"已修清单"也点了名（`R-…死 catch/重复键…`），但零证据。按 `R-003` 自己的标准（"没测试就分叉"），这一项应当有用例。
- **建议**：
  ```kotlin
  assertNull(FrameCodec.decode("""{"v":1,"type":"PING","from":"a","from":"b"}"""))
  assertNull(FrameCodec.decode("""{"v":1,"type":"DATA","from":"p","msgId":"m","seq":1,"body":"x","body":"y"}"""))
  ```
- **真实风险**：重复键现在**静默 drop 整个包**。若对端实现（如 `10.0.2.2` 的 Node 对端）序列化时出现重复键，表现为"消息丢失且无任何日志"——`PeerLink.receiveLoop` 里 `decode` 返回 null 是直接 `return@collect`，**不记日志**。严格化是好的，但需配合日志，否则排查成本高。
- **后续**：**截至 `5f3f835` 仍未修**（`FrameCodecTest` 仍 11 例，无重复键用例）。

---

## 4 P2

| 编号 | 位置 | 问题 | 建议 |
|---|---|---|---|
| R-303 | `ChatScreen.kt:88` | `firstComposition` 判断用了错误指标：`LaunchedEffect(messages.size)` 在首帧 layout 完成前执行，`layoutInfo` 一定为空（`totalItemsCount == 0`）→ **该变量恒为 true**，起不到"只在首帧滚动"的作用。它想防的场景（进入已有历史时停在顶部）靠 `lastVisible = -1` 兜底滚到底，也不是预期行为 | 用 `rememberSaveable` 标记"首次滚动已完成"，或用 `snapshotFlow { listState.layoutInfo.totalItemsCount }` 等首帧后再判断 |
| R-304 | `MemoryChatStore.kt:22-23` | `ConcurrentHashMap` 只保护**单次操作**，代码里全是复合操作（读-改-写）。写入侧有 `mutex` 包着所以安全；但 `observeLastMessage`/`observeMessages`/`observeConversations` 是 `revision.map { ... }`，**读时不持锁**。弱一致迭代器不只抛异常，但可能读到"写了一半"的组合状态（消息已插入、`lastMsgAt` 未更新） | 读也加锁，或在注释里写清"仅容忍弱一致快照"，别给维护者"改了容器=安全"的错误安心 |
| R-305 | `ChatStore.kt:57` 新增 `observeLastMessage` | 接口加了方法，两个实现都实现了，但**合同用例 6 例没有一例覆盖它**。`R-003` 的验收是"两实现语义一致"，新增接口方法不带用例 = 埋下一个语义分叉 | 加一例（含同 seq 不同 msgId） |
| R-306 | `docs/implementation-log.md` 新增处理表 | "已修清单"与实际改动对不上：`R-010 deviceId 懒初始化`、`R-012 floorMod`、`R-013 java.time`、`R-014 时间戳取大` 的改动都在 **`50ccb09`**，不在本提交（已用 `git log -S` 逐个核对）。表格"证据"列因此失真 | 按 commit 归属拆分，或注明"在 50ccb09 / 本次提交中" |

> 关于 R-305 的补充：`RoomChatStore` 的 SQL 是 `ORDER BY seq DESC, tsSent DESC, msgId DESC LIMIT 1`，**三个 tiebreaker 齐全**，与 `MessageOrder.COMPARATOR` 一致。`MemoryChatStore` 用 `maxWithOrNull(MessageOrder.COMPARATOR)` 也一致。两侧实现本身正确，缺的只是断言。

---

## 5 P3

| 编号 | 位置 | 问题 |
|---|---|---|
| R-307 | `ConnectScreen.kt:28`、`ConversationListScreen.kt:30` | `import android.widget.Toast` 被插在 `androidx.*` 导入组中间，破坏导入分组；IDE Optimize Imports 会重排 |
| R-308 | `Theme.kt:57` | 删掉 `isSystemInDarkTheme()` 是对的，但注释「原型只做浅色主题」仍在。当前注释与代码匹配（确实没做深色），OK。提醒：将来加深色需改 `dynamicColor` 分支，不是删一行能解决 |
| R-309 | `ChatStoreContractTest.kt:26` 等 | `@Test(timeout = 10_000)` 对纯内存操作很宽松；`并发取号不重号` 用 `Dispatchers.Default` + 20 个 `async`，高负载下仍可能超时。建议降到 2s 让失败更快暴露 |

---

## 6 测试覆盖分析

| 合同条款 | 用例 | 断言强度 | 盲区 |
|---|---|---|---|
| 重复 msgId 只落一条 | `重复msgId只落一条` | 强（返回 false + 条数） | — |
| 撞号但 msgId 不同仍入库 | `撞号但msgId不同仍然入库` | 强（返回 true + 2 条） | 正是 R-001 的回归用例，方向正确 |
| ACKED 终态不可回退 | `ACKED终态不可回退` | 中（只测入站→SENT） | 未测出站 SENT→ACKED 后再回 RETRYING |
| 并发取号不重号 | `并发取号不重号` | 强（20 并发 + 集合相等） | 只测 Memory；Room 的事务内自增未验证 |
| 排序 `(seq,tsSent,msgId)` | `乱序写入后…` | 强（同 seq 用 tsSent 定序） | 未测同 seq 同 tsSent 时用 msgId |
| pendingOutgoing 过滤 | `pendingOutgoing只返回未确认出站消息` | 强 | — |
| **Room 实现同一组断言** | **无** | — | **R-301** |
| **重复 JSON 键拒绝** | **无** | — | **R-302** |
| **`observeLastMessage`** | **无** | — | **R-305** |

---

## 7 已核对通过

| 检查点 | 结论 |
|---|---|
| `ChatStore` 契约注释与实际行为一致 | 通过：`seq` 只用于排序、`true` 才允许回 ACK，与两实现一致 |
| Room 唯一索引已删除 | 通过：`Entities.kt` 只剩普通索引 `(convId, seq)`，注释说明理由 |
| v1 → v2 迁移 | 通过：`DROP INDEX IF EXISTS index_messages_convId_seq_outgoing`，模拟器覆盖安装后历史保留 |
| `MemoryChatStore` 去重只认 msgId | 通过：`duplicateSeq` 判定已删除 |
| 删除的测试被新测试完全覆盖 | 通过：旧 2 例语义均包含在新 6 例中 |
| 复制地址 Toast 反馈 | 通过（`R-021`） |
| 自动滚动不打断上翻 | 部分通过：意图正确，实现有 R-303 缺陷 |
| `Theme.kt` 死调用清理 | 通过（`R-016`） |

---

## 8 建议的关闭顺序

1. **R-301**（补 Robolectric 或降级措辞）→ 2. **R-302**（补重复键用例 + `decode` 失败日志）→ 3. **R-305**（`observeLastMessage` 用例）→ 4. **R-303**（滚动首帧判断）→ 5. R-304/R-306 及 P3 按迭代清理。

> 放行 M3 的最小条件：R-302 关闭（行为变更必须有测试）。R-301 若选择"降级措辞"路线，必须同步修改 `implementation-log` 与 `test-report` 两处口径。

---

## 9 与前后评审的关系

| 上一轮问题 | 本提交状态 |
|---|---|
| `64a13ce` R-001（唯一索引撞号即丢） | ✅ 已修（索引 + 迁移 + 契约 + 用例） |
| `64a13ce` R-002（`false` 双重语义） | ✅ 已澄清（契约注释） |
| `64a13ce` R-003（数据层零测试） | ⚠️ 部分（Memory 有 6 例，Room 无 → R-301） |
| `64a13ce` R-018（死 catch / 重复键） | ⚠️ 已修代码，未补测试（R-302） |
| `fdb88f4` R-206（草稿丢失） | ❌ 未处理 |
| `fdb88f4` R-210（来源不校验） | ❌ 未处理 |
