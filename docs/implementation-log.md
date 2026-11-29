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

#### M1 期间交付的协议层（原计划 W2–W3，提前完成）

| 模块 | 说明 |
|---|---|
| `PeerLink` | 序号分配、发送、ACK、1/2/4/8/16s→30s 无限重传、任意帧触发补发（1s 冷却，冷却期请求延迟补发）、心跳与在线判定、重启续传 |
| `UdpTransport` | 固定端口 bind、复用同一 socket、不 connect（design.md D2）；异常吞掉由重传补偿 |
| `FaultInjector` | 丢包/重复/延迟注入，固定随机种子；仅 Debug 注入 |
| 测试 | `PeerLinkReliabilityTest` 11 例：B-01~B-08、C-02、heartbeat、A-05（链路级坏包） |

### M2 · W2 门禁 G1（单链路打通）

| 项 | 结果 |
|---|---|
| 产物 | `ChatController`（Transport/PeerLink 生命周期）、`LanChatViewModel`（真实数据流）、`AppNav` 接真实链路；删除 W1 的 `DemoState` |
| 数据绑定 | Room 会话/消息 → 会话列表预览与聊天页气泡；发送即落库（PENDING）→ 后台发出 → 收到 ACK 变"已确认" |
| 真实链路验证 | 模拟器 App ↔ 宿主 Node 对端（`10.0.2.2:50002`）：HELLO 互通、对端名"宿主对端"显示、消息 ACK、双向收发 |
| 自动化验证 | `UdpLoopbackIntegrationTest`：两个真实 `UdpTransport`（随机端口，127.0.0.1）双向各发消息、全部 ACKED（23 个 protocol 单测全绿） |
| 持久化验证 | 强杀进程重启后，会话与消息仍在（列表预览"宿主对端回复 #1"） |
| 截图 | `docs/screens/m2-chat-connected.png`、`docs/screens/m2-list.png` |
| 门禁结论 | **G1 通过（以"本机双端点"替代双真机，见 I-07）** |

#### G1 验证方式说明（I-07）

现场没有第二台真机，链路证据分三层：
1. **协议层**：真实 UDP 回环集成测试，覆盖 bind/收包/ACK/重传；
2. **应用层**：模拟器 App 与宿主 Node 对端互通，覆盖 UI、Room、HELLO 名字、在线状态；
3. **真机**：待有空闲设备时按 test-plan.md A/B 组抽验；答辩前必须补测，报告如实标注。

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

1. M3：四态 UI 与重试次数联动真实状态（已具备数据源，补"催一下"按钮实测）；
2. M4：前台服务（`connectedDevice`）+ 常驻通知 + 进程重启自动续传 + 在线状态；
3. M5：边界与异常（超长、非法 IP、端口占用、连点 50 次、1000 条滚动）；
4. M6：全量回归、文档定稿、Release 包与演示脚本。
