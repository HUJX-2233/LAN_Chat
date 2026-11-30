package com.lanchat.data

import androidx.room.withTransaction
import com.lanchat.data.entity.ConversationEntity
import com.lanchat.data.entity.MessageEntity
import com.lanchat.protocol.model.ChatMessage
import com.lanchat.protocol.model.Conversation
import com.lanchat.protocol.model.MessageStatus
import com.lanchat.protocol.store.ChatStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * ChatStore 的 Room 实现。语义与 MemoryChatStore 一致：
 * - nextSeq / saveIncomingIfAbsent 在事务内完成；
 * - 唯一索引负责去重，插入返回 -1 即视为重复；
 * - ACKED 为终态，禁止回退。
 */
class RoomChatStore(private val db: LanChatDatabase) : ChatStore {

    private val convDao = db.conversationDao()
    private val messageDao = db.messageDao()

    override suspend fun openConversation(
        id: String,
        peerName: String,
        peerIp: String,
        peerPort: Int,
    ): Conversation = db.withTransaction {
        if (convDao.find(id) == null) {
            convDao.insert(ConversationEntity(id = id, peerName = peerName, peerIp = peerIp, peerPort = peerPort))
        } else {
            convDao.updatePeer(id, peerName, peerIp, peerPort)
        }
        convDao.find(id)!!.toModel()
    }

    override suspend fun conversation(convId: String): Conversation? = convDao.find(convId)?.toModel()

    override fun observeConversations(): Flow<List<Conversation>> =
        convDao.observeAll().map { list -> list.map { it.toModel() } }

    override suspend fun nextSeq(convId: String): Long = db.withTransaction {
        val conv = convDao.find(convId) ?: error("conversation not found: " + convId)
        val next = conv.lastSeq + 1
        convDao.updateLastSeq(convId, next)
        next
    }

    override suspend fun saveOutgoing(
        msgId: String,
        convId: String,
        seq: Long,
        body: String,
        ts: Long,
    ): ChatMessage = db.withTransaction {
        val entity = MessageEntity(
            msgId = msgId,
            convId = convId,
            seq = seq,
            body = body,
            tsSent = ts,
            tsReceived = ts,
            outgoing = true,
            status = MessageStatus.PENDING.name,
            attempts = 0,
        )
        messageDao.insertIgnore(entity)
        convDao.raiseLastMsgAt(convId, ts)
        messageDao.find(msgId)?.toModel() ?: entity.toModel()
    }

    override suspend fun appendOutgoing(
        msgId: String,
        convId: String,
        body: String,
        ts: Long,
    ): ChatMessage = db.withTransaction {
        val conv = convDao.find(convId) ?: error("conversation not found: " + convId)
        val seq = conv.lastSeq + 1
        convDao.updateLastSeq(convId, seq)
        val entity = MessageEntity(
            msgId = msgId,
            convId = convId,
            seq = seq,
            body = body,
            tsSent = ts,
            tsReceived = ts,
            outgoing = true,
            status = MessageStatus.PENDING.name,
            attempts = 0,
        )
        val rowId = messageDao.insertIgnore(entity)
        // msgId 是 UUID，撞号说明调用方复用了同一 id（例如重试逻辑写错）：
        // 此时返回库里那条旧消息会让调用方以为"刚写进去了"，必须显式失败（R-406）。
        check(rowId != -1L) { "appendOutgoing 收到重复 msgId：" + msgId }
        convDao.raiseLastMsgAt(convId, ts)
        messageDao.find(msgId)?.toModel() ?: entity.toModel()
    }

    override suspend fun updateStatus(msgId: String, status: MessageStatus, attempts: Int) {
        db.withTransaction {
            val current = messageDao.find(msgId) ?: return@withTransaction
            if (MessageStatus.fromDb(current.status).isTerminal && !status.isTerminal) return@withTransaction
            messageDao.updateStatus(msgId, status.name, attempts)
        }
    }

    override suspend fun saveIncomingIfAbsent(
        msgId: String,
        convId: String,
        seq: Long,
        body: String,
        tsSent: Long,
        tsReceived: Long,
    ): Boolean = db.withTransaction {
        val entity = MessageEntity(
            msgId = msgId,
            convId = convId,
            seq = seq,
            body = body,
            tsSent = tsSent,
            tsReceived = tsReceived,
            outgoing = false,
            status = MessageStatus.ACKED.name,
            attempts = 0,
        )
        // msgId 是主键：插入被忽略只可能是同一条消息重复到达；seq 重复不再拒收。
        val rowId = messageDao.insertIgnore(entity)
        if (rowId == -1L) {
            false
        } else {
            convDao.raiseLastMsgAt(convId, tsSent)
            true
        }
    }

    override suspend fun pendingOutgoing(convId: String): List<ChatMessage> =
        messageDao.pendingOutgoing(convId).map { it.toModel() }

    override suspend fun messages(convId: String): List<ChatMessage> =
        messageDao.list(convId).map { it.toModel() }

    override fun observeMessages(convId: String): Flow<List<ChatMessage>> =
        messageDao.observe(convId).map { list -> list.map { it.toModel() } }

    override fun observeRecentMessages(convId: String, limit: Int): Flow<List<ChatMessage>> =
        messageDao.observeRecent(convId, limit).map { list -> list.map { it.toModel() } }

    override suspend fun messagesBefore(
        convId: String,
        beforeSeq: Long,
        beforeTsSent: Long,
        beforeMsgId: String,
        limit: Int,
    ): List<ChatMessage> =
        messageDao.before(convId, beforeSeq, beforeTsSent, beforeMsgId, limit).map { it.toModel() }

    override fun observeLastMessage(convId: String): Flow<ChatMessage?> =
        messageDao.observeLast(convId).map { it?.toModel() }

    override suspend fun touchConversation(convId: String, lastMsgAt: Long) {
        convDao.raiseLastMsgAt(convId, lastMsgAt)
    }

    override suspend fun close() {
        db.close()
    }
}

internal fun ConversationEntity.toModel(): Conversation = Conversation(
    id = id,
    peerName = peerName,
    peerIp = peerIp,
    peerPort = peerPort,
    lastSeq = lastSeq,
    lastMsgAt = lastMsgAt,
)

internal fun MessageEntity.toModel(): ChatMessage = ChatMessage(
    msgId = msgId,
    convId = convId,
    seq = seq,
    body = body,
    tsSent = tsSent,
    tsReceived = tsReceived,
    outgoing = outgoing,
    status = MessageStatus.fromDb(status),
    attempts = attempts,
)
