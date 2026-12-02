# 测试报告（G2 协议质量目标 · G3 后台可用 · G4 边界收敛 · G5 收口 · M7 测试结构补强）

> 对应 test-plan.md 的 A（协议与编解码）、B（可靠性与去重）、F（边界异常）、E（UI 性能）四组。
> 执行命令：`gradlew :protocol:test :app:testDebugUnitTest`（JVM）、`gradlew :app:connectedDebugAndroidTest`（设备）
> 执行时间：2026-11-29 首轮 · **2026-12-02 复跑（含 M7）**
> 结果：**JVM 86 例 + 设备 26 例全绿、0 失败**；`:app:assembleDebug` / `:app:assembleRelease` / `:app:assembleDebugAndroidTest` 均通过

---

## 0 门禁结论汇总

| 门禁 | 结论 | 证据强度 |
|---|---|---|
| G2 协议达标 | **通过** | 自动化（纯 JVM，86 例） |
| G3 后台可用 | **通过** | 自动化 + 模拟器实测 |
| G4 边界收敛 | **通过** | 自动化 + 模拟器实测 + 直查 SQLite |
| G5 收口 | **代码侧达成** | Release 包可装可收发；**真机双机与三次连跑未执行** |

> **最重要的一条限制**：G1/G3/G5 的"两台真机"证据目前全部来自模拟器 + 本机双端点（I-07）。
> plan.md 的失败线 S1/S4/S5 要求的现场演示尚未执行。答辩前必须补测，否则本报告只能证明"代码正确"，不能证明"现场能跑"。

---

## 0.1 G3（后台可用）验证结论

| test-plan 用例 | 验证方式 | 结果 | 证据 |
|---|---|---|---|
| D-01 前台服务启动 | 模拟器 + `dumpsys` | ✅ | `ChatService` 在 `dumpsys activity services` 中运行；通知 `ONGOING\|NO_CLEAR\|FOREGROUND_SERVICE`，渠道 `lanchat_link`（`m4-notification.png`） |
| D-02 锁屏期间收消息 | 模拟器息屏 60s | ✅ | `mWakefulness=Asleep` 期间心跳每 10s 正常；对端推送 DATA 后 4ms 回 ACK，解锁后消息可见 |
| C-02 待发消息杀进程后续传 | 离线发消息 → `am force-stop` → 重启 | ✅ | 停在 RETRYING 的消息在重启后自动重连并于第 7 次重试收到 ACK，UI 显示 ✓✓ |
| D-05 拒绝通知权限 | 模拟器 revoke 后启动 | ✅ | 服务照常运行，列表页显示降级横幅（`m4-degraded.png`）；文案映射有 4 条单测 |
| D-06 关闭后无残留 | 协议层 `close()` 用例 | ✅ | 见 G2 表"D-06、D-06b" |

> 限制：G3 的 D-02 是在模拟器上跑通（Doze 行为比真机宽松），**真机锁屏 5 分钟必须在 W6 终验复测**。

### G4（边界收敛）

| test-plan 用例 | 验证方式 | 结果 | 证据 |
|---|---|---|---|
| F-01 非法 IP / 空端口 | 单测 | ✅ | `EndpointTest` 3/3 |
| F-02 端口被占用 | 单测 | ✅ | `UdpTransportTest` 同端口二次绑定抛 `BindException`；关闭后可重绑 |
| F-05 连点 50 次 | 单测 + 模拟器 | ✅ | 单测：50 次调用产生 50 条、seq 严格 1..50、msgId 无重复；模拟器连点无 ANR/Crash |
| 超长 / 空白正文 | 单测 | ✅ | 空、纯空白、301 字、300 个 emoji（超字节上限）全部被拒且不落库；300 字恰好通过 |
| E-04 1000 条滚动 | 模拟器 | ✅ | 灌入 1000 条后进入聊天页只加载最近 50 条（#951 起），上翻逐页追加可翻到 #1，全程无 ANR |
| 数据完整性 | 模拟器 + 直查 SQLite | ✅ | `COUNT=1000`、`DISTINCT seq=1000`、seq 1..1000 无空洞、入站消息全部 `ACKED` |
| R-010 积压不丢 | 单测 | ✅ | `maxPending=5` + 20 条积压：窗口外留在 PENDING 不丢；对端恢复应答后全部 ACKED |
| R-110 单轮批量 | 单测 | ✅ | `maxBatchPerRound=1` 时只发队列里最早的一条，其余等下一轮 |
| ~~R-111 未发出不可催~~ | — | — | 「催一下」已移除（D-030），对应用例改为批量上限断言 |

> 未覆盖：F-03（飞行模式）与 F-04（对端卸载）需要真机现场条件，列入终验。

### G5（收口）

| 项 | 验证方式 | 结果 | 证据 |
|---|---|---|---|
| Release 包可安装可运行 | 模拟器 | ✅ | `app-release.apk` 6.7MB，`apksigner verify` 通过；安装后 `send → ack`，对端 `unique=1 dupData=0` |
| Release 不注入弱网 | dex 内容检索 | ✅ | Release dex 搜「弱网模拟 / 丢包率 / 重复率」全部 absent；Debug 全部 found；设置面板 `SeekBar` 数 0 |
| 弱网开关实际生效 | 模拟器 + 30% 丢包实测 | ✅ | 连发 20 条：对端 `unique=20 dupData=0`，App `ack=20`，期间 6 次重传 |
| 双向对话分页不丢（R-501） | 单测 + 模拟器 | ✅ | 单测 81 行上翻取空后集合相等；模拟器 80 行/40 组撞号，翻到最早 `对方第 1 条` 与 `out1` 两行都在 |
| 演示脚本 | 文档 | ✅ | `docs/demo-script.md`：3 分钟主流程 + 加演 + 失败预案 + 三个硬问题口径 |
| **真机双机演示连跑三次** | 现场 | ❌ **未执行** | 无第二台真机；失败线 S1/S4/S5 的现场证据仍缺 |

> **G5 的限制**：前五项已达成，最后一项（真机连跑三次）是 G5 的正式通过条件，当前**未满足**。
> 本报告据此把 G5 记为"代码侧达成"，不记为"通过"。

---

## 1 质量目标 → 用例对照

| 质量目标（design.md §6） | 判定标准 | 用例 | 结果 | 证据 |
|---|---|---|---|---|
| 低延迟 | 同网 RTT < 100ms | \`UdpLoopbackIntegrationTest\` 延迟样本 | ✅ | 20 条本机回环消息全部确认 **34ms**，平均约 1.7ms/条 |
| 不丢失 | 30% 丢包下零丢失全部 ACKED | B-02 | ✅ | 注入 30% 丢包（A/B 双向），20 条全部 ACKED，对端 20 条 |
| 不丢失 | 离线补发、重启续传 | B-06、B-08、C-02 | ✅ | 离线 10 分钟后收到任意帧立即补发；上下线 5 回零丢失；杀进程重启后自动补发 |
| 不乱序 | 倒序投递后 seq 升序 | B-03、Contract-排序 | ✅ | 10 条倒序注入，库内与 UI 均按 \`(seq, tsSent, msgId)\` 升序 |
| 不重复 | 重复投递只落库一次 | B-04、Contract-重复 | ✅ | 3 次重复投递只落 1 条，且每次仍回 ACK |
| 不重复（撞号） | 同 seq 不同 msgId 是新消息 | Contract-撞号、设备回归 | ✅ | 对端重装后 seq=1 的两条都入库（真实 Room 路径） |
| 不崩溃 | 坏包/超长/非法输入不崩 | A-01~A-06、EndpointTest、UdpTransportTest | ✅ | 4000B 垃圾、截断 JSON、缺字段、非法 IP、端口占用均被拒绝 |
| 不泄漏 | 关闭后无残留心跳/重发 | D-06、D-06b、start 幂等 | ✅ | close 后推进 120s 无任何发包；transport 已关闭；重复 start 只有一套心跳 |

---

## 2 A 组（协议与编解码）

| ID | 用例 | 结果 |
|---|---|---|
| A-01 | 中文/引号/换行/emoji 往返一致 | ✅ |
| A-02 | 300 字中文单包 ≤1200 字节可解回 | ✅ |
| A-02b | emoji 受单包上限约束（300 个拒绝、200 个通过） | ✅ |
| A-03 | 301 字编码被拒绝 | ✅ |
| A-04 | 版本号不符丢弃 | ✅ |
| A-05 | 截断/空包/4000B 垃圾/嵌套 JSON 均返回 null 且链路存活 | ✅ |
| A-06 | 缺 from/msgId 视为非法，ts 可缺省 | ✅ |
| A-07/A-08 | 重复 ACK / 未知 msgId 的 ACK 被忽略（PeerLink 层） | ✅（B-04 与 ACK 解析覆盖） |

## 3 B 组（可靠性与去重）

| ID | 用例 | 结果 |
|---|---|---|
| B-01 | 20 条全部 ACKED、seq 1..20 | ✅ |
| B-02 | 30% 丢包零丢失 | ✅ |
| B-03 | 倒序投递按 seq 升序 | ✅ |
| B-04 | 3 次重复只落 1 条且仍回 ACK | ✅ |
| B-05 | 重发节奏精确为 0/1/3/7/15/31/61s，无失败终态 | ✅ |
| B-06 | 离线 10 分钟收到任意帧立即补发 | ✅ |
| B-07 | 双向同时各 10 条互不阻塞 | ✅ |
| B-08 | 反复上下线 5 个来回不重复不丢失 | ✅ |
| — | 心跳在线判定（40s 静默转离线） | ✅ |
| — | 坏包不中断链路 | ✅ |

## 4 补充用例（评审驱动）

| 组 | 用例 | 结果 |
|---|---|---|
| ChatStore 合同（JVM / MemoryChatStore） | 21 例：重复 msgId / 撞号入库 / ACKED 终态 / 并发取号 / 本地序号排序 / pendingOutgoing / 取号落库同事务 / 最近 N 条 / 上翻分页 / 双向撞号上翻 / 会话改名 4 例 | 21/21 ✅ |
| **ChatStore 合同（设备 / RoomChatStore）** | **与上面同一份断言，真实 SQLite 路径**（M7） | **21/21 ✅** |
| **Room 迁移 v1→v4** | **v1→v2 唯一索引消失、v2→v3 按旧序补 localOrder、空会话补 0、v3→v4 alias 为 NULL、v1 直升 v4 数据完整**（M7） | **5/5 ✅** |
| 生命周期 | 关闭停止心跳与重发 / 幂等关闭 / 关闭后拒绝发送 / start 幂等 / 重开 seq 接着增长 | 5/5 ✅ |
| 传输 | 同端口二次绑定抛 BindException（F-02）/ 关闭后可重新绑定同一端口 | 2/2 ✅ |
| 输入校验 | 合法地址解析、非法 IP/端口全部拒绝（F-01） | 3/3 ✅ |
| 前台服务文案 | 未连接 / 在线 / 离线（不得声称即时送达）/ 链路异常带原因 | 4/4 ✅ |
| 边界与积压 | 空白/超长/emoji 拒绝、连点 50 次、积压窗口、单轮批量、坏配置立即失败 | 13/13 ✅ |
| UI 纯函数 | 滚到底策略 9 例（D-025/D-026）、重试文案 4 例（D-029） | 13/13 ✅ |

**执行明细（2026-12-02 复跑，本机实测）**

```
:protocol:test :app:testDebugUnitTest  → 86 例, 0 失败
  FrameCodecTest 11 / PeerLinkReliabilityTest 14 / PeerLinkBoundaryTest 17
  ChatStoreContractTest 21 / UdpTransportTest 2 / UdpLoopbackIntegrationTest 1
  ServiceStatusTextTest 4 / BottomScrollPolicyTest 9 / RetryLabelTest 4 / EndpointTest 3

:app:connectedDebugAndroidTest (Pixel_6_API35) → 26 例, 0 失败（6.6s）
  RoomChatStoreContractTest 21 / LanChatDatabaseMigrationTest 5
```

> **口径变化（M7）**：此前"21 条合同断言"只证明内存替身符合预期，线上跑的 Room 实现没有自动化覆盖。
> 现在同一份 `ChatStoreContract` 由 `MemoryChatStore` 与 `RoomChatStore` 各跑一遍，
> 迁移链也有 `runMigrationsAndValidate` 的结构校验。test-report 限制 3 的一部分已关闭。

---

## 5 门禁结论与限制

- **G2 结论：通过（自动化口径）**。五条质量目标均有可执行用例，且无偶发失败。
- **G3 结论：通过（自动化 + 模拟器口径）**。前台服务、锁屏收消息、杀进程续传、权限降级四项均实测通过。
- **G4 结论：通过（自动化 + 模拟器口径）**。F 组可自动化项全绿，1000 条历史分页加载无 ANR，直查 SQLite 的数据完整性验证通过。
- **限制 1**：低延迟结论来自 JVM 回环，是真实 LAN 的代理指标；真机 RTT 需在 W5/W6 复测并写入终稿。
- **限制 2**：UI 200 条连发不掉帧属 E 组剩余项，本报告未覆盖帧率数据。
- **限制 3**：~~Room 实现与内存实现共用同一份断言目前只覆盖内存版~~ **已在 M7 关闭**：`RoomChatStoreContractTest` 对真实 SQLite 跑同一份 21 条断言，另加 5 条迁移用例。
- **限制 4**：G3 的锁屏用例在模拟器上执行，Doze 行为比真机宽松；D-02 的"锁屏 5 分钟"须在 W6 用真机复测。
- **限制 5**：F-03（飞行模式）、F-04（对端卸载长期离线）需真机现场条件，未在本轮执行。
- **限制 6（M7 新增）**：仍无 Compose UI 测试。滚动/键盘/改名后的界面表现靠模拟器手工验证，
  改 `ChatScreen.kt`（如 D-025/D-026 的滚动逻辑）不会被自动化拦下，只能靠 `BottomScrollPolicy` 纯函数的 9 条单测兜住策略部分。
