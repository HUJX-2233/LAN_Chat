package com.lanchat.link

import android.util.Log
import com.lanchat.BuildConfig
import com.lanchat.data.Prefs
import com.lanchat.protocol.link.PeerLink
import com.lanchat.protocol.link.PeerLinkConfig
import com.lanchat.protocol.model.ChatMessage
import com.lanchat.protocol.model.Conversation
import com.lanchat.protocol.store.ChatStore
import com.lanchat.protocol.time.Clock
import com.lanchat.protocol.time.SystemClock
import com.lanchat.protocol.transport.FaultInjector
import com.lanchat.protocol.transport.UdpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.BindException

/** 链路状态，供 UI 展示连接中/已连接/错误。 */
sealed interface EngineStatus {
    data object Idle : EngineStatus
    data object Connecting : EngineStatus
    data object Connected : EngineStatus
    data class Error(val message: String) : EngineStatus
}

/**
 * 应用层链路控制器：拥有 Transport 与 PeerLink 的生命周期，向 UI 暴露数据流。
 * 当前原型只支持单对端（plan.md P2：多会话并行推送不做）。
 */
class ChatController(
    private val store: ChatStore,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    private val clock: Clock = SystemClock,
) {
    private val _online = MutableStateFlow(false)
    val online: StateFlow<Boolean> = _online.asStateFlow()

    private val _status = MutableStateFlow<EngineStatus>(EngineStatus.Idle)
    val status: StateFlow<EngineStatus> = _status.asStateFlow()

    /** 实际绑定的本地端口；未连接时为 0，UI 回落显示配置端口。 */
    private val _boundPort = MutableStateFlow(0)
    val boundPort: StateFlow<Int> = _boundPort.asStateFlow()

    private val _activeConvId = MutableStateFlow<String?>(null)
    val activeConvId: StateFlow<String?> = _activeConvId.asStateFlow()

    /** 链路诊断快照，供设置页排障（真机"能收不能发"时靠它区分故障方向）。 */
    private val _diagnostics = MutableStateFlow<String?>(null)
    val diagnostics: StateFlow<String?> = _diagnostics.asStateFlow()

    val conversations: Flow<List<Conversation>> = store.observeConversations()

    private var link: PeerLink? = null
    private var transport: UdpTransport? = null
    private var onlineJob: Job? = null
    private var diagJob: Job? = null

    /** 连接与断开串行化：UI 连点、聊天页自动重连、服务恢复可能同时触发。 */
    private val connectMutex = Mutex()

    fun messages(convId: String): Flow<List<ChatMessage>> = store.observeMessages(convId)

    /** 聊天页默认只订阅最近一屏多一点的历史，千条会话不会全量加载（E-04/R-018）。 */
    fun recentMessages(convId: String, limit: Int = DEFAULT_PAGE_SIZE): Flow<List<ChatMessage>> =
        store.observeRecentMessages(convId, limit)

    /**
     * 上翻加载更早历史。游标是 `(localOrder, msgId)`：
     * `localOrder` 是本机会话内唯一且单调的显示序号（D-024）。
     */
    suspend fun messagesBefore(
        convId: String,
        beforeOrder: Long,
        beforeMsgId: String,
        limit: Int = DEFAULT_PAGE_SIZE,
    ): List<ChatMessage> = store.messagesBefore(convId, beforeOrder, beforeMsgId, limit)

    fun lastMessage(convId: String): Flow<ChatMessage?> = store.observeLastMessage(convId)

    /**
     * 打开历史会话时自动重连（review R-005）：没有链路就不能发消息，
     * 横幅也不能说"每 30 秒自动重试"。
     */
    suspend fun ensureConnected(convId: String) {
        if (link != null && _activeConvId.value == convId) return
        val conversation = store.conversation(convId) ?: return
        if (conversation.peerIp.isBlank() || conversation.peerPort !in 1..65535) return
        connect(conversation.peerIp, conversation.peerPort)
    }

    /**
     * 进程重启后恢复上次链路（development.md §6.5）：有上次对端地址就直接重连，
     * `PeerLink.start()` 会读 `pendingOutgoing` 自动续传。
     */
    suspend fun restoreLastConnection(): Result<String>? {
        if (link != null) return null
        val host = prefs.peerHost
        val port = prefs.peerPort
        if (host.isBlank() || port !in 1..65535) return null
        return connect(host, port)
    }

    /**
     * 绑定本地端口并连到对端。端口被占用时返回失败并给出可操作提示（F-02）。
     * 已连到同一对端时直接返回，不重建 socket。
     */
    suspend fun connect(host: String, port: Int): Result<String> = connectMutex.withLock {
        val targetConvId = Prefs.conversationId(host, port)
        if (link != null && _activeConvId.value == targetConvId && _status.value is EngineStatus.Connected) {
            return@withLock Result.success(targetConvId)
        }
        disconnectLocked()
        _status.value = EngineStatus.Connecting
        withContext(Dispatchers.IO) {
            var udp: UdpTransport? = null
            try {
                // 弱网注入只在 Debug 包生效；Release 的 BuildConfig 是 false，永远不会注入（test-plan §6）。
                val injector = if (BuildConfig.FAULT_INJECTION) prefs.faultInjector() else null
                udp = UdpTransport.open(prefs.localPort, faultInjector = injector)
                val convId = Prefs.conversationId(host, port)
                // 已有会话就保留它已有的名字：否则每次重连都会把对端自报名冲成空/IP，
                // 用户设置的 alias 虽不受影响，但列表会短暂闪回 IP。
                val existingName = store.conversation(convId)?.peerName ?: ""
                store.openConversation(
                    id = convId,
                    peerName = existingName.ifBlank { prefs.peerName.ifBlank { host } },
                    peerIp = host,
                    peerPort = port,
                )
                val peerLink = PeerLink(
                    convId = convId,
                    deviceId = prefs.deviceId,
                    deviceName = prefs.deviceName,
                    peerHost = host,
                    peerPort = port,
                    store = store,
                    transport = udp,
                    clock = clock,
                    config = PeerLinkConfig(),
                    scope = scope,
                )
                peerLink.onPeerName = { name ->
                    // 只刷新对端自报名。用户设置的 alias 由 store 层保护，不会被这里覆盖。
                    scope.launch { store.openConversation(convId, name, host, port) }
                }
                // 五类链路事件打到 Logcat，演示时可用 adb logcat -s LANChat/Link 讲时序。
                peerLink.logger = { line -> Log.i(TAG, line) }
                peerLink.start()

                transport = udp
                link = peerLink
                _boundPort.value = udp.localPort
                _activeConvId.value = convId
                onlineJob?.cancel()
                onlineJob = scope.launch {
                    peerLink.online.collect { _online.value = it }
                }
                diagJob?.cancel()
                diagJob = scope.launch {
                    peerLink.diagnostics.collect { d ->
                        val text = buildString {
                            appendLine("本机端口：" + udp.localPort)
                            appendLine("对端配置：" + d.peerAddress)
                            appendLine("来源校验：" + if (d.verifySource) "开启" else "关闭")
                            appendLine("发送帧数：" + d.framesSent)
                            appendLine("接收帧数：" + d.framesReceived)
                            appendLine("外来包丢弃：" + d.foreignDropped)
                            appendLine("解码失败：" + d.decodeFailures)
                            appendLine("收到 ACK：" + d.ackReceived)
                            appendLine("收到 DATA：" + d.dataReceived)
                            appendLine("最后来源：" + d.lastReceivedFrom)
                            appendLine("待确认：" + d.pendingCount)
                            append("最后事件：" + d.lastEvent)
                        }
                        // 同时打到 Logcat：真机排障直接 adb logcat -s LANChat/Diag，
                        // 不依赖 UI 是否把多行文本渲染出来。
                        Log.i(TAG_DIAG, text.replace("\n", " | "))
                        _diagnostics.value = text
                    }
                }
                // 只有"本次连接真的收到过对端帧"才把地址记为上次对端。
                // 否则点开一个早已失效的历史会话，会把死地址写成下次启动的自动重连目标，
                // 启动后就一直重连到一个不存在的对端（本机自测踩到过）。
                scope.launch {
                    peerLink.online.first { it }
                    prefs.peerHost = host
                    prefs.peerPort = port
                }
                _status.value = EngineStatus.Connected
                Result.success(convId)
            } catch (e: CancellationException) {
                // 连接被取消（退出页面/进程回收）：已 bind 的 socket 必须关掉。
                disconnectLocked()
                udp?.close()
                throw e
            } catch (e: BindException) {
                udp?.close()
                val message = "本地端口 " + prefs.localPort + " 被占用，请在设置里换一个端口"
                _status.value = EngineStatus.Error(message)
                Result.failure(e)
            } catch (e: Exception) {
                udp?.close()
                val message = "连接失败：" + (e.message ?: e.javaClass.simpleName)
                _status.value = EngineStatus.Error(message)
                Result.failure(e)
            }
        }
    }

    /** 发送一条消息；参数非法时抛 IllegalArgumentException（协议层唯一异常出口）。 */
    suspend fun send(convId: String, text: String) {
        val peerLink = link ?: throw IllegalStateException("当前未连接，请点击横幅重新连接")
        check(activeConvId.value == convId) { "当前会话已断开，请重新连接" }
        peerLink.send(text)
    }

    /** 重命名会话（设置用户别名）。传空表示清除别名、恢复显示对端名字。 */
    suspend fun renameConversation(convId: String, alias: String?) {
        store.renameConversation(convId, alias)
    }

    /**
     * 删除会话及其全部消息，返回被删的是否为当前活动链路（调用方据此决定是否清空聊天页）。
     *
     * 顺序不能反（D-034）：
     * 1. **先断开链路**——PeerLink 的重传定时器还在跑，晚一步断开就会把已删除的消息
     *    继续以 DATA 帧发给对端，对端聊天页会凭空冒出消息；
     * 2. 若被删的是"上次对端"，清掉 `peerHost/peerPort`——否则下次冷启动
     *    `restoreLastConnection()` 会把会话原样建回来，用户看到"删了又回来"。
     */
    suspend fun deleteConversation(convId: String): Boolean = connectMutex.withLock {
        val conversation = store.conversation(convId)
        val deletingActive = _activeConvId.value == convId
        if (deletingActive) disconnectLocked()
        store.deleteConversation(convId)
        // 清"上次对端"必须按地址比对：删历史会话时，它也可能正是下次冷启动的自动重连目标。
        if (conversation != null && Prefs.conversationId(conversation.peerIp, conversation.peerPort) == convId) {
            prefs.clearLastPeer()
        }
        deletingActive
    }

    fun clearError() {
        if (_status.value is EngineStatus.Error) {
            _status.value = if (link != null) EngineStatus.Connected else EngineStatus.Idle
        }
    }

    /** 按设置里的丢包/重复百分比构造注入器；都为 0 时返回 null，不引入任何随机开销。 */
    private fun Prefs.faultInjector(): FaultInjector? {
        val drop = faultDropPercent / 100.0
        val duplicate = faultDuplicatePercent / 100.0
        if (drop <= 0.0 && duplicate <= 0.0) return null
        return FaultInjector(dropRate = drop, duplicateRate = duplicate)
    }

    companion object {
        const val TAG = "LANChat/Link"

        /** 诊断专用 TAG：真机排障用 adb logcat -s LANChat/Diag 单独看。 */
        const val TAG_DIAG = "LANChat/Diag"

        /** 聊天页单页消息条数：首屏与上翻分页共用。 */
        const val DEFAULT_PAGE_SIZE = 50
    }

    /** 主动断开：UI 退出、切换对端时调用。 */
    fun disconnect() {
        disconnectLocked()
    }

    /** 不取锁的断开实现；[connect] 已在 connectMutex 内，不能再重入。 */
    private fun disconnectLocked() {
        onlineJob?.cancel()
        onlineJob = null
        diagJob?.cancel()
        diagJob = null
        link?.close()
        transport?.close()
        link = null
        transport = null
        _online.value = false
        _boundPort.value = 0
        _activeConvId.value = null
        _diagnostics.value = null
        _status.value = EngineStatus.Idle
    }
}
