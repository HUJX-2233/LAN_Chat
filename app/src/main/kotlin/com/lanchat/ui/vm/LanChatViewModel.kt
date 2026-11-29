package com.lanchat.ui.vm

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lanchat.LanChatApp
import com.lanchat.link.ChatController
import com.lanchat.link.EngineStatus
import com.lanchat.protocol.model.ChatMessage
import com.lanchat.protocol.model.Conversation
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

    /** 会话列表：预览取最后一条消息，时间只用于展示。 */
    val conversations: StateFlow<List<ConversationUi>> =
        combine(controller.conversations, controller.online, controller.activeConvId) { list, online, active ->
            Triple(list, online, active)
        }.flatMapLatest { (list, online, active) ->
            if (list.isEmpty()) {
                flowOf(emptyList())
            } else {
                val flows = list.map { conversation ->
                    controller.messages(conversation.id).map { messages ->
                        ConversationRow(conversation, messages.lastOrNull(), online && active == conversation.id)
                    }
                }
                combine(flows) { rows -> rows.map { it.toUi() } }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var chatConvId: String? = null
    private var chatMessages: StateFlow<List<MessageUi>> = MutableStateFlow(emptyList())

    /** 切换当前聊天页的会话；返回该会话的消息流。 */
    fun openConversation(convId: String): StateFlow<List<MessageUi>> {
        if (chatConvId == convId) return chatMessages
        chatConvId = convId
        chatMessages = controller.messages(convId)
            .map { list -> list.map { it.toUi() } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
        return chatMessages
    }

    fun connect(host: String, port: Int, onResult: (Result<String>) -> Unit) {
        viewModelScope.launch { onResult(controller.connect(host, port)) }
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
