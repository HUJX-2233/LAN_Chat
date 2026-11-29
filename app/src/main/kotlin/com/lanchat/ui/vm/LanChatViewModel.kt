package com.lanchat.ui.vm

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lanchat.LanChatApp
import com.lanchat.link.ChatController
import com.lanchat.link.EngineStatus
import com.lanchat.protocol.model.ChatMessage
import com.lanchat.protocol.model.Conversation
import com.lanchat.service.ChatService
import com.lanchat.ui.model.ConversationUi
import com.lanchat.ui.model.MessageUi
import com.lanchat.ui.util.TimeFormat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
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

    val online: StateFlow<Boolean> = controller.online
    val status: StateFlow<EngineStatus> = controller.status
    val boundPort: StateFlow<Int> = controller.boundPort
    val activeConvId: StateFlow<String?> = controller.activeConvId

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

    /** 当前聊天页的消息；由 [selectConversation] 切换，不在组合期改状态。 */
    val messages: StateFlow<List<MessageUi>> = selectedConv
        .flatMapLatest { convId ->
            if (convId == null) {
                flowOf(emptyList())
            } else {
                controller.messages(convId).map { list -> list.map { it.toUi() } }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun selectConversation(convId: String) {
        selectedConv.value = convId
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

    fun conversation(convId: String): Flow<Conversation?> =
        controller.conversations.map { list -> list.firstOrNull { it.id == convId } }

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
