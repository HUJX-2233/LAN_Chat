package com.lanchat.ui.vm

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lanchat.LanChatApp
import com.lanchat.link.ChatController
import com.lanchat.link.EngineStatus
import com.lanchat.protocol.model.ChatMessage
import com.lanchat.protocol.model.Conversation
import com.lanchat.protocol.model.MessageOrder
import com.lanchat.service.ChatService
import com.lanchat.ui.model.ConversationUi
import com.lanchat.ui.model.HistoryPeerUi
import com.lanchat.ui.model.MessageUi
import com.lanchat.ui.util.TimeFormat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 唯一的界面 ViewModel：把 ChatController 的数据流映射成 UI 模型。
 * 排序、去重、状态全部来自数据层与协议层，这里不做业务判断。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LanChatViewModel(application: Application) : AndroidViewModel(application) {

    private val graph = (application as LanChatApp).graph
    private val controller: ChatController = graph.controller
    /** 「忘记对端」需要删会话，直接走存储层。 */
    private val store = graph.store

    val online: StateFlow<Boolean> = controller.online
    val status: StateFlow<EngineStatus> = controller.status
    val boundPort: StateFlow<Int> = controller.boundPort
    val activeConvId: StateFlow<String?> = controller.activeConvId

    /** 链路诊断文本，设置页展示；连不上时这是唯一能看到"卡在哪一步"的地方。 */
    val diagnostics: StateFlow<String?> = controller.diagnostics

    /** 会话列表：预览取最后一条消息（DAO 只取一行，不加载全部历史）。 */
    val conversations: StateFlow<List<ConversationUi>> =
        combine(controller.conversations, controller.online, controller.activeConvId) { list, online, active ->
            Triple(list, online, active)
        }.flatMapLatest { (list, online, active) ->
            if (list.isEmpty()) {
                flowOf(emptyList())
            } else {
                val flows = list.map { conversation ->
                    controller.lastMessage(conversation.id).map { last ->
                        ConversationRow(conversation, last, online && active == conversation.id)
                    }
                }
                combine(flows) { rows -> rows.map { it.toUi() } }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val selectedConv = MutableStateFlow<String?>(null)

    /** 上翻游标：复合键 (seq, tsSent, msgId)，与存储层排序键一致（R-501）。 */
    private val earliestCursor = MutableStateFlow<ChatMessage?>(null)

    private val olderLoaded = MutableStateFlow<List<ChatMessage>>(emptyList())

    /** 当前聊天页的消息：首屏只订阅最近一页，更早的历史由 [loadOlder] 追加（E-04）。 */
    private val recentMessages: Flow<List<ChatMessage>> = selectedConv.flatMapLatest { convId: String? ->
        if (convId == null) {
            flowOf(emptyList())
        } else {
            controller.recentMessages(convId).onEach { recent: List<ChatMessage> ->
                // 尚未加载更早历史时，游标跟随当前页最早一条。
                if (olderLoaded.value.isEmpty()) earliestCursor.value = recent.firstOrNull()
            }
        }
    }

    val messages: StateFlow<List<MessageUi>> = combine(
        recentMessages,
        olderLoaded,
    ) { recent: List<ChatMessage>, older: List<ChatMessage> ->
        (older + recent).distinctBy { it.msgId }.sortedWith(MessageOrder.COMPARATOR).map { it.toUi() }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 是否还有更早的历史可加载。 */
    private val _hasMore = MutableStateFlow(false)
    val hasMore: StateFlow<Boolean> = _hasMore.asStateFlow()

    private var loadingOlder = false

    fun selectConversation(convId: String) {
        selectedConv.value = convId
        olderLoaded.value = emptyList()
        earliestCursor.value = null
        _hasMore.value = true
    }

    /** 上翻到顶时加载更早的一页；没有更多或正在加载时是空操作。 */
    fun loadOlder() {
        val convId = selectedConv.value ?: return
        val cursor = earliestCursor.value ?: return
        if (loadingOlder || !_hasMore.value) return
        loadingOlder = true
        viewModelScope.launch {
            try {
                val page = controller.messagesBefore(
                    convId = convId,
                    beforeOrder = cursor.localOrder,
                    beforeMsgId = cursor.msgId,
                )
                if (page.isEmpty()) {
                    _hasMore.value = false
                } else {
                    earliestCursor.value = page.first()
                    olderLoaded.value = (page + olderLoaded.value).sortedWith(MessageOrder.COMPARATOR)
                    if (page.size < ChatController.DEFAULT_PAGE_SIZE) _hasMore.value = false
                }
            } finally {
                loadingOlder = false
            }
        }
    }

    fun ensureConnected(convId: String) {
        viewModelScope.launch {
            controller.ensureConnected(convId)
            if (controller.activeConvId.value == convId) ChatService.start(getApplication())
        }
    }

    /** 冷启动恢复上次链路；恢复成功则同步拉起前台服务。 */
    fun restoreLastConnection() {
        viewModelScope.launch {
            val restored = controller.restoreLastConnection()
            if (restored?.isSuccess == true) ChatService.start(getApplication())
        }
    }

    fun connect(host: String, port: Int, onResult: (Result<String>) -> Unit) {
        viewModelScope.launch {
            val result = controller.connect(host, port)
            // 链路建立后立刻转前台服务：熄屏/切后台时进程不被回收（M4 / G3）。
            if (result.isSuccess) ChatService.start(getApplication())
            onResult(result)
        }
    }

    fun send(convId: String, text: String, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                controller.send(convId, text)
            } catch (e: Exception) {
                onError(e.message ?: "发送失败")
            }
        }
    }

    fun resendNow(msgId: String) {
        controller.resendNow(msgId)
    }

    fun clearError() {
        controller.clearError()
    }

    /**
     * App 回到前台时确保前台服务在跑。
     * 后台保活可能因系统限制、用户清理、或 Android 12+ 的后台启动限制而失效，
     * 回到前台是唯一能可靠重启它的时机（D-023）。
     */
    fun ensureServiceRunning() {
        if (controller.activeConvId.value != null) ChatService.start(getApplication())
    }

    /** 主动断开当前链路并停止前台服务（R-404：此前只能去系统设置强停）。 */
    fun disconnect() {
        controller.disconnect()
        ChatService.stop(getApplication())
    }

    fun conversation(convId: String): Flow<Conversation?> =
        controller.conversations.map { list -> list.firstOrNull { it.id == convId } }

    /**
     * 新建会话页的「最近连接过」：复用会话表，按最后活跃时间倒序取前几个。
     * 不需要为新功能加表——每个会话本来就对应一个连过的对端。
     */
    val recentPeers: StateFlow<List<HistoryPeerUi>> = controller.conversations
        .map { list ->
            list.take(5).map { conversation ->
                val ip = conversation.peerIp
                HistoryPeerUi(
                    id = conversation.id,
                    // 对方没发过 HELLO 名字时 peerName 就是 IP：此时不重复显示，改称「未知设备」。
                    name = conversation.peerName
                        .takeIf { it.isNotBlank() && it != ip && it != conversation.id }
                        ?: "未知设备",
                    address = ip + ":" + conversation.peerPort,
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 从历史里移除一条（只删会话记录，不动其它会话）。 */
    fun forgetPeer(convId: String) {
        viewModelScope.launch {
            runCatching { store.deleteConversation(convId) }
        }
    }

    private data class ConversationRow(
        val conversation: Conversation,
        val last: ChatMessage?,
        val online: Boolean,
    )

    private fun ConversationRow.toUi(): ConversationUi = ConversationUi(
        id = conversation.id,
        name = conversation.peerName,
        preview = last?.body ?: "还没有消息，发一条试试",
        timeLabel = last?.let { TimeFormat.listLabel(it.tsSent) } ?: "",
        online = online,
    )

    private fun ChatMessage.toUi(): MessageUi = MessageUi(
        msgId = msgId,
        body = body,
        timeLabel = TimeFormat.clock(tsSent),
        outgoing = outgoing,
        status = status,
        attempts = attempts,
    )
}
