package com.lanchat.ui.demo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.lanchat.protocol.model.MessageStatus
import com.lanchat.ui.model.ConversationUi
import com.lanchat.ui.model.MessageUi
import com.lanchat.ui.util.TimeFormat
import com.lanchat.util.Endpoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * W1 的静态假数据（plan.md T1.5）：只用于确认界面结构与四态语义。
 * W2 起由真实数据源替换，本文件届时删除。
 */
class DemoState(private val scope: CoroutineScope) {

    val conversations = mutableStateListOf<ConversationUi>()
    private val chats = mutableStateMapOf<String, SnapshotStateList<MessageUi>>()

    var peerName by mutableStateOf("张三")
        private set
    var peerAddress by mutableStateOf("192.168.1.45:50001")
        private set
    var online by mutableStateOf(true)
        private set

    var connectInput by mutableStateOf("192.168.1.45:50001")
    var connectError by mutableStateOf<String?>(null)

    init {
        val demoMessages = listOf(
            MessageUi("m1", "在吗？PPT 那页我又改了一版", "10:21", false, MessageStatus.ACKED),
            MessageUi("m2", "在的，发我看看", "10:22", true, MessageStatus.ACKED),
            MessageUi("m3", "顺便问下，你那边 IP 是多少", "10:23", false, MessageStatus.ACKED),
            MessageUi("m4", "192.168.1.45:50001", "10:23", false, MessageStatus.ACKED),
            MessageUi("m5", "收到", "10:24", true, MessageStatus.ACKED),
            MessageUi("m6", "我下午过去找你", "10:25", true, MessageStatus.SENT),
            MessageUi("m7", "文件发你了，查收一下", "10:26", true, MessageStatus.RETRYING, attempts = 3),
            MessageUi("m8", "这条还在发送中…", "10:27", true, MessageStatus.PENDING),
        )
        conversations.add(
            ConversationUi(
                id = peerId,
                name = peerName,
                preview = "这条还在发送中…",
                timeLabel = "10:27",
                online = true,
            ),
        )
        chats[peerId] = mutableStateListOf<MessageUi>().apply { addAll(demoMessages) }
    }

    fun messages(convId: String): List<MessageUi> = chats[convId] ?: emptyList()

    fun send(convId: String, text: String) {
        val body = text.trim()
        if (body.isEmpty()) return
        val list = chats.getOrPut(convId) { mutableStateListOf() }
        val msgId = "m-" + UUID.randomUUID()
        val now = System.currentTimeMillis()
        list.add(MessageUi(msgId, body, TimeFormat.clock(now), true, MessageStatus.PENDING))
        updatePreview(convId, body, TimeFormat.listLabel(now))
        scope.launch {
            delay(350)
            setStatus(list, msgId, MessageStatus.SENT)
            delay(1200)
            setStatus(list, msgId, MessageStatus.ACKED)
        }
    }

    fun connect(): Boolean {
        val parsed = Endpoint.parse(connectInput)
        if (parsed == null) {
            connectError = "地址格式应为 IP:端口，例如 192.168.1.45:50001"
            return false
        }
        connectError = null
        peerAddress = parsed.toString()
        val newId = "peer@" + parsed
        if (conversations.none { it.id == newId }) {
            conversations.add(0, ConversationUi(newId, peerName, "已连接，发条消息试试", TimeFormat.clock(System.currentTimeMillis()), true))
            chats[newId] = mutableStateListOf()
        }
        return true
    }

    private fun setStatus(list: SnapshotStateList<MessageUi>, msgId: String, status: MessageStatus) {
        val index = list.indexOfFirst { it.msgId == msgId }
        if (index >= 0) list[index] = list[index].copy(status = status)
    }

    private fun updatePreview(convId: String, preview: String, label: String) {
        val index = conversations.indexOfFirst { it.id == convId }
        if (index >= 0) conversations[index] = conversations[index].copy(preview = preview, timeLabel = label)
    }

    companion object {
        const val peerId = "peer@192.168.1.45:50001"
    }
}
