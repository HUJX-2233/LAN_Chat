package com.lanchat.protocol.testing

import com.lanchat.protocol.model.ChatMessage
import com.lanchat.protocol.model.Conversation
import com.lanchat.protocol.model.MessageOrder
import com.lanchat.protocol.model.MessageStatus
import com.lanchat.protocol.store.ChatStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 内存版 ChatStore：与 Room 实现共享同一套语义，用于纯 JVM 协议测试。
 * 放在 main 源集，便于集成测试与"本机双端点演示"复用。
 */
class MemoryChatStore : ChatStore {

    private val mutex = Mutex()
    // 流式读取与写入可能并发（回环集成测试里两个端点各跑各的协程），用并发容器保证安全。
    private val conversations = java.util.concurrent.ConcurrentHashMap<String, Conversation>()
    private val messages = java.util.concurrent.ConcurrentHashMap<String, ChatMessage>()
    private val revision = MutableStateFlow(0L)

    override suspend fun openConversation(id: String, peerName: String, peerIp: String, peerPort: Int): Conversation =
        mutex.withLock {
            val existing = conversations[id]
            val conv = if (existing == null) {
                Conversation(id = id, peerName = peerName, peerIp = peerIp, peerPort = peerPort)
            } else {
                existing.copy(peerName = peerName, peerIp = peerIp, peerPort = peerPort)
            }
            conversations[id] = conv
            bump()
            conv
        }

    override suspend fun deleteConversation(convId: String) {
        mutex.withLock {
            // 与 Room 的外键 CASCADE 对齐：会话行与它名下所有消息一起消失。
            conversations.remove(convId)
            messages.values.filter { it.convId == convId }.forEach { messages.remove(it.msgId) }
            bump()
        }
    }

    override suspend fun conversation(convId: String): Conversation? = mutex.withLock { conversations[convId] }

    override suspend fun renameConversation(convId: String, alias: String?) {
        mutex.withLock {
            val current = conversations[convId] ?: return@withLock
            // 与 Room 实现一致：空串等价于清除别名；只改 alias，不动 peerName。
            conversations[convId] = current.copy(alias = alias?.trim()?.takeIf { it.isNotEmpty() })
            bump()
        }
    }

    override fun observeConversations(): Flow<List<Conversation>> = mappers { list ->
        list.sortedWith(compareByDescending<Conversation> { it.lastMsgAt }.thenBy { it.id })
    }

    override suspend fun nextSeq(convId: String): Long = mutex.withLock {
        val conv = conversations[convId] ?: error("conversation not found: $convId")
        val next = conv.lastSeq + 1
        conversations[convId] = conv.copy(lastSeq = next)
        bump()
        next
    }

    override suspend fun saveOutgoing(msgId: String, convId: String, seq: Long, body: String, ts: Long): ChatMessage =
        mutex.withLock {
            val message = ChatMessage(
                msgId = msgId,
                convId = convId,
                seq = seq,
                body = body,
                tsSent = ts,
                tsReceived = System.currentTimeMillis(),
                outgoing = true,
                status = MessageStatus.PENDING,
            )
            messages[msgId] = message
            conversations[convId] = conversations[convId]?.copy(lastMsgAt = ts) ?: conversations.getValue(convId)
            bump()
            message
        }

    override suspend fun appendOutgoing(msgId: String, convId: String, body: String, ts: Long): ChatMessage =
        mutex.withLock {
            val conv = conversations[convId] ?: error("conversation not found: " + convId)
            // 与 Room 实现一致：重复 msgId 视为调用方错误，不能静默返回旧消息（R-406）。
            check(!messages.containsKey(msgId)) { "appendOutgoing 收到重复 msgId：" + msgId }
            val seq = conv.lastSeq + 1
            val order = conv.lastLocalOrder + 1
            val message = ChatMessage(
                msgId = msgId,
                convId = convId,
                seq = seq,
                body = body,
                tsSent = ts,
                tsReceived = System.currentTimeMillis(),
                outgoing = true,
                status = MessageStatus.PENDING,
                localOrder = order,
            )
            conversations[convId] = conv.copy(
                lastSeq = seq,
                lastMsgAt = maxOf(conv.lastMsgAt, ts),
                lastLocalOrder = order,
            )
            messages[msgId] = message
            bump()
            message
        }

    override suspend fun updateStatus(msgId: String, status: MessageStatus, attempts: Int) = mutex.withLock {
        val current = messages[msgId] ?: return@withLock
        if (current.status.isTerminal && !status.isTerminal) return@withLock
        messages[msgId] = current.copy(status = status, attempts = attempts)
        bump()
    }

    override suspend fun saveIncomingIfAbsent(
        msgId: String,
        convId: String,
        seq: Long,
        body: String,
        tsSent: Long,
        tsReceived: Long,
    ): Boolean = mutex.withLock {
        // 去重只认 msgId（主键）。seq 只用于协议侧乱序检测：对端卸载重装后序号会从 1 重来，
        // 同 seq 但不同 msgId 是新消息，必须落库，否则"已回 ACK 却丢失"。
        if (messages.containsKey(msgId)) return@withLock false
        val conv = conversations[convId]
        val order = (conv?.lastLocalOrder ?: 0L) + 1
        messages[msgId] = ChatMessage(
            msgId = msgId,
            convId = convId,
            seq = seq,
            body = body,
            tsSent = tsSent,
            tsReceived = tsReceived,
            outgoing = false,
            status = MessageStatus.ACKED,
            localOrder = order,
        )
        conversations[convId]?.let {
            conversations[convId] = it.copy(
                lastMsgAt = maxOf(it.lastMsgAt, tsSent),
                lastLocalOrder = order,
            )
        }
        bump()
        true
    }

    override suspend fun pendingOutgoing(convId: String): List<ChatMessage> = mutex.withLock {
        messages.values.filter { it.convId == convId && it.outgoing && !it.status.isTerminal }
            .sortedWith(MessageOrder.COMPARATOR)
    }

    override suspend fun messages(convId: String): List<ChatMessage> = mutex.withLock {
        messages.values.filter { it.convId == convId }.sortedWith(MessageOrder.COMPARATOR)
    }

    override fun observeMessages(convId: String): Flow<List<ChatMessage>> =
        revision.map { messages.values.filter { it.convId == convId }.sortedWith(MessageOrder.COMPARATOR) }

    override fun observeRecentMessages(convId: String, limit: Int): Flow<List<ChatMessage>> =
        revision.map {
            messages.values
                .filter { it.convId == convId }
                .sortedWith(MessageOrder.COMPARATOR)
                .takeLast(limit)
        }

    override suspend fun messagesBefore(
        convId: String,
        beforeOrder: Long,
        beforeMsgId: String,
        limit: Int,
    ): List<ChatMessage> = mutex.withLock {
        messages.values
            .filter { it.convId == convId && compareToCursor(it, beforeOrder, beforeMsgId) < 0 }
            .sortedWith(MessageOrder.COMPARATOR)
            .takeLast(limit)
    }

    /** 与显示排序 `(localOrder, msgId)` 完全一致的游标比较。 */
    private fun compareToCursor(message: ChatMessage, order: Long, msgId: String): Int {
        val byOrder = message.localOrder.compareTo(order)
        return if (byOrder != 0) byOrder else message.msgId.compareTo(msgId)
    }

    override fun observeLastMessage(convId: String): Flow<ChatMessage?> =
        revision.map { messages.values.filter { it.convId == convId }.maxWithOrNull(MessageOrder.COMPARATOR) }

    override suspend fun touchConversation(convId: String, lastMsgAt: Long) {
        mutex.withLock {
            val current = conversations[convId] ?: return@withLock
            conversations[convId] = current.copy(lastMsgAt = maxOf(current.lastMsgAt, lastMsgAt))
            bump()
        }
    }

    override suspend fun close() = mutex.withLock {
        messages.clear()
        conversations.clear()
        bump()
    }

    private fun <T> mappers(transform: (List<Conversation>) -> List<T>): Flow<List<T>> =
        revision.map { transform(conversations.values.toList()) }

    private fun bump() {
        revision.value = revision.value + 1
    }
}
