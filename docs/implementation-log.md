# 实现日志（里程碑与偏差记录）

> 本文记录「按 plan.md 落地」过程中实际观测到的结果、与文档的偏差、缺陷与环境问题。
> 文档冲突时：排期以 plan.md 为准，契约以 development.md 为准，本文只记录实现事实。
> **记录规范**：每个里程碑必须记录「产物 / 验证命令与结果 / 偏差 / 缺陷 / 风险」；
> 每个缺陷用 D-xxx 编号记录「现象 / 根因 / 修复 / 回归用例」；环境问题用 E-xxx。

---

## 1 环境实测（2026-11-29）

| 项 | 实测值 | 说明 |
|---|---|---|
| JDK | Temurin 17.0.18 | JAVA_HOME 未设置，PATH 中的 java 可用 |
| Gradle | wrapper 8.14.3（发行版本地缓存已存在） | `gradle wrapper --no-validate-url` 生成，避免离线校验失败 |
| AGP / Kotlin | 8.7.3 / 2.0.21 | 与本地缓存一致 |
| Compose | BOM 2024.10.01 + compose 编译器插件 2.0.21 | |
| Room | 2.6.1 + KSP 2.0.21-1.0.28 | schema 导出到 `app/schemas` |
| Android SDK | `D:\Android\Sdk`（compileSdk 35 / minSdk 26 / targetSdk 35） | `local.properties` 不入库，需各机自行配置 |
| 设备 | 无真机，仅有 Pixel_6_API35 模拟器 | 双机链路用「本机双端点 UDP」验证（plan.md P-B4） |
| 内存 | 宿主提交余量约 4GB，模拟器约占 2.5GB | 构建与模拟器**不能同时运行**（见 E-002） |

---

## 2 与设计文档的偏差（评审时需确认）

| 编号 | 偏差 | 理由 |
|---|---|---|
| I-01 | 300 字上限之外，增加「编码后单包 ≤ 1200 字节」的实际校验 | 300 个 emoji 是 1200 字节正文，加报文头必然超限；只按字数校验会在发送阶段才失败。发送前用 `FrameCodec.encode` 探测，超限直接提示，仍不做分片（design.md D9） |
| I-02 | HELLO 增加可选 `name` 字段（≤32 字） | 会话列表要显示对方设备名，原协议只有 deviceId。可选字段，版本号仍为 1，旧端忽略未知字段 |
| I-03 | 消息排序固定为 `(seq, tsSent, msgId)` 升序 | development.md §4.1 要求 seq 升序；跨方向同序号时用 tsSent 定序，时间戳不参与主序（design.md D3） |
| I-04 | `UdpTransport` 放在 `:protocol` 而非 `:app/net` | `:protocol` 是纯 JVM，`java.net` 不引入 Android 依赖（R1 仍成立）；放这里才能跑 JVM 双端点集成测试与 P-B4 演示 |
| I-05 | 未申请 `NEARBY_WIFI_DEVICES` | 应用不读取 WiFi 信息，只用网卡枚举取本机 IPv4，避免无谓的运行时权限 |
| I-06 | review.md 的「五种状态」按笔误处理 | development.md §7 与课程要求均为四态：发送中 / 已发出 / 已被确认 / 待重发 |

---

## 3 里程碑记录

### M1 · W1 门禁 G0（工程骨架 + 契约 + Room + 静态 UI）

| 项 | 结果 |
|---|---|
| 产物 | `:protocol`（Frame/FrameCodec/ChatStore/Transport/Clock/MemoryChatStore）、`:app`（Room 三表 schema、静态两级页面、设置与新建会话） |
| 构建 | `./gradlew :app:assembleDebug` 成功，APK 约 10.2MB，`apksigner verify` 通过 |
| 单测 | `./gradlew :protocol:test`：编解码 11 例全绿（A-01~A-06 + HELLO name + 四态枚举） |
| R1 检查 | `:protocol` 无 `import android.` |
| R2 检查 | `:app` 依赖 `:protocol`，反向无依赖 |
| UI 走查 | 三屏截图：`docs/screens/m1-list.png`、`m1-chat.png`、`m1-connect.png` |
| 门禁结论 | **通过**（2026-11-29，模拟器 Pixel_6_API35） |

#### M1 UI 走查记录

| 屏幕 | 验证内容 | 结论 |
|---|---|---|
| 会话列表 | 标题、设置入口、本机地址卡片（`10.0.2.15:50001`）、会话行（头像/在线点/预览/时间）、空态、新建按钮 | 通过 |
| 聊天页 | 顶部返回 + 在线点 + 对端地址；四态尾标全部可见（发送中 / 已发出 / 待重发·已重试 3 次 / 已确认）；300 字计数；输入栏 | 通过 |
| 新建会话 | 本机地址、对方地址输入、连接按钮、连接前提提示 | 通过 |

> 走查方式：`am start` 启动后先用 `uiautomator dump` 校验文本节点与 bounds，再按 bounds 点击并 `screencap`，避免按估算坐标误触。

#### M1 期间交付的协议层（原计划 W2–W3，提前完成；随后以 `60d7d94` 单独提交）

| 模块 | 说明 |
|---|---|
| `PeerLink` | 序号分配、发送、ACK、1/2/4/8/16s→30s 无限重传、任意帧触发补发（1s 冷却，冷却期请求延迟补发）、心跳与在线判定、重启续传 |
| `UdpTransport` | 固定端口 bind、复用同一 socket、不 connect（design.md D2）；异常吞掉由重传补偿 |
| `FaultInjector` | 丢包/重复/延迟注入，固定随机种子；仅 Debug 注入 |
| 测试 | `PeerLinkReliabilityTest` 11 例：B-01~B-08、C-02、heartbeat、A-05（链路级坏包） |

### M3 · W3 门禁 G2（协议质量目标）

| 项 | 结果 |
|---|---|
| 产物 | 五条质量目标对应的自动化用例；测试报告 `docs/test-report.md` |
| 用例 | **36 个全绿**（protocol 33 + app 3）：编解码 11、可靠性 14、合同 6、传输 1、回环集成 1、输入校验 3 |
| 低延迟 | 本机回环 20 条全部确认 34ms（平均约 1.7ms/条） |
| 不泄漏 | close 后推进 120s 无任何发包；transport 已关闭；重复 start 只有一套心跳 |
| 门禁结论 | **G2 通过**（自动化口径；真机 RTT 与 E 组 UI 指标留待 W5/W6） |

### M2 · W2 门禁 G1（单链路打通）

| 项 | 结果 |
|---|---|
| 产物 | `ChatController`（Transport/PeerLink 生命周期）、`LanChatViewModel`（真实数据流）、`AppNav` 接真实链路；删除 W1 的 `DemoState` |
| 数据绑定 | Room 会话/消息 → 会话列表预览与聊天页气泡；发送即落库（PENDING）→ 后台发出 → 收到 ACK 变"已确认" |
| 真实链路验证 | 模拟器 App ↔ 宿主 Node 对端（`10.0.2.2:50002`）：HELLO 互通、对端名"宿主对端"显示、消息 ACK、双向收发 |
| 自动化验证 | `UdpLoopbackIntegrationTest` + `ChatStoreContractTest` + `UdpTransportTest`：当前 **30 个 protocol 单测全绿** |
| 持久化验证 | 强杀进程重启后，会话与消息仍在（列表预览"宿主对端回复 #1"） |
| 截图 | `docs/screens/m2-chat-connected.png`、`docs/screens/m2-list.png` |
| 门禁结论 | **G1 通过（以"本机双端点"替代双真机，见 I-07）** |

#### G1 验证方式说明（I-07）

现场没有第二台真机，链路证据分三层：
1. **协议层**：真实 UDP 回环集成测试，覆盖 bind/收包/ACK/重传；
2. **应用层**：模拟器 App 与宿主 Node 对端互通，覆盖 UI、Room、HELLO 名字、在线状态；
3. **真机**：待有空闲设备时按 test-plan.md A/B 组抽验；答辩前必须补测，报告如实标注。

### M4 · W4 门禁 G3（后台可用）

| 项 | 结果 |
|---|---|
| 产物 | `ChatService` 真实前台服务（通知渠道 + 链路状态通知 + 手动恢复链路）、`ServiceStatusText`、`MainActivity` 通知权限申请与降级、`ChatController.restoreLastConnection()` 与连接串行化 |
| 构建 | `./gradlew :app:assembleDebug` 成功，APK 10.1MB，`apksigner verify` 通过 |
| 单测 | **42 个全绿**（protocol 35 + app 7）；新增 `ServiceStatusTextTest` 4 例 |
| 前台服务 | `dumpsys activity services` 显示 `ChatService` 运行；`dumpsys notification` 显示 `ONGOING\|NO_CLEAR\|FOREGROUND_SERVICE`，渠道 `lanchat_link` |
| 锁屏收消息 | 屏幕 `mWakefulness=Asleep` 期间心跳每 10s 正常发送；对端推送 DATA 后本机 **4ms 内回 ACK**，解锁后消息在列表中可见 |
| 杀进程续传 | 离线时发一条停在 RETRYING → `am force-stop`（pid 2772→4126）→ 重启 App 自动重连，第 7 次重试收到 ACK，UI 显示 ✓✓ |
| 通知权限降级 | 拒绝通知权限后服务照常运行，列表页出现"通知权限未开启：后台连接仍会保持，但通知栏看不到运行状态" |
| 截图 | `docs/screens/m4-notification.png`（通知栏常驻）、`docs/screens/m4-degraded.png`（权限降级） |
| 门禁结论 | **G3 通过（自动化 + 模拟器口径）**；真机 Doze 与真机锁屏留待 W6 终验复测 |

#### M4 实现要点

| 点 | 说明 |
|---|---|
| 服务职责 | 只做"钉住进程 + 显示状态"，链路与心跳仍在 `ChatController` 的进程级 scope，避免服务与链路两套生命周期 |
| 恢复时机 | `MainActivity` 冷启动 + 服务 `START_STICKY` 重启各调一次 `restoreLastConnection()`，内部按 `prefs.peerHost/peerPort` 重连并续传 |
| 连接串行化 | `connect()` 用 `Mutex` 包住"断开 + 建链"，UI 连点、聊天页自动重连、服务恢复并发时不会建出两个 socket；已连同一对端时直接返回 |
| 端口占用 | 服务恢复失败会 `stopSelf()`，不会留下一个"通知写着已连接、实际没链路"的僵尸服务 |
| 权限降级 | Android 13+ 未授权时 `startForeground` 仍可执行，仅通知不可见；UI 用 Compose 可观察状态显示降级横幅 |

### M5 · W5 门禁 G4（边界收敛）

| 项 | 结果 |
|---|---|
| 产物 | `PeerLinkConfig` 增 `maxPending` / `maxBatchPerRound` / `batchPacingMs`；`PeerLink` 实现发送窗口 + 空位回捞 + 单轮批量；`ChatStore` 增 `observeRecentMessages` / `messagesBefore`；聊天页改分页加载 |
| 单测 | **57 个全绿**（protocol 50 + app 7）；新增 `PeerLinkBoundaryTest` 13 例、合同分页 2 例 |
| 1000 条历史 | 宿主对端灌 1000 条，约 8 秒内全部入库并回 ACK；库内 `COUNT=1000 / DISTINCT seq=1000 / seq 1..1000 无空洞 / 入站全部 ACKED` |
| 首屏分页 | 进聊天页只加载最近 50 条（首条 #951），上翻逐页追加，可一路翻到 #1 |
| 滚动性能 | 上翻到最早一条全过程 **无 ANR、无 Crash**；列表用稳定 key，不重排 |
| 积压窗口 | `maxPending=5` 时第 6 条起留在库里，对端恢复应答后由 `refillFromStoreIfNeeded()` 按 seq 捞回并全部 ACKED（有自动化用例） |
| 门禁结论 | **G4 通过（自动化 + 模拟器口径）**；F 组剩余项（F-03 飞行模式、F-04 对端卸载）待真机/现场复测 |

#### M5 实现要点

| 点 | 说明 |
|---|---|
| 发送窗口 | `pending` 超过 `maxPending` 时不丢消息：消息已落库，留在 PENDING，等窗口有空位再捞回 |
| 空位回捞 | 只在确有溢出时读 `pendingOutgoing`，正常路径零额外查询 |
| 单轮批量 | 每轮最多 `maxBatchPerRound` 条；打满一轮后 `batchPacingMs` 停顿，避免对端收包队列被突发打爆 |
| 分页 | 首屏 `observeRecentMessages(50)`，上翻 `messagesBefore(beforeSeq)`；`earliestLoaded` 作为游标，取回不足一页即判定到头 |
| 滚动锚点 | 自动滚到底改为跟随"最新消息 msgId"变化，加载更早历史不会把用户从历史里拽走 |

### M6 · W6 门禁 G5（收口）

| 项 | 结果 |
|---|---|
| 弱网开关（R-117） | **已接线**：`Prefs.faultDropPercent/faultDuplicatePercent` + `ChatController` 按 `BuildConfig.FAULT_INJECTION` 构造 `FaultInjector` + 设置面板滑块（仅 Debug 渲染） |
| 弱网实测 | 设 30% 丢包后连发 20 条：对端 `unique=20 dupData=0`，App 侧 `ack=20`、期间 6 次重传 → **零丢失、零重复、全部确认** |
| 来源校验（R-210） | 收包校验 `datagram.host/port`，外来包丢弃；3 例回归 + 真实 UDP 不误杀 |
| 分页游标（R-501，P0） | 改复合键 `(seq, tsSent, msgId)`；双向对话 81 行回归用例；模拟器 80 行/40 组撞号复验通过 |
| 上翻闸门（R-503） | 修掉自动连翻；第一次修复引入"翻不动"的反向回归，模拟器实测卡在第 16 条后改正 |
| 合同用例补强 | `observeLastMessage` 3 例（乱序写入取最大 seq、同 seq 定序、空会话） |
| 滚动首帧 | 用 `rememberSaveable` 标记首次定位，修掉 `totalItemsCount == 0` 恒为真的误判（R-303） |
| 提交纪律 | `review.md §5` 增加硬性门禁：跨模块接口变更必须跑 `:app:assembleDebug`（R-401 教训） |
| 单测 | **64 个全绿**（M6 当时的数字；D-023~D-030 之后为 86，见 M7） |
| Release 包 | `app-release.apk` 6.7MB，`apksigner verify` 通过；安装后可正常收发（`send → ack`，对端 `unique=1`） |
| Release 洁净性 | dex 中搜索「弱网模拟 / 丢包率 / 重复率」全部 absent，Debug 包全部 found；设置面板 `SeekBar` 数量 0 |
| 演示脚本 | `docs/demo-script.md`：3 分钟主流程 + 加演 + 失败预案 + 四个硬问题口径 |
| 门禁结论 | **G5 未达成**——演示连跑三次从未执行，失败线 S1/S4/S5 无现场证据（2026-12-04 修订，原记为"代码侧达成"属表述误导） |

### M7 · 测试结构补强（G5 之后，2026-12-02）

门禁已过，但 G5 报告里自认的两个缺口是结构性的：合同断言只跑内存替身、迁移 SQL 没有回归保护。
本节记录把它们补成自动化。

| 项 | 结果 |
|---|---|
| 缺口定位 | 21 条 `ChatStoreContractTest` 断言只作用于 `MemoryChatStore`；`RoomChatStore` 靠人工抽验。v1→v4 三个迁移只手工跑过一次 sqlite3（test-report 限制 3） |
| 共享 suite | 新增 `:protocol-test` 模块（纯 JVM 库，不进 APK），合同断言全部挪进 `ChatStoreContract` 抽象基类 |
| JVM 侧 | `:protocol` 的 `ChatStoreContractTest` 改为继承基类、只实现 `newStore()`，21 例照旧全绿 |
| Android 侧 | 新增 `app/src/androidTest/.../RoomChatStoreContractTest`，继承**同一个基类**，对真实 `RoomChatStore`（内存库）跑同一份断言 |
| 迁移测试 | 新增 `LanChatDatabaseMigrationTest` 5 例，用 `MigrationTestHelper` 逐跳 `runMigrationsAndValidate`（会比对表结构，不只是跑 SQL） |
| 迁移断言 | v1→v2 唯一索引消失且同 seq 两条能共存；v2→v3 乱序写入的历史按旧排序补号成连续 `localOrder`、会话 `lastLocalOrder` 取最大值、空会话为 0；v3→v4 历史 `alias` 为 NULL；v1 直升 v4 数据一条不少 |
| 配套改动 | `LanChatDatabase.MIGRATIONS` 对外暴露（必须定义在三个 Migration 之后，否则 Kotlin 按序初始化会拿到 null）；`androidTest` 源集挂上 `app/schemas` 供 `MigrationTestHelper` 读历史 schema |
| 执行 | `./gradlew :app:connectedDebugAndroidTest` → **26 例全绿**（21 合同 + 5 迁移），Pixel_6_API35，耗时 6.6s |
| JVM 回归 | `./gradlew :protocol:test :app:testDebugUnitTest` → **86 例全绿、0 失败** |
| 剩余缺口 | 仍无 Compose UI 测试（滚动/键盘/改名交互）、无真机用例；这两块继续挂第 6 节 |

### 环境问题（续）

### E-004 · 用 adb 给输入框打中文
- **现象**：`adb shell input text` 只支持 ASCII，中文无法直接注入。
- **处置**：App→对端方向用 ASCII 文本验证；中文正文由宿主对端下发，App 正确渲染并回 ACK。中文字节级正确性由 `FrameCodecTest` 与 A/B 组用例覆盖。

---

## 4 缺陷记录

### D-001 · 状态栏与标题栏重叠
- **现象**：Android 15（targetSdk 35）强制 edge-to-edge，Compose 内容绘制到状态栏下方，"会话"标题与系统时间重叠。
- **根因**：未处理 WindowInsets。
- **修复**：`enableEdgeToEdge()` + 根容器 `systemBarsPadding()`。
- **回归**：模拟器截图确认。

### D-002 · "离线恢复立即补发"的冷却窗口会吞掉补发请求
- **现象**：B-06 用例失败——离线 10 分钟后注入 HELLO，消息仍停在 RETRYING。
- **根因**：`pullForwardPending()` 在 1s 防 ACK 风暴冷却期内直接 return；恰好冷却期内到达的"对方上线"信号被丢弃，下一次补发要等 30s 轮询。
- **修复**：冷却期内不丢请求，改为在冷却结束时延迟补发一次（`cooldownPullScheduled` 去重）。
- **回归**：B-06 PASSED。

### D-003 · 本机地址显示"未连接局域网"（模拟器首启）
- **现象**：列表页本机地址显示"未连接局域网:50001"。
- **根因**：冷启动时网络栈尚未就绪，网卡枚举返回空；且无重试/兜底。
- **修复**：`NetworkInfo` 增加 `ConnectivityManager` 兜底与日志；重启后日志确认 `网卡 eth0 地址 10.0.2.15`。
- **回归**：列表页截图显示 `本机地址 10.0.2.15:50001`，PASSED。

### D-004 · 心跳离线判定时序
- **现象**：heartbeat 用例按 31s 断言失败。
- **根因**：离线条件是"距上次收帧 > 30s"，且只在心跳回路上检查；第 4 个心跳周期（40s）才判定，31s 时未到检查点。
- **修复**：以 development.md §6.6 的"t=40s 起判定离线"为准，修正用例推进到 41s；代码不变。
- **回归**：heartbeat PASSED。

### D-005 · 同 seq 的新消息被静默丢弃却仍回 ACK（评审 R-001，P0）
- **现象**：去重实际按 `(convId, seq, outgoing)` 唯一索引，而不是 `msgId`。对端卸载重装后 seq 从 1 重来，新消息被唯一索引拒收，但 `PeerLink` 不看返回值照常回 ACK → 发送方显示 ✓✓、消息永久丢失。
- **根因**：把"重号兜底"做成"唯一约束拒绝入库"，并把"msgId 重复"与"seq 冲突"混成同一个 false。
- **修复**：删除该唯一索引，只保留 `INDEX(convId, seq)` 普通索引；去重只认 msgId 主键；数据库升级到 v2 并带 `MIGRATION_1_2`。
- **回归**：`ChatStoreSeqTest`（同 seq 不同 msgId 两条都落库）；模拟器真实 Room 路径：对端发两条 `seq=1`、不同 msgId 的消息，App 显示两条且各回 ACK（截图 `m2-seq-conflict.png`）。

### D-006 · 端口占用永远不会报错（评审 R-002，P1）
- **现象**：`UdpTransport` 在 bind 前设置 `SO_REUSEADDR`，UDP 下允许两个 socket 绑同一端口并静默抢包，`BindException` 分支成死代码，F-02 无法通过。
- **修复**：默认不开启 `SO_REUSEADDR`（新增可选参数，仅特殊场景显式打开）。
- **回归**：`UdpTransportTest` 同端口二次绑定抛 `BindException`。

### D-007 · 编码失败导致调度协程空转（评审 R-004，P1）
- **现象**：`transmit` 编码失败直接 return，不推进 attempts/nextRetryAt；调度循环会反复选中同一条消息且无挂起点。
- **修复**：失败分支写入 30s 退避并更新状态；并在写状态前重新确认消息仍在 pending 中（同时修 R-008 的 ACK 竞态）。

### D-008 · 历史会话无法发送但横幅在骗人（评审 R-005，P1）
- **现象**：只有活动会话能发消息；其他会话发送抛异常只弹 Toast，横幅却写"每 30 秒自动重试"。
- **修复**：打开历史会话自动 `ensureConnected(convId)`（用会话里保存的 IP:端口重连）；无链路时显示蓝色"未连接，点击重新连接"横幅并禁用输入框，不再复用离线横幅文案。
- **回归**：模拟器从"重装对端"切回"宿主对端"历史会话，自动重连并显示"在线 · 10.0.2.2:50002"。

### D-009 · 连接协程与 socket 资源泄漏（评审 R-006/R-007，P1）
- **现象**：每次 connect 在进程级 scope 上起一个永不结束的 online 采集协程；connect 被取消时已 bind 的 socket 无人关闭。
- **修复**：保存 `onlineJob` 并在 disconnect/重连时取消；connect 捕获 `CancellationException` 时关闭链路与 socket 后再抛出。

### D-010 · 其余 P2 代码项批量修复（评审 R-009/012/013/014/015/016/017/019/021/022）
- `lastResendAllAt`/`cooldownPullScheduled` 并入 mutex；`deviceId` 改 `by lazy`；出站消息时间戳改取大；时间格式化改 `java.time`（线程安全）；头像哈希改 `Math.floorMod`；会话预览改用"最后一条"专用查询；聊天消息流由 `selectedConv` 派生（不在组合期改状态）；`InetAddress` 缓存；删除死常量 `MAX_SEQ`；"催一下"只对已发出过的消息显示。

### D-011 · 前台服务权限（评审 R-003，P1，M4 前必须处理）
- **修复**：清单增加 `CHANGE_NETWORK_STATE`（Android 14+ 的 `connectedDevice` 前台服务要求并发能力权限之一）；M4 已实装 `ChatService`（通知渠道 + `startForeground` + `START_STICKY` 恢复链路）并在模拟器验证。

### D-012 · 通知权限拒绝后降级提示不显示（M4 自测发现）
- **现象**：拒绝 Android 13+ 通知权限后，列表页的降级横幅始终不出现，日志里却已有"未授予通知权限"记录。
- **根因**：`MainActivity.permissionDenied` 是普通 `var` 字段，权限回调改它不会触发 Compose 重组。
- **修复**：改为 `by mutableStateOf(false)`，让 `LanChatRoot(notificationDenied = ...)` 能观察到变化。
- **回归**：模拟器拒绝权限后横幅正常显示（截图 `m4-degraded.png`）；`ServiceStatusTextTest` 覆盖文案状态映射。

### D-013 · 启动后一直重连到一个不存在的对端（M5 自测发现）
- **现象**：`prefs.peerPort` 停在 `50003`（一个早期测试遗留地址），每次冷启动 `restoreLastConnection()` 都去连 50003，日志里反复出现该会话的重试，而真实对端在 50002。
- **根因**：`connect()` 在**建链成功后立刻**写 `prefs.peerHost/peerPort`，不区分"真能通"与"只是把 socket 建起来了"。点开一个早已失效的历史会话，死地址就被记成下次启动的自动重连目标。
- **修复**：改为等 `peerLink.online` 首次为 true（即真的收到过对端帧）再写 prefs。
- **回归**：清空 App 数据后手动连 50002 → `heartbeat online` → 发一条 → `ack msgId=... attempts=1`，对端 `unique=1`；杀进程重启不再连死地址。

### D-014 · 收到任意主机的包都会落库并回 ACK（评审 R-210，安全）
- **现象**：`PeerLink` 只校验 `frame.from != 自己`，不校验数据报来源。固定端口 50001 下，内网任意主机发来的包都会被落库并回 ACK。
- **修复**：`receiveLoop` 增加来源校验（端口必须等于 `peerPort`，主机字符串或解析后 IP 必须等于 `peerHost`），外来包丢弃并记 `drop-foreign` 日志。由 `PeerLinkConfig.verifySource` 控制，**生产默认开启**；内存总线替身显式关闭。
- **回归**：`PeerLinkBoundaryTest` 3 例——外来主机被丢、端口不符被丢、来源匹配正常落库并回 ACK；真实 UDP 下发送一条仍正常 `ack`，证明没有误杀。

### D-015 · 分页游标用单键 seq，双向对话上翻静默丢消息（评审 R-501，P0）
- **现象**：出站与入站的 `seq` 是两个独立单调序列，同一会话里同一 `seq` 对应两行。`messagesBefore` 用 `seq < beforeSeq` 做游标，当切点落在某个撞号组的第二行时，该组第一行被永久跳过。
- **为什么此前的实测没发现**：分页合同用例与 1000 条实测都是**单向灌入**（seq 全唯一），与真实双向对话形态不同。
- **修复**：游标改为复合键 `(seq, tsSent, msgId)`，与 `MessageOrder.COMPARATOR` 排序键完全对齐：
  - `ChatStore.messagesBefore(convId, beforeSeq, beforeTsSent, beforeMsgId, limit)`
  - Room DAO 用三段 OR 条件；`MemoryChatStore` 直接用 `MessageOrder.COMPARATOR` 比较
  - Controller/ViewModel 的游标由 `Long` 改为 `ChatMessage`
- **回归**：`双向对话上翻到底不丢任何一条`——40 轮双向 + 额外一条入站 = 81 行，反复上翻直到取空，断言取到的 msgId 集合等于全量集合且无重复。
- **模拟器复验**：40 入站 + 40 出站 = **80 行、40 组撞号**，上翻到最早能看到 `对方第 1 条` 与 `out1` 两行都在。

### D-016 · 上翻加载会"自动连翻到底"（评审 R-503，P1）
- **现象**：`LaunchedEffect` 的 key 含 `messages.size`，加载一页后 effect 重启、位置仍在阈值内 → 立即再加载，列表自己把全部历史翻完，用户想停也停不下来。
- **修复**：改用"每页到达后放行一次请求"的闸门（`requestGate`）+ `distinctUntilChanged`，只在进入阈值区时请求一次；并发由 ViewModel 的 `loadingOlder` 兜住。
- **教训**：第一次修复（布尔标记，只在离开阈值区时重置）引入了反方向的回归——加载后位置仍留在阈值内，再也不请求，翻不动。模拟器上翻卡在第 16 条才发现。这类 UI 状态机必须实测，光看单测不会暴露。

### D-017 · `pendingOverflow` 在锁外赋值（评审 R-502，P1）
- **修复**：`resumePending` 改为在 `mutex.withLock` 内写 `pendingOverflow`，与 `send`/`refill` 路径统一；字段注释写明"只在 mutex 内读写"。

### D-018 · 前台服务只起不停，断开后常驻通知一直挂着（评审 R-404，P1）
- **现象**：`ChatService.stop()` 定义了但全仓零调用；UI 上也没有任何"断开连接"入口。用户切换对端后旧服务仍在运行，只能去系统设置强停 App。
- **与文档冲突**：M4 的表格写"服务恢复失败会 `stopSelf()`，不会留下僵尸服务"，但该分支只覆盖"启动时无可恢复链路"，不覆盖"运行中断开"。
- **修复**：
  1. 服务内加空闲看门狗：`activeConvId == null && status is Idle` 持续 15s 后 `stopSelf()`（延迟是为了不误伤"切换对端"的瞬时断连）；
  2. 设置页加「断开当前连接」入口 → `vm.disconnect()` 同时 `controller.disconnect()` + `ChatService.stop()`。
- **回归**：模拟器点断开后 `dumpsys activity services` 的 `ServiceRecord` 数立刻为 0，`onDestroy` 打印，通知栏 `pkg=com.lanchat` 计数为 0，会话保留。

### D-019 · 通知权限状态只在 onCreate 检查一次（评审 R-402，P1）
- **现象**：用户拒绝权限 → 横幅出现 → 去系统设置里打开 → 回到 App，横幅仍在，与实际状态相反。
- **为什么必然发生**：Android 的通知权限被拒两次后不再弹系统对话框，"去设置开"是唯一补救路径。
- **修复**：`onResume` 重算权限状态；横幅改为可点击，点击跳 `ACTION_APP_NOTIFICATION_SETTINGS`（ROM 不支持时退回应用详情页）。
- **回归**：模拟器 `pm grant` 后返回 App，横幅消失；点横幅跳到 `AppNotificationSettingsActivity`。

### D-020 · `startForeground` 异常会让服务崩（评审 R-408，P2）
- **修复**：`startInForeground` 包 try/catch，失败时 `stopSelf()` + 警告日志，把"服务起不来"降级为"后台保活失效"，不让 `onStartCommand` 抛崩。

### D-021 · `appendOutgoing` 撞号时静默返回旧消息（评审 R-406，P2）
- **修复**：Room 与内存实现都改为 `check(rowId != -1L)`，重复 msgId 显式失败；补合同用例断言"失败的调用不改变库内容"。

---

## 4.1 真机联调阶段（2026-11-30）

> 以下 D-022~D-030 全部由**真机实测**暴露，模拟器一个都测不出来。
> 这是本项目最重要的一段：它证明"模拟器全绿"不等于"能用"。

### D-022 · 真机连不通：ACK 发往手输地址，且发包失败全静默（2026-11-30）
- **现象**：真机双端能收到对方消息，但我方发出的消息永远停在"待重发"（截图里重试 46 次仍未确认）；标题显示 IP 而非设备名，说明对端 HELLO 从未到达。
- **根因（两处）**：
  1. `PeerLink` 把所有响应（ACK / PONG / HELLO）一律发往构造时传入的 `peerHost:peerPort`（用户手输的地址），而不是**数据报的实际来源**。真机上若对端因 NAT、多网卡、或端口占用退避而从临时端口发包，ACK 就发到了一个对端没在听的端口，永远收不到。
  2. `UdpTransport.send` 用 `catch (_: Exception) {}` 空吞异常，真机上发包失败时**一个字都不打印**，界面只显示"一直待重发"。
- **修复**：
  - 新增 `PeerLinkConfig.replyToSource`（默认 `true`）：ACK/PONG/HELLO 回到 `datagram.host:port`；`isFromPeer` 相应放宽为"同主机任意端口"，关闭该选项则退回严格端口校验。
  - `UdpTransport` 增加发送/接收计数与 `onError` 回调；`PeerLink` 新增 `Diagnostics`（收发帧数、外来丢弃、解码失败、ACK 数、最后来源、最后事件），转发到 `LANChat/Diag` 日志与设置页诊断面板。
- **回归**：`PeerLinkBoundaryTest` 新增"同主机临时端口被接受"；真实 UDP 下发一条仍正常 `ack`，证明没有误杀。
- **教训**：模拟器的对端是我自己写的 Node 脚本，**永远正确应答**，原理上不可能暴露"ACK 回不来"。判据与被测对象同源，是这次一连串问题的共同源头。

### D-023 · 后台收不到消息：完全没有 Wi-Fi 射频锁与 CPU 唤醒锁（2026-11-30）
- **现象**：退到后台后收不到消息，App 还活着、通知还在。
- **根因**：只靠前台服务保活。前台服务只能防"进程被杀"，**防不了 Wi-Fi 射频休眠与 CPU 休眠**——息屏/后台一段时间后系统关闭射频，UDP 包根本进不来。全仓 `WAKE_LOCK` / `WifiLock` 零命中。
- **修复**：清单加 `WAKE_LOCK` / `CHANGE_WIFI_STATE`；`ChatService` 持有 `WifiLock(WIFI_MODE_FULL_HIGH_PERF)` + `PARTIAL_WAKE_LOCK`，`onDestroy` 成对释放；`onTaskRemoved` 不再自杀；冷启动恢复链路改为重试 5 次 × 3s（网络栈未就绪导致首次失败不再直接 `stopSelf()`）；删掉"对方离线 15s 就停服务"的错误逻辑（对方离线是聊天常态，服务必须继续跑）。
- **后续**：该能力在 **D-036** 被整体移除——因为真机锁屏从未验证过，无法证明它有效。

### D-024 · 消息乱序：用发送方 seq 做跨设备排序（2026-11-30）
- **现象**：双向对话时消息顺序错乱。
- **根因**：`seq` 是**每台设备各自从 1 开始**的会话内序号。A 发 1,2,3，B 也发 1,2,3，合并后按 `seq` 排序变成 A1,B1,A2,B2，与真实时间完全无关。design.md D3 原本写的是 `(senderDeviceId, seq)`，但实现里连 `senderDeviceId` 列都没有，退化成单键 `seq`。
- **为什么测试没发现**：所有分页与排序用例都是**单向灌入**，seq 全唯一，绕开了撞号场景。
- **修复**：新增 `localOrder`（本机会话内单调序号，落库时在同一事务内自增取号），`MessageOrder.COMPARATOR` 改为 `(localOrder, msgId)`；所有 DAO 排序/最近N条/最后一条/上翻分页同步；分页游标简化为 `(localOrder, msgId)`（R-501 的复合游标问题随之根治）。`seq` 保留为协议去重、乱序检测与重传的依据，只是不再跨发送方参与显示排序。
- **迁移**：DB v2→v3，按旧排序给历史消息补号，升级前后看到的一致。
- **回归**：新增"双向交替按到达序""双方 seq 完全重合仍保序""localOrder 连续单调"3 例；模拟器实测 80 行/40 组撞号，上翻到最早两行都在。

### D-025 · 发送消息后不滚到底（2026-11-30）
- **现象**：上翻看历史后发消息，列表停在原位，看不到自己刚发的内容。
- **根因**：滚动判断只有"首次进入"和"本来就在底部"两个条件，上翻后发消息两条都不满足。
- **修复**：加 `afterSend` 标志（点发送时置位，消息到达后无条件滚到底）；用 `layoutInfo.totalItemsCount` 判断底部（比 `messages.size` 准确）；`scrollToItem` 代替动画；标志 2 秒超时清理。抽 `BottomScrollPolicy` 纯函数，6 例单测。

### D-026 · 键盘弹出遮住最后一条消息（2026-11-30）
- **现象**：键盘弹出后列表被压缩，最后一条被输入框遮住。
- **根因（两层，第二层靠日志才定位）**：
  1. `imePadding()` 加在 `InputBar` 上——输入框上移了，但 `LazyColumn` 的 `weight(1f)` 仍按旧高度分配。
  2. 键盘压缩视口后 `lastVisible` 瞬间落后于 `totalItems`，看起来像"用户上翻了"从而跳过贴底（日志证据：viewport 1845→1025 时 lastVisible=29/total=35）。
- **修复**：`imePadding()` 提到根容器；监听 `viewportSize.height` + `debounce(350ms)` 等动画结束；视口变矮时**无条件**贴底；`messages` 用 `rememberUpdatedState`（effect key 只有 `listState`，否则捕获空列表）。
- **教训**：这一处试错了三次才修对——前两次都在猜（改 insets、改 debounce 参数），加日志后一次定位。**先看数据再改代码。**

### D-027 · 连接流程重做（二维码/历史对端/宽松解析）→ 已回滚（2026-11-30）
- **背景**：连接只能手输 `IP:端口`，把寻址这个基础设施问题转嫁给用户；且输入框预填了模拟器调试地址 `10.0.2.2:50002`。
- **实现**：ZXing 二维码生成（实测可解码）、`Endpoint.parseLenient` 从脏文本捞地址、历史对端列表、隐藏端口。
- **结果**：**用户要求回滚**（`5b3ea9e`），连接方式回到手输。ZXing 依赖、`QrCode.kt`、`parseLenient` 及 4 例单测、`deleteConversation` 一并撤销。
- **保留**：`design.md` D1 的事实修正——原文"因 AP 隔离所以不做自动发现"论证不成立（AP 隔离是链路层阻断，手输 IP 同样连不通），改为如实记录工期原因。

### D-028 · 会话名称可修改（2026-11-30）
- **现象**：无改名入口。
- **地基问题（先修这个，否则功能一次都留不住）**：`openConversation` 每次都按 `prefs.peerName` 覆盖数据库 `peerName`，对端每次 HELLO 又刷新一次。直接写 `peerName` 的话，改名下次重连就还原。
- **修复**：`ConversationEntity` 加 `alias`（v4 迁移，历史数据 NULL），与 `peerName` 分开存；`Conversation.displayName` = `alias` > `peerName` > IP，列表页与聊天页统一用它；`renameConversation` 只改 `alias`；空串/空白等价于清除。
- **回归**：4 例（改名生效、HELLO 不覆盖、清除恢复、名与 IP 相同时不重复）；模拟器实测杀进程重启+自动重连后仍显示别名，直查库确认两字段独立。

### D-029 · 重试超过 3 次仍显示次数（2026-11-30）
- **现象**：「待重发 · 已重试 7 次」把整行撑长，把「催一下」挤到屏幕边缘；次数此时已无信息量，还容易让人误读成"重试有上限"。
- **修复**：抽 `retryLabel(attempts)`——前 3 次显示具体次数，第 4 次起收起为纯「待重发」。4 例单测覆盖 0/1-3/4+/999，并断言文案不含「失败」「放弃」（锁住"无限重试"这个产品约束）。
- **实测**：attempt=3 显示次数，attempt=9/25 只显示「待重发」。

### D-030 · 删除「催一下」按钮（2026-12-02）
- **触发**：用户问"这个催一下有什么用"。
- **查证结论**：它几乎恒为空操作——(1) 对端在线时每 10 秒的 PONG 触发 `pullForwardPending()` 已把全部未确认消息提前重发一遍；(2) 离线时点了也发不出去；(3) 点击后界面无任何可见变化，用户无法判断是否生效。
- **修复**：删除 UI 入口、`onResend` 参数链路、`ViewModel/ChatController/PeerLink.resendNow`；R-111 用例改为只断言批量上限。
- **不影响可靠性**：定时重传与 PONG 触发的补发均保留。
- **文档同步**：`development.md` §4.3、`plan.md` P1 范围表、`test-report.md`。

---

### D-031 · 尾标文案未与课程四态逐字对齐（2026-12-02）
- **现象**：ACK 终态显示"已确认"，课程 PPT 原文是"已被确认"。design.md 自称"与课程要求逐字对齐"，此处差两字。
- **修复**：`Components.kt` 改为"已被确认 ✓✓"。
- **回归**：编译通过；四态文案与 test-plan §7 一致。

### D-032 · 聊天页 0 条消息时无空态（test-plan E-03 声称已覆盖）
- **现象**：新会话进入后是一片空白，只有顶部栏和输入框。列表页有 `EmptyState`，聊天页漏了。
- **修复**：`ChatScreen` 在 `messages.isEmpty()` 时渲染 `EmptyState`，文案按连接状态区分（已连接提示发一条 / 未连接提示先重连）。
- **回归**：`compileDebugKotlin` 通过；新建会话进入即见空态。

### D-033 · 「后台实时收」的定位修正（2026-12-02）
- **背景**：连续讨论中把"后台实时收"当成了必须做到的能力，但它**不在课程 PPT 的 In Scope 与五项质量目标里**。PPT 中唯一的"前后台"字样是"不泄漏：Scope 管理、前后台释放"，指资源释放。
- **决策**：不新增任何保活机制（不加 `NetworkCallback` 重建 socket、不加入站看门狗、不加 `BOOT_COMPLETED`）。现有前台服务 + 双锁 + 电池白名单引导**保留**，作为"移动端特性"加分项；锁屏演示降为加演，不进失败线。
- **替代承诺**：**S6b**——任意后台状态下对端发的消息，重开 App 后 30 秒内全部到齐、状态正确。该承诺不依赖后台存活，由离线落库 + 无限重传 + msgId 去重保证。
- **文档同步**：plan.md 成功标准（S6 加注、新增 S6b）、design.md D7（补边界表）、test-report.md G3 定位、demo-script.md 3.4/3.5 与失败预案。
- **不做的理由**：收口期改动连接生命周期有回归风险；课程不要求；演示只涉及两台手机静置几分钟，触发 socket 失效的概率低。**若真机实测出现"通知还在、诊断面板入站计数恒为 0"，才回头做网络自愈。**

### D-034 · 会话删除（2026-12-02）
- **现象**：会话列表长按只能改名，没有任何删除入口；`ConversationDao.delete(id)` 从 v1 起就存在但全仓零调用。用户建错地址、或想清掉历史会话时只能重装 App。
- **改动**：
  1. `ChatStore` 新增 `deleteConversation(convId)`，Room 走 `db.withTransaction { convDao.delete(id) }`（`messages` 的外键 `ON DELETE CASCADE` 一并删消息），`MemoryChatStore` 同步实现；
  2. `ChatController.deleteConversation` 返回"被删的是否为当前活动链路"，**先断开再删除**，并在命中上次对端时调 `Prefs.clearLastPeer()`；
  3. `LanChatViewModel` 在活动会话被删时停前台服务，并清空聊天页的选中会话与上翻状态；
  4. 列表长按改为操作菜单（改名 / 删除），删除走二次确认对话框，文案写明"全部聊天记录、不可撤销"。
- **为什么必须先断开**：`PeerLink` 的重传定时器与内存队列仍在持有该会话的未确认消息，晚一步断开就会把已删消息继续发给对端，对端聊天页会凭空冒出消息。
- **为什么要清 `prefs.peerHost/peerPort`**：`restoreLastConnection()` 在冷启动和前台服务重启时都会按这两个值重连并 `openConversation`，不清就会"删了又回来"。
- **回归**：`ChatStoreContract` 新增 4 例（级联删消息、不影响其他会话、删不存在为空操作、重建后序号从 1 开始）。
  - JVM：`:protocol:test` 70 例 + `:app:testDebugUnitTest` 22 例 = **92 例全绿**；
  - 设备：`:app:connectedDebugAndroidTest` **30 例全绿**（25 合同 + 5 迁移），真实 SQLite 上外键级联与事务成立；
  - 模拟器手工验证：长按 → 菜单（修改名称 / 删除）→ 确认框文案含"全部聊天记录、不可撤销" → 删除后列表回空态，直查 `conversations=0 messages=0`；强杀重启后未被 `restoreLastConnection` 重建；
  - 活动会话删除：删除前 `dumpsys` 有 1 个 `ChatService`，删除后为 0，通知一并消失。
- **踩坑记录**：最初写成"先查会话再删、然后判断是否清 prefs"，读了一次已删除的 `conversation`；改为删除**前**取地址再比对，逻辑才成立。
- **截图**：`docs/screens/d034-actions.png`（操作菜单）、`d034-confirm.png`（二次确认）、`d034-deleted.png`（回空态）。

### D-035 · 断网时通知把本机问题说成「对方离线」（2026-12-02，**已随 D-036 一并作废**）
> 本条目描述的是前台服务通知的文案修正。前台服务已在 D-036 中整体删除，此处的 `ServiceStatusText`、`lanAvailable`、`ChatService` 网络回调**均不复存在**。保留记录仅为追溯当时的判断过程。

- **现象**：手机切到蜂窝网、状态栏已无 Wi-Fi 图标时，常驻通知仍显示"对方离线，消息将在其上线后自动补发"。本机压根不在局域网里，不存在可用的 UDP 链路，这句话把自己的断网归因给了对端。
- **根因**：`ServiceStatusText` 只有链路三态（Error / 无会话 / 在线 / 离线），没有"本机网络是否还在局域网"这一维；`ChatService` 也从未读过本机网络状态，全仓无 `registerNetworkCallback`。
- **修复**：
  1. `ServiceStatusText.of` 增加 `lanAvailable` 参数，**断网文案优先级高于 online 标志**——online 是 30 秒心跳超时才会翻转的滞后量，而断网是即时事实；
  2. `ChatService` 用 `ConnectivityManager.registerNetworkCallback`（Wi-Fi / 以太网）监听，把 `lanAvailable` 并入 `observeState` 的 `combine`，网络变化立刻刷新通知；
  3. `hasLanTransport()` 不看 `activeNetwork` 单点结果：开 VPN 时活动网络是 VPN，Wi-Fi 明明连着也会被误判成断网。改为以 callback 维护的局域网网络集合为准，`activeNetwork` 只用于补初值。
- **边界（重要）**：这个 callback **只播报状态，不重建链路**。D-033 明确不加入站看门狗；socket 因切网失效后唯一的恢复路径仍是重开 App 的 `restoreLastConnection()`。注册失败（部分 ROM 缺权限）只少一条状态播报，不影响服务运行。
- **回归**：`ServiceStatusTextTest` 由 4 条增至 6 条，新增两条负向断言——断网时不得出现"对方离线"、断网优先级必须高于 `online=true`。`:app:testDebugUnitTest` 22 例全绿。
- **未验证**：真机上"切蜂窝网 → 通知文案翻转"需现场确认；本次只保证纯函数语义与编译通过。

### D-036 · 移除前台服务与常驻通知（2026-12-02）
- **触发**：连续追问后确认——"后台保活"在本项目里**没有任何一条站得住的证据**。
- **证据复核**：
  1. 唯一一次"后台能收"的验证是**模拟器息屏 60 秒**（`test-report.md` 原 D-02），真机锁屏 5 分钟从未执行，`test-report.md` 限制 4 已自认"Doze 行为比真机宽松"；
  2. 真机双机证据至今缺失（`test-report.md:65`：无第二台真机）；
  3. 全仓无 `NetworkCallback` / 无 socket 重建路径。"后台还活着但收不到"是设计上无法自愈的状态，通知却仍在显示；
  4. `WifiLock(WIFI_MODE_FULL_HIGH_PERF)` 只防射频休眠，管不了系统自动切蜂窝网、管不了厂商省电策略、管不了用户关 Wi-Fi。
- **决策**：**整体移除**，不保留任何保活机制。
  - 删除 `service/ChatService.kt`、`service/ServiceStatusText.kt`、`ServiceStatusTextTest.kt`、`util/BatteryOptimization.kt`；
  - 清单移除 `WAKE_LOCK`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_CONNECTED_DEVICE`、`CHANGE_NETWORK_STATE`、`POST_NOTIFICATIONS`（均已确认无其他代码引用）；
  - `MainActivity` 删除通知权限申请与 `onResume` 重算；`AppNav` 删除 `LifecycleResumeEffect` 的保活唤起；`ConversationListScreen` 删除通知降级横幅；`SettingsDialog` 删除电池白名单引导。
- **为什么这不是"退步"**：链路本来就跑在 `AppGraph.appScope`（进程级），跟前台服务无关；收发与"不丢"承诺由落库 + 无限重传 + msgId 去重保证（S6b），与进程是否存活无关。因此**没有任何一条承诺因为这次删除而降级**，只是把一个无证据的能力换成一个诚实的产品边界。
- **代价（如实记录）**：切后台 / 息屏 / 进程被回收后链路由系统回收，期间收不到消息，且不尝试拉起。这是明确边界，不是缺陷。
- **口径变更**：
  - `plan.md` S6 标为不做，后台能力段落改写；
  - `design.md` D7 改为"已移除"，边界表重写；
  - `development.md` 删 `service/` 目录、W4 目标与风险行改写；
  - `test-plan.md` D 组重写（删 D-01/D-02/D-05，新增 D-07 进程回收后补发）、G-01/G-02 标作废；
  - `test-report.md` G3 整节**标注作废**，仅留历史证据，明确不可再作答辩证据；限制 4 改写；
  - `demo-script.md` 3.4 由"锁屏演示"改为"不要演示 + 被问时的答法"，前置条件与失败预案同步清理；
  - `android-defense-handbook.md` 2.5 整节由"为什么需要前台服务"改写为"为什么不用前台服务"，另清理架构图、作用域表、权限表、速查问答、自检清单中的残留。
- **回归**：`:app:assembleDebug` 通过；`:app:testDebugUnitTest` **16 例全绿**（原 22 例，减去已删除的 `ServiceStatusTextTest` 6 例）；`:protocol:test` 70 例不受影响。
- **未做**：`CHANGE_WIFI_STATE` 与 `ACCESS_WIFI_STATE` 权限保留（`NetworkInfo` 与 WifiManager 读取仍可能用到），未在本轮清理。





#### 第二轮评审（`docs/code-review-64a13ce.md`）处理结果

| 编号 | 级别 | 结论 | 证据 |
|---|---|---|---|
| R-001 | P0 | 已修复：唯一索引删除，去重只认 msgId；DB v2 + 迁移 | 合同用例"撞号但 msgId 不同仍然入库"；模拟器真实 Room 路径 |
| R-002 | P1 | 已澄清：`saveIncomingIfAbsent` 的 false 只表示 msgId 重复；seq 不参与去重，注释写进接口契约 | `ChatStore.kt` 注释 + 合同用例 |
| R-003 | P1 | 已补 `ChatStoreContractTest` 6 例：重复 msgId、撞号、ACKED 终态、并发取号、排序、pendingOutgoing | 6/6 PASSED |
| R-004 | P1 | 已修正：M1 协议层段落标注"随后以 60d7d94 单独提交" | 本文 |
| R-005 | P1 | 已落地 v1→v2 迁移（DROP 唯一索引）；模拟器覆盖安装后历史保留 | 升级安装后列表仍显示旧会话 |
| R-006 | P1 | 已补 `CHANGE_NETWORK_STATE`；前台服务实装与启动验证在 M4 | AndroidManifest |
| R-010/012/013/014/016/018/019/020/021 | P2 | 已修：deviceId 懒初始化、floorMod、java.time、时间戳取大、深色主题空调用、死 catch/重复键、死常量、自动滚动不打断上翻、复制 Toast | 本次提交 |
| R-007/009/011/017/022 | P2 | 延后：调试开关接线（M5）、peers 表实装（M4）、按 deviceId 合并会话（M5/M6）、文案抽资源（M6）、instrumentation 依赖（M6） | 待办 |

#### 评审遗留（已登记，不阻塞 M2 门禁）

| 编号 | 内容 | 处置 |
|---|---|---|
| R-010 | pending 无上限、全量补发无批量上限 | **已修复**（M5）：`maxPending` 发送窗口 + `maxBatchPerRound` 单轮上限 + 空位回捞 |
| R-011 | 会话标识为 `peer@ip:port`，对端换 IP 会分裂 | M6 评估按 deviceId 合并 |
| R-018 | 消息查询无分页，千条全量加载 | **已修复**（M5）：`observeRecentMessages` / `messagesBefore` + UI 上翻分页 |
| R-020 | 未校验来源 deviceId，局域网可注入 | **已修复**（D-014）：收包校验数据报来源，外来包丢弃 |
| R-023 | 中文文案硬编码 | M6 收口（当前仅 UI 文案，不影响功能） |
| R-024 | `ChatController`/`ViewModel` 无用例 | M6 评估（服务文案已抽出可测纯函数） |

---

## 5 环境问题记录

### E-001 · 首次 `gradle wrapper` 校验失败
- **现象**：`Test of distribution url ... failed`（services.gradle.org 不可达）。
- **处置**：使用 `--no-validate-url` 生成 wrapper；发行版本机缓存已存在，构建不需要联网。

### E-002 · 构建与模拟器争内存
- **现象**：模拟器运行（约 2.5GB）时 Gradle daemon 启动失败：`insufficient memory ... Unable to start the daemon process`。
- **处置**：构建与模拟器分时使用；构建前 `gradlew --stop`。记录为团队约束：答辩机需 ≥8GB 可用内存。

### E-003 · 被中断的构建产生无签名 APK
- **现象**：`INSTALL_PARSE_FAILED_NO_CERTIFICATES`，`apksigner verify` 报 `Missing META-INF/MANIFEST.MF`。
- **根因**：上一次 run 被中断，`packageDebug` 生成到一半。
- **处置**：删除 APK 后重新 `assembleDebug`；交付前必须跑一次 `apksigner verify`。

---

## 6 待办（下一步）

### 已完成

1. ~~M1–M3：工程骨架、单链路、协议质量目标~~（G0/G1/G2 通过）
2. ~~M4：前台服务 + 常驻通知 + 进程重启续传~~（G3 代码侧通过，2026-12-02 起定位为增强项而非课程要求，见 D-033）
3. ~~M5：边界与异常、发送窗口、1000 条分页~~（G4 通过）
4. ~~M6：弱网接线、来源校验、Release 包、演示脚本~~（**G5 未达成**：演示未执行）

### 剩余（按重要性）

| 优先级 | 事项 | 为什么必须做 |
|---|---|---|
| **P0** | 两台真机跑 G1/G3/G5：基础收发、锁屏 5 分钟、飞行模式补发、杀进程续传 | plan.md 的失败线是 S1/S4/S5，**目前全部只有模拟器证据**。答辩现场若被要求"换两台手机再跑一遍"，当前无真机验证记录 |
| **P0** | 演示流程连跑三次（demo-script.md 第 7 节记录表） | G5 的通过条件是"完整演示连跑三次不失败" |
| P1 | F-03 飞行模式 / F-04 对端卸载 | 需要真机现场条件；目前只有单元测试覆盖语义 |
| P1 | 真机 RTT 实测，替换 JVM 回环的代理指标 | test-report 限制 1 已如实标注 |
| P2 | 文案抽 `strings.xml`（R-023） | 不影响功能；当前中文硬编码约 30 处 UI 文案 |
| P2 | 按 deviceId 合并会话（R-011） | 对端换 IP 时分会话；课程演示不涉及 |
| P2 | `peers` 表实装 | 当前表已建但未写入；在线状态走内存，重启后不显示上次状态 |

### 真机验证清单（可直接照做）

见 `docs/demo-script.md` 第 1 节"演示前 5 分钟检查"；完成后把结果填进 `docs/test-report.md` 的 G3/G5 表格与第 7 节演练记录。
