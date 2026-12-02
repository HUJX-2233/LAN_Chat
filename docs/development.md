# 开发文档

> 本文只定义"做什么、按什么约定做、什么算完成"，不含代码。
> 与 [design.md](design.md) 的分工：design 讲"为什么这么设计"，本文讲"怎么落地、按什么顺序落地"。

---

## 1 环境基线（本机实测值）

| 项 | 版本 / 位置 | 备注 |
|---|---|---|
| JDK | Temurin 17.0.18 | 已在 PATH |
| Android SDK | `D:\Android\Sdk`（另有 `%LOCALAPPDATA%\Android\Sdk`） | 需在 `local.properties` 写 `sdk.dir` |
| 已装 platform | android-30 / 35 / 36 | 建议 compileSdk = 35 |
| 已装 build-tools | 34.0.0 / 36.0.0 | 若用 35.0.0 需先下载 |
| Gradle | 8.14.3（wrapper 缓存已存在） | 无需联网下载发行版 |
| AVD | Pixel_6_API35（android-35 system image） | 模拟器仅用于单机调试 |
| adb | `<sdk>\platform-tools\adb.exe` | **未加入 PATH**，脚本里需写全路径 |

**必备硬件**：两台真机 + 一个可开 DHCP 的路由器。模拟器验证不了 P2P（两个模拟器同宿主，网络栈与真实 LAN 不同），只能用来跑 UI。

---

## 2 技术选型

| 决策项 | 选择 | 理由 | 被否方案 |
|---|---|---|---|
| 语言 | Kotlin | 课程要求，协程便于写状态机 | Java |
| UI | Jetpack Compose | 气泡列表、状态联动实现量小 | View + RecyclerView：组员不熟 Compose 可整体替换，不影响协议层 |
| 持久化 | Room | 事务 + 唯一索引天然满足去重与原子性 | 手写 SQLiteOpenHelper（降级备份） |
| 后台常驻 | Foreground Service + `connectedDevice` 类型 | 唯一能扛住 Doze 的常驻方式 | WorkManager / JobScheduler：最小间隔 15 分钟，心跳不可行 |
| 传输 | 原生 `DatagramSocket` | UDP 无需第三方库，行为可控可测 | Netty / OkHttp：引入后反而看不到协议细节 |
| 序列化 | 手写扁平 JSON | 协议层保持**零运行时依赖**，才能纯 JVM 跑单测 | kotlinx.serialization：多一个编译器插件与依赖面 |
| 依赖注入 | 手动装配（Application 里建对象图） | 4 人课程项目引 Hilt 会吃掉一周工期 | Hilt |
| 测试 | JUnit4 + `kotlinx-coroutines-test` 虚拟时间 | 120 秒退避在测试里是 0 毫秒 | 真机手测：不可重复 |

---

## 3 工程结构与依赖规则

```
LANChat/
├─ protocol/                    ← 纯 Kotlin JVM，不含任何 Android 类
│  └─ src/main/kotlin/…
│     ├─ Frame / FrameCodec     报文与编解码
│     ├─ Transport              传输接口（UDP 只是其实现之一）
│     ├─ ChatStore              持久化接口（Room 只是其实现之一）
│     └─ PeerLink               会话状态机：序号、ACK、重传、去重、心跳
│  └─ src/test/kotlin/…         故障注入与质量目标测试
├─ app/                         ← Android 应用
│  └─ src/main/kotlin/…
│     ├─ data/                  Room 实体、DAO、ChatStore 实现
│     ├─ net/                   UdpTransport（Transport 的 UDP 实现）
│     ├─ service/               ChatService（前台服务）
│     └─ ui/                    会话列表、聊天页、Compose 组件
└─ docs/
```

**三条硬规则，评审时逐条检查：**

| 编号 | 规则 | 违反后果 |
|---|---|---|
| R1 | `:protocol` 不得出现 `import android.*` | 协议层无法在纯 JVM 跑测试，"质量目标可验收"落空 |
| R2 | 依赖方向只能是 `:app → :protocol` | 反向依赖会让协议层被 UI 绑架，测试要起模拟器 |
| R3 | 协议层不得持有 `Context`、不得直接改 UI 状态 | 内存泄漏 + 线程越界 |

---

## 4 接口契约

### 4.1 ChatStore（持久化）

| 方法 | 语义 | 必须保证 |
|---|---|---|
| `nextSeq(convId)` | 取该会话下一个发送序号 | **事务内自增**，并发调用不得重号 |
| `saveOutgoing(msgId, convId, seq, body, ts)` | 落库一条待发消息，状态 PENDING | 先落库再发包，顺序不可颠倒 |
| `updateStatus(msgId, status, attempts)` | 改状态 | 不得产生非法回退（ACKED → SENT 视为 bug） |
| `saveIncomingIfAbsent(msgId, …)` | 收到消息落库 | **原子**，重复 msgId 返回 false，是去重的唯一实现点 |
| `pendingOutgoing(convId)` | 未完成发送的消息 | 仅排除 ACKED，供重启续传 |
| `messages(convId)` | 会话全部消息 | 必须按 seq 升序返回，排序责任在存储层不在 UI |

### 4.2 Transport（传输）

| 成员 | 语义 |
|---|---|
| `incoming` | 收到的原始字节流，允许乱序、重复、截断 |
| `send(bytes, host, port)` | 尽力发送，允许静默失败（UDP 语义） |
| `close()` | 释放 socket，幂等 |

### 4.3 PeerLink（会话状态机）

| 成员 | 语义 |
|---|---|
| `start()` | 启动收包、心跳、**续传未完成消息**；重复调用无副作用 |
| `send(text)` | 空白或超过 300 字抛 `IllegalArgumentException`；其余先落库再返回 msgId |
| `online` | 由心跳推导的在线状态，UI 直接订阅 |
| `close()` | 取消所有协程、关闭 socket |

> **`resendNow(msgId)`（"催一下"）已于 2026-12-02 移除**（D-030）。原因：它在在线状态下几乎恒为空操作——对端每 10 秒回一个 PONG，`handleFrame` 末尾的 `pullForwardPending()` 已经把全部未确认消息提前重发过一次；而离线时点了也发不出去。更关键的是点击后界面上没有任何可见变化，用户无法判断它是否生效。删除后不影响任何可靠性语义（重传与补发仍由定时器与 PONG 触发）。

**线程模型**：协议层协程跑在单一 IO 调度器上，对 UI 只通过 `StateFlow` / 数据流通信。**回调里禁止直接改 UI 状态。**

**错误策略**：解析失败返回 null，不抛异常；网络发送失败吞掉并计入重传。整个协议层对外只有两个异常出口：`send` 的参数校验。

---

## 5 数据模型

| 表 | 关键列 | 约束 |
|---|---|---|
| `conversations` | id(PK), peerName, peerIp, peerPort, lastSeq, lastMsgAt | 一个对端一条 |
| `messages` | msgId(PK), convId, seq, body, ts, outgoing, status, attempts | `UNIQUE(convId, seq, outgoing)`；`INDEX(convId, seq)` |
| `peers` | deviceId(PK), name, lastSeenAt, online | 在线状态可只存内存，落库是为了重启后先显示上次状态 |

**事务边界**（三处必须原子，否则"不丢失"是空话）：

1. `nextSeq` + `saveOutgoing`
2. `saveIncomingIfAbsent` + 回 ACK（**必须先提交事务再发包**）
3. 状态更新 + attempts 累加

---

## 6 关键流程

### 6.1 发送一条消息

1. 校验正文（非空、≤300 字）
2. 事务内取 seq、生成 msgId、写库（PENDING）
3. 返回 msgId 给 UI，UI 立即渲染"发送中"
4. 后台协程发出 DATA 帧，状态 → SENT
5. 等 ACK：超时按退避表重发，状态 → RETRYING
6. 收到 ACK → ACKED；未收到则持续在"已发出"与"待重发"之间循环，**没有失败终态**

**要点**：第 3 步在等 ACK 之前完成，UI 永远先看到消息再看到状态变化，不会"点了发送却空白两秒"。

### 6.2 重传退避

| 第几次 | 间隔 | 累计 |
|---|---|---|
| 1 | 1s | 1s |
| 2 | 2s | 3s |
| 3 | 4s | 7s |
| 4 | 8s | 15s |
| 5 | 16s | 31s |
| 第 6 次起 | **30s 定长** | 无限持续，直到收到 ACK |

快退避用于"对方在线但偶发丢包"，30 秒轮询用于"对方真的不在"。任何时刻收到对端任意帧（HELLO / PONG / DATA / ACK），立即把全部未确认消息提前重发一次，不等定时器。

### 6.3 收到一条消息

1. 解码，失败即丢弃（不产生日志噪音、不崩溃）
2. **去重**：写库时主键冲突 → 已存在
3. 不论是否重复都回 ACK（幂等，重复 ACK 无害）
4. 重复包只回 ACK 不入库
5. 刷新 lastSeenAt，界面转"在线"

### 6.4 对方离线 → 上线补发

离线期间 `send` 照常落库，消息停在"待重发"，每 30 秒重试一次，**不会放弃**。对端一旦上线，其 HELLO（或任意帧）到达即触发补发：

1. 收到 HELLO / PONG / 任意帧 → 标记在线（≤1s 内）
2. 遍历无待确认消息队列，逐条立即重发，不等 30 秒定时器
3. 对端逐条回 ACK → 状态转"已被确认"
4. 补发途中再次离线 → 自动回到 30 秒轮询，无需人工干预

课程要求原文是"上线握手后自动重发，直到收到 ACK"，这里逐字落实：**没有任何一条消息会因为超时次数而停止重试**。

### 6.5 进程被杀 → 重启续传

1. `start()` 读取 `pendingOutgoing`
2. 逐条重新进入发送流程（状态回到 SENT）
3. 若对端在线，首个 ACK 通常 1 秒内返回，队列按序补发完成

### 6.6 心跳与在线判定

| 时刻 | 事件 | 在线 |
|---|---|---|
| t=0 | 发 PING | 未知 |
| t≈0 | 收 PONG | 在线 |
| t=10/20/30s | 继续发，有 PONG | 在线 |
| t=40s 起 | 连续 3 个周期无 PONG | **离线** |

判据是"距上次收到任意帧的时间 > 30s"，而非"PING 失败计数"——这样即使对端只发消息不说话，也不会被误判离线。

---

## 7 消息状态机

只有四个状态，与课程 PPT 逐字一致：发送中 / 已发出 / 已被确认 / 待重发。**ACKED 是唯一终态，没有"失败"出口。**

```
  send()
    │
    ▼
┌────────┐  发出  ┌──────┐   ACK   ┌───────┐
│PENDING ├───────>│ SENT ├────────>│ ACKED │ ← 唯一终态
└────────┘        └──┬───┘         └───────┘
                     │ 超时
                     ▼
                ┌──────────┐  ACK  ┌───────┐
                │ RETRYING ├──────>│ ACKED │
                └────┬─────┘       └───────┘
                     │
                     │ 第 1–5 次：1/2/4/8/16s
                     │ 第 6 次起：每 30s，无限持续
                     └────> 仍停在 RETRYING（不会退出）

收到对端任意帧  ──>  立即重发全部未确认消息
```

**合法转移表**（评审时对照，出现表外转移即为缺陷）：

| 当前 | 触发 | 下一状态 |
|---|---|---|
| PENDING | 已发出 | SENT |
| SENT | 收 ACK | ACKED |
| SENT | 超时 | RETRYING |
| RETRYING | 收 ACK | ACKED |
| RETRYING | 超时（第 1–5 次） | RETRYING，间隔 1/2/4/8/16s |
| RETRYING | 超时（第 6 次起） | RETRYING，间隔 30s，无限 |
| RETRYING | 收到对端任意帧 | 立即重发一次，仍为 RETRYING |
| ACKED | 任何事件 | 终态，不可回退 |

**UI 侧的配套**（否则用户会以为消息卡死）：

| 状态 | 尾标 | 辅助提示 |
|---|---|---|
| 发送中 | 转圈 | 无 |
| 已发出 | 单勾 | 无 |
| 待重发 | 转圈 + "已重试 N 次" | 顶部横幅："对方离线，每 30 秒自动重试，收到即确认" |
| 已被确认 | 双勾（蓝） | 无 |

---

## 8 开发顺序（4 人 / 6 周）

> 本节是摘要。逐日分解、人力与工时、依赖、门禁、降级预案见 [plan.md](plan.md)，冲突时以 plan.md 为准。

| 周 | 目标 | 产出 | 验收 |
|---|---|---|---|
| W1 | UI 骨架 + 库表 | 会话列表、聊天页（假数据）、Room schema | 能点进两级页面，重启数据还在 |
| W2 | 打通一条链路 | 手输 IP、发一条文本、对方显示 | 两台真机互发一条，含中文 |
| W3 | 协议层 | 序号、ACK、重传、去重、状态机 + 故障注入测试 | 五项质量目标的单测全绿 |
| W4 | 后台能力 | 前台服务、心跳、离线落库、进程重启续传 | 熄屏 5 分钟后仍能收发包（**增强项**，见 D-033） |
| W5 | 边界与异常 | 超长/空/断网/杀进程/端口占用/双向同发 | 异常用例全部通过 |
| W6 | 收口 | 演示脚本、文档、答辩材料 | 连跑三遍演示不失败 |

**并行策略**：W2 起协议层与 UI 各自按接口契约开发，用内存版 ChatStore 与假 Transport 解耦，不必等对方。这就是第 4 节要先把契约定死的原因。

---

## 9 工程约定

| 项 | 约定 |
|---|---|
| 分支 | `main` 保持可运行，功能走 `feat/xxx`，合并前过一次评审 |
| 提交 | `<类型>: <做了什么>`，如 `feat: 增加消息去重` |
| 日志 | 统一 TAG，按链路打 `send/recv/ack/retry/heartbeat` 五类事件，演示时能讲时序 |
| 禁止项 | 主线程做 IO；回调里改 UI；协议层抛异常；在 UI 层排序消息 |
| 质量目标 | 每条至少一条可执行测试（见测试计划） |

---

## 10 交付物

1. 可安装 APK（两台设备）
2. 源码（两模块，含 `:protocol` 单测）
3. 测试报告（测试计划用例的执行结果）
4. 演示脚本与 3 分钟讲解口径
5. 本文档与 design.md / review.md / test-plan.md

---

## 11 风险登记册

| 风险 | 概率 | 影响 | 应对 | 触发信号 |
|---|---|---|---|---|
| 校园/办公 WiFi 开 AP 隔离，两机互不可见 | 高 | 演示直接失败 | 演示用自备路由器；保留手输 IP + 二维码 | ping 不通、广播收不到 |
| 熄屏后 Doze 掐断 socket | 高 | 在线状态与补发失效 | 前台服务 + `connectedDevice` + 通知常驻；**但平台不保证常驻**，故该能力定位为增强项，真正承诺由离线落库 + 无限重传兜底（D-033 / S6b） | 锁屏 5 分钟后不再收包 |
| 两台设备时钟差导致列表乱序 | 中 | 违背"不乱序" | 以 seq 排序，时间戳只显示 | 双机时间差 > 1 分钟时复现 |
| 无限重试期间用户焦虑，看着转圈不知所以 | 中 | 误以为消息已经废了 | 顶部横幅写明"每 30 秒自动重试"，待重发旁显示已重试次数 | 断网 10 分钟后界面没有任何解释 |
| 组员不熟 Compose，UI 工期失控 | 中 | W1 延期 | 允许降级 View + RecyclerView，协议层不受影响 | W1 结束仍无列表页 |
