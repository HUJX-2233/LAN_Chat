package com.lanchat.protocol.link

import com.lanchat.protocol.Frame
import com.lanchat.protocol.FrameCodec
import com.lanchat.protocol.FrameType
import com.lanchat.protocol.Protocol
import com.lanchat.protocol.model.MessageStatus
import com.lanchat.protocol.store.ChatStore
import com.lanchat.protocol.time.Clock
import com.lanchat.protocol.transport.Datagram
import com.lanchat.protocol.transport.Transport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 单对端会话状态机：序号分配、发送、ACK、重传退避、去重、心跳与在线判定。
 *
 * 线程模型：所有协程跑在构造时传入 scope 的上下文中（**必须传 IO 调度器**，本类不做主线程 IO）；
 * 对外只通过 [online] 与 ChatStore 的数据流与 UI 通信，回调里不改 UI 状态。
 *
 * 资源归属：传入的 [transport] 由本类接管，[close] 会一并关闭它；一个 Transport 只能给一个 PeerLink。
 *
 * 错误策略：解析失败丢弃；网络发送失败吞掉并计入重传；只有 [send] 的参数校验会抛异常。
 * 事件日志通过 [logger] 输出（send/recv/ack/retry/heartbeat 五类），协议层不依赖 Android。
 */
class PeerLink(
    val convId: String,
    private val deviceId: String,
    private val deviceName: String,
    private val peerHost: String,
    private val peerPort: Int,
    private val store: ChatStore,
    private val transport: Transport,
    private val clock: Clock,
    private val config: PeerLinkConfig = PeerLinkConfig(),
    scope: CoroutineScope,
) {
    private data class Pending(
        val msgId: String,
        val seq: Long,
        val body: String,
        var attempts: Int,
        var nextRetryAt: Long,
    )

    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val linkScope = CoroutineScope(scope.coroutineContext + job + CoroutineName("PeerLink"))

    private val mutex = Mutex()
    private val pending = LinkedHashMap<String, Pending>()
    private val signal = Channel<Unit>(Channel.CONFLATED)

    private val _online = MutableStateFlow(false)
    val online: StateFlow<Boolean> = _online.asStateFlow()

    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    @Volatile
    private var lastReceivedAt: Long = clock.elapsed()

    @Volatile
    private var lastHelloReplyAt: Long = Long.MIN_VALUE / 2

    private var lastResendAllAt: Long = Long.MIN_VALUE / 2
    private var cooldownPullScheduled = false

    /** 有消息因 [PeerLinkConfig.maxPending] 上限留在库里未进入内存队列，调度循环需回捞。
     *  **只在 [mutex] 内读写**（R-502：锁外赋值会让调度循环读到过期值而漏掉回捞）。 */
    private var pendingOverflow = false

    /** HELLO 携带对方设备名时回调，用于更新会话标题。 */
    var onPeerName: ((String) -> Unit)? = null

    /** 链路事件日志出口；app 层接到 Logcat，测试可断言，协议层不依赖 Android。 */
    var logger: ((String) -> Unit)? = null

    private fun log(event: String, detail: String = "") {
        logger?.invoke("[PeerLink][" + convId + "] " + event + (if (detail.isEmpty()) "" else " " + detail))
    }

    /**
     * 链路诊断快照。真机排障靠它：只看界面无法区分"对方没收到你的包"和
     * "对方收到了但 ACK 没回来"这两种完全不同的故障（D-022）。
     */
    data class Diagnostics(
        val peerAddress: String,
        val verifySource: Boolean,
        val framesReceived: Long,
        val framesSent: Long,
        val foreignDropped: Long,
        val decodeFailures: Long,
        val ackReceived: Long,
        val dataReceived: Long,
        val lastReceivedFrom: String,
        val lastEvent: String,
        val pendingCount: Int,
    )

    private val framesReceived = AtomicLong()
    private val framesSent = AtomicLong()
    private val foreignDropped = AtomicLong()
    private val decodeFailures = AtomicLong()
    private val ackReceived = AtomicLong()
    private val dataReceived = AtomicLong()

    @Volatile
    private var lastReceivedFrom: String = "-"

    @Volatile
    private var lastEvent: String = "启动"

    private val _diagnostics = MutableStateFlow(
        Diagnostics(
            peerAddress = peerHost + ":" + peerPort,
            verifySource = config.verifySource,
            framesReceived = 0, framesSent = 0, foreignDropped = 0, decodeFailures = 0,
            ackReceived = 0, dataReceived = 0, lastReceivedFrom = "-", lastEvent = "启动", pendingCount = 0,
        ),
    )
    val diagnostics: StateFlow<Diagnostics> = _diagnostics.asStateFlow()

    private fun publishDiagnostics(event: String? = null) {
        if (event != null) lastEvent = event
        _diagnostics.value = Diagnostics(
            peerAddress = peerHost + ":" + peerPort,
            verifySource = config.verifySource,
            framesReceived = framesReceived.get(),
            framesSent = framesSent.get(),
            foreignDropped = foreignDropped.get(),
            decodeFailures = decodeFailures.get(),
            ackReceived = ackReceived.get(),
            dataReceived = dataReceived.get(),
            lastReceivedFrom = lastReceivedFrom,
            lastEvent = lastEvent,
            pendingCount = pending.size,
        )
    }

    /** 链路是否在运行：close 之后为 false，便于调用方与测试判断生命周期。 */
    val isStarted: Boolean get() = started.get() && !closed.get()

    /** 启动收包、心跳、续传；重复调用无副作用。 */
    fun start() {
        if (closed.get()) return
        if (!started.compareAndSet(false, true)) return
        // 先发布一次初始快照，否则设置页在"连上了但还没收发"时显示空诊断。
        publishDiagnostics("已启动")
        linkScope.launch { receiveLoop() }
        linkScope.launch { schedulerLoop() }
        linkScope.launch { heartbeatLoop() }
        linkScope.launch {
            resumePending()
            sendHello()
        }
    }

    /**
     * 校验正文 → 事务取号 → 落库 → 交给发送协程。
     * 返回时消息已持久化，UI 可立即渲染"发送中"。
     *
     * @throws IllegalArgumentException 正文为空、超过 300 字或编码后超过单包上限
     */
    suspend fun send(text: String): String {
        check(!closed.get()) { "PeerLink 已关闭" }
        val body = text.trim()
        require(body.isNotEmpty()) { "消息不能为空" }
        require(FrameCodec.charCount(body) <= Protocol.MAX_BODY_CHARS) {
            "消息不能超过 " + Protocol.MAX_BODY_CHARS + " 字"
        }
        val msgId = UUID.randomUUID().toString()
        val ts = clock.now()
        // 先探测真实编码长度，避免"字数合法但单包超限"在发送阶段静默失败。
        require(FrameCodec.encode(Frame.data(deviceId, msgId, Long.MAX_VALUE, body, ts)) != null) {
            "消息过长，超出单包上限（" + Protocol.MAX_PACKET_BYTES + " 字节）"
        }
        // 取号 + 落库同一事务：中间崩溃不会烧号，也不会留下"有号无消息"的空洞。
        val saved = store.appendOutgoing(msgId = msgId, convId = convId, body = body, ts = ts)
        log("send", "msgId=" + msgId + " seq=" + saved.seq)

        val admitted = mutex.withLock {
            if (pending.size >= config.maxPending) {
                // 容量满：消息已在库里（PENDING），等调度协程腾出空位再按 seq 顺序捞回，不丢失。
                pendingOverflow = true
                log("overflow", "msgId=" + msgId + " pending=" + pending.size)
                false
            } else {
                pending[msgId] = Pending(
                    msgId = msgId,
                    seq = saved.seq,
                    body = body,
                    attempts = 0,
                    nextRetryAt = clock.elapsed(),
                )
                true
            }
        }
        if (admitted) signal.trySend(Unit)
        return msgId
    }

    /** 立即重发一条未确认消息并重置退避计时；只对 SENT / RETRYING 生效。 */
    fun resendNow(msgId: String) {
        linkScope.launch {
            val changed = mutex.withLock {
                val entry = pending[msgId] ?: return@withLock false
                if (entry.attempts <= 0) return@withLock false
                entry.nextRetryAt = clock.elapsed()
                true
            }
            if (changed) signal.trySend(Unit)
        }
    }

    /** 取消所有协程并关闭 socket；幂等。 */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        job.cancel()
        try {
            transport.close()
        } catch (_: Exception) {
            // 关闭失败不影响资源回收
        }
        _online.value = false
    }

    // ---------------------------------------------------------------- 收包

    private suspend fun receiveLoop() {
        while (currentCoroutineContext().isActive) {
            try {
                transport.incoming.collect { datagram ->
                    try {
                        lastReceivedFrom = datagram.host + ":" + datagram.port
                        // 只接受来自已配置对端的包（R-210）：固定端口下否则内网任意主机都能注入消息。
                        if (!isFromPeer(datagram)) {
                            foreignDropped.incrementAndGet()
                            log("drop-foreign", "from=" + datagram.host + ":" + datagram.port + " expected=" + peerHost + ":" + peerPort)
                            publishDiagnostics("丢弃外来包 " + datagram.host + ":" + datagram.port)
                            return@collect
                        }
                        val frame = FrameCodec.decode(datagram.bytes)
                        if (frame == null) {
                            decodeFailures.incrementAndGet()
                            publishDiagnostics("解码失败 " + datagram.bytes.size + "B")
                            return@collect
                        }
                        framesReceived.incrementAndGet()
                        handleFrame(frame, datagram)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // 收包循环内的异常不得终止整个链路
                        log("recv-error", e.javaClass.simpleName + ": " + e.message)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                delay(100)
            }
        }
    }

    /**
     * 数据报来源是否为本会话配置的对端。端口必须一致；主机按字符串比对，
     * 同一主机的不同写法（如 127.0.0.1 vs localhost）解析后比对。
     * 由 [PeerLinkConfig.verifySource] 控制，生产必须开启。
     */
    /**
     * 是否把响应（ACK/PONG/HELLO）发回数据报的**实际来源**而不是手输地址。
     *
     * 真机上这是必需的行为：对端如果换了端口、或存在 NAT/多网卡导致源地址与配置不同，
     * 把 ACK 发到手输地址会永远到不了，表现为"能收消息但我的消息永不确认"。
     * 默认开启；配置 [PeerLinkConfig.replyToSource] 可关闭。
     */
    private fun isFromPeer(datagram: Datagram): Boolean {
        if (!config.verifySource) return true
        // 配置的地址永远接受。
        if (datagram.port == peerPort && sameHost(datagram.host, peerHost)) return true
        // 开启了"回源"时，放宽到"同一主机、任意端口"：对端从临时端口发包也认。
        if (config.replyToSource && sameHost(datagram.host, peerHost)) return true
        return false
    }

    private fun sameHost(a: String, b: String): Boolean {
        if (a == b) return true
        return runCatching {
            java.net.InetAddress.getByName(a) == java.net.InetAddress.getByName(b)
        }.getOrDefault(false)
    }

    private suspend fun handleFrame(frame: Frame, datagram: Datagram? = null) {
        if (frame.from == deviceId) return // 忽略本机回环
        lastReceivedAt = clock.elapsed()
        if (_online.value.not()) {
            _online.value = true
            log("heartbeat", "online")
        }

        // 响应目标：优先回到数据报实际来源，避免"发给配置地址却到不了对端"。
        val replyHost = if (config.replyToSource) datagram?.host ?: peerHost else peerHost
        val replyPort = if (config.replyToSource) datagram?.port ?: peerPort else peerPort

        when (frame.type) {
            FrameType.HELLO -> {
                frame.name?.let { name -> onPeerName?.invoke(name) }
                // 对端重启后我方上次已回过 HELLO，不能因此就不再回：带冷却地"每条 HELLO 都回"，
                // 否则对端永远拿不到我方设备名。
                val now = clock.elapsed()
                if (now - lastHelloReplyAt >= config.helloReplyCooldownMs) {
                    lastHelloReplyAt = now
                    sendFrame(Frame.hello(deviceId, clock.now(), deviceName), replyHost, replyPort)
                }
            }

            FrameType.PING -> sendFrame(Frame.pong(deviceId, clock.now()), replyHost, replyPort)

            FrameType.PONG -> Unit

            FrameType.DATA -> {
                val msgId = frame.msgId
                val body = frame.body
                if (msgId != null && body != null) {
                    dataReceived.incrementAndGet()
                    // 先去重落库（事务提交），再回 ACK：ACK 的语义是"我已持久化"。
                    // 去重只按 msgId，false 恒等于"重复"，所以此时回 ACK 仍然成立。
                    store.saveIncomingIfAbsent(
                        msgId = msgId,
                        convId = convId,
                        seq = frame.seq,
                        body = body,
                        tsSent = frame.ts,
                        tsReceived = clock.now(),
                    )
                    log("recv", "msgId=" + msgId + " seq=" + frame.seq)
                    sendFrame(Frame.ack(deviceId, msgId, clock.now()), replyHost, replyPort)
                    log("ack-sent", "msgId=" + msgId + " -> " + replyHost + ":" + replyPort)
                    publishDiagnostics("回 ACK 给 " + replyHost + ":" + replyPort)
                }
            }

            FrameType.ACK -> {
                val msgId = frame.ackMsgId
                if (msgId != null) onAck(msgId)
            }
        }

        // 收到对端任意帧：立即把等待中的消息提前重发一次（带 1s 冷却）。
        pullForwardPending()
    }

    private suspend fun onAck(msgId: String) {
        val entry = mutex.withLock { pending.remove(msgId) } ?: return
        ackReceived.incrementAndGet()
        log("ack", "msgId=" + msgId + " attempts=" + entry.attempts)
        publishDiagnostics("收到 ACK attempts=" + entry.attempts)
        store.updateStatus(msgId, MessageStatus.ACKED, entry.attempts)
        signal.trySend(Unit)
    }

    private suspend fun pullForwardPending() {
        val now = clock.elapsed()
        var scheduleDelay = 0L
        var changed = false
        mutex.withLock {
            val wait = lastResendAllAt + config.resendAllCooldownMs - now
            if (wait > 0) {
                // 冷却期内不丢请求，冷却结束补一次，避免 ACK 风暴同时不吞掉"对方上线"的信号。
                if (!cooldownPullScheduled) {
                    cooldownPullScheduled = true
                    scheduleDelay = wait
                }
                return@withLock
            }
            lastResendAllAt = now
            pending.values.forEach { entry ->
                if (entry.nextRetryAt > now) {
                    entry.nextRetryAt = now
                    changed = true
                }
            }
        }
        if (scheduleDelay > 0) {
            linkScope.launch {
                delay(scheduleDelay)
                mutex.withLock { cooldownPullScheduled = false }
                pullForwardPending()
            }
        }
        if (changed) signal.trySend(Unit)
    }

    // ---------------------------------------------------------------- 发送

    private suspend fun schedulerLoop() {
        while (currentCoroutineContext().isActive) {
            refillFromStoreIfNeeded()
            val now = clock.elapsed()
            val due = mutex.withLock {
                pending.values
                    .filter { it.nextRetryAt <= now }
                    .take(config.maxBatchPerRound)
                    .map { it.msgId }
            }
            if (due.isEmpty()) {
                val nextAt = mutex.withLock { pending.values.minOfOrNull { it.nextRetryAt } }
                val waitMs = nextAt?.let { (it - now).coerceAtLeast(1L) }
                withTimeoutOrNull(waitMs ?: config.heartbeatMs) { signal.receive() }
                continue
            }
            for (msgId in due) {
                val entry = mutex.withLock { pending[msgId] } ?: continue
                transmit(entry)
            }
            if (due.size >= config.maxBatchPerRound) {
                // 打满一轮：停一下再继续，避免对端收包队列被突发打爆（R-113/R-115）。
                delay(config.batchPacingMs)
            }
        }
    }

    /**
     * 内存队列有空位时，把库里仍在 PENDING/未确认的消息按 seq 顺序捞回来（R-010）。
     * 捞回的是库里已有行，不会重复落库，也不会改变 seq。
     */
    private suspend fun refillFromStoreIfNeeded() {
        val needsRefill = mutex.withLock { pendingOverflow && pending.size < config.maxPending }
        if (!needsRefill) return
        // 只在确实有溢出时才读库，正常路径不产生额外查询。
        val backlog = store.pendingOutgoing(convId)
        var added = 0
        mutex.withLock {
            for (message in backlog) {
                if (pending.size >= config.maxPending) break
                if (pending.containsKey(message.msgId)) continue
                pending[message.msgId] = Pending(
                    msgId = message.msgId,
                    seq = message.seq,
                    body = message.body,
                    attempts = message.attempts,
                    nextRetryAt = clock.elapsed(),
                )
                added++
            }
            // 队列仍有空位说明已全部捞完；否则库里还有没进队列的行。
            pendingOverflow = backlog.any { !pending.containsKey(it.msgId) }
        }
        if (added > 0) {
            log("refill", "count=" + added + " pending=" + mutex.withLock { pending.size })
            signal.trySend(Unit)
        }
    }

    private suspend fun transmit(entry: Pending) {
        val attempts = entry.attempts + 1
        val bytes = FrameCodec.encode(Frame.data(deviceId, entry.msgId, entry.seq, entry.body, clock.now()))
        if (bytes == null) {
            // 历史脏数据可能编码失败；必须推进退避，否则调度协程会选中同一条消息空转。
            val kept = mutex.withLock {
                if (!pending.containsKey(entry.msgId)) return@withLock false
                entry.attempts = attempts
                entry.nextRetryAt = clock.elapsed() + config.slowRetryMs
                true
            }
            if (kept) store.updateStatus(entry.msgId, MessageStatus.RETRYING, attempts)
            return
        }
        try {
            transport.send(bytes, peerHost, peerPort)
            framesSent.incrementAndGet()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // UDP 语义：发送失败不抛给上层，按未确认处理
            log("send-fail", "DATA " + e.javaClass.simpleName)
            publishDiagnostics("发送 DATA 失败 " + e.javaClass.simpleName)
        }
        val nextAt = clock.elapsed() + config.retryDelayMs(attempts)
        // ACK 可能已经把消息移出 pending：此时不能再回写 SENT/RETRYING。
        val kept = mutex.withLock {
            if (!pending.containsKey(entry.msgId)) return@withLock false
            entry.attempts = attempts
            entry.nextRetryAt = nextAt
            true
        }
        if (!kept) return
        log(
            if (attempts <= 1) "send" else "retry",
            "msgId=" + entry.msgId + " attempt=" + attempts + " seq=" + entry.seq,
        )
        publishDiagnostics(
            (if (attempts <= 1) "发送 DATA" else "重发 DATA") + " attempt=" + attempts +
                " pending=" + mutex.withLock { pending.size },
        )
        store.updateStatus(
            msgId = entry.msgId,
            status = if (attempts <= 1) MessageStatus.SENT else MessageStatus.RETRYING,
            attempts = attempts,
        )
    }

    // ---------------------------------------------------------------- 心跳与启动

    private suspend fun heartbeatLoop() {
        while (currentCoroutineContext().isActive) {
            delay(config.heartbeatMs)
            sendFrame(Frame.ping(deviceId, clock.now()))
            val silentFor = clock.elapsed() - lastReceivedAt
            if (_online.value && silentFor > config.offlineAfterMs) {
                _online.value = false
                log("heartbeat", "offline silentFor=" + silentFor + "ms")
            }
        }
    }

    private suspend fun resumePending() {
        val list = store.pendingOutgoing(convId)
        if (list.isEmpty()) return
        mutex.withLock {
            list.forEach { message ->
                if (pending.size >= config.maxPending) {
                    // 启动时积压超过上限：剩下的留在库里，调度循环腾出空位后由 refill 捞回。
                    // pendingOverflow 必须与本判断在同一把锁内写，否则调度循环可能读到 false 而漏掉回捞（R-502）。
                    pendingOverflow = true
                    return@forEach
                }
                pending[message.msgId] = Pending(
                    msgId = message.msgId,
                    seq = message.seq,
                    body = message.body,
                    attempts = message.attempts,
                    nextRetryAt = clock.elapsed(),
                )
            }
        }
        signal.trySend(Unit)
    }

    private suspend fun sendHello() {
        sendFrame(Frame.hello(deviceId, clock.now(), deviceName), peerHost, peerPort)
    }

    private suspend fun sendFrame(
        frame: Frame,
        host: String = peerHost,
        port: Int = peerPort,
    ) {
        val bytes = FrameCodec.encode(frame)
        if (bytes == null) {
            log("encode-fail", frame.type.name)
            return
        }
        try {
            transport.send(bytes, host, port)
            framesSent.incrementAndGet()
            publishDiagnostics("发送 " + frame.type.name + " -> " + host + ":" + port)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 心跳丢失由下一周期补偿
            log("send-fail", frame.type.name + " " + e.javaClass.simpleName)
            publishDiagnostics("发送失败 " + frame.type.name + " " + e.javaClass.simpleName)
        }
    }
}
