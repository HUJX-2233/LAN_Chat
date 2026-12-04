package com.lanchat.protocol.store

import com.lanchat.protocol.model.ChatMessage
import com.lanchat.protocol.model.Conversation
import com.lanchat.protocol.model.MessageStatus
import kotlinx.coroutines.flow.Flow

/**
 * 持久化接口（development.md §4.1）。Room 实现见 app 模块，内存实现用于纯 JVM 测试。
 *
 * 三处事务边界（缺一"不丢失"即为空话）：
 * 1. [nextSeq] 内部自增，并发调用不重号；
 * 2. "落库 + 回 ACK"由调用方保证先提交后发包；
 * 3. [updateStatus] 与 attempts 一起写。
 */
interface ChatStore {
    /** 创建或更新会话元数据，返回最新会话。 */
    suspend fun openConversation(id: String, peerName: String, peerIp: String, peerPort: Int): Conversation

    /**
     * 设置会话显示名（用户别名）。传 null 或空串表示清除别名、恢复显示对端名字。
     * 实现须保证：**只改 alias，绝不动 peerName**——否则对端下次 HELLO 会把用户设置冲掉。
     */
    suspend fun renameConversation(convId: String, alias: String?)

    /**
     * 删除会话及其全部消息（外键 CASCADE），删除不存在的会话是空操作。
     *
     * 调用方**必须先断开该会话的链路**：PeerLink 内存队列里还挂着待重发的消息，
     * 边删边发会让已删除的消息继续以 DATA 帧出现在对端的聊天页里。
     */
    suspend fun deleteConversation(convId: String)

    suspend fun conversation(convId: String): Conversation?

    /** 会话列表按 lastMsgAt 降序。 */
    fun observeConversations(): Flow<List<Conversation>>

    /** 事务内取下一个发送序号并持久化 lastSeq。 */
    suspend fun nextSeq(convId: String): Long

    /** 先落库再发包：写一条 PENDING 的出站消息。 */
    suspend fun saveOutgoing(msgId: String, convId: String, seq: Long, body: String, ts: Long): ChatMessage

    /**
     * 取号 + 落库在**同一个事务**内完成（development.md §5 的第一处原子边界）。
     * 发送路径必须用它，避免 nextSeq 与 saveOutgoing 之间崩溃产生空号。
     */
    suspend fun appendOutgoing(msgId: String, convId: String, body: String, ts: Long): ChatMessage

    /** 改状态与重试次数；ACKED 为终态，实现须拒绝将其改回其他状态。 */
    suspend fun updateStatus(msgId: String, status: MessageStatus, attempts: Int)

    /**
     * 入站消息原子落库：msgId 已存在返回 false（去重的唯一实现点），否则写入并返回 true。
     * seq 只用于排序，**不参与去重**：对端卸载重装后序号会从 1 重来，同 seq 的新消息必须入库；
     * 返回 true 才允许回 ACK（ACK 语义 = 已持久化）。
     */
    suspend fun saveIncomingIfAbsent(
        msgId: String,
        convId: String,
        seq: Long,
        body: String,
        tsSent: Long,
        tsReceived: Long,
    ): Boolean

    /** 未完成发送的消息（仅排除 ACKED），按 seq 升序，供重启续传。 */
    suspend fun pendingOutgoing(convId: String): List<ChatMessage>

    /** 会话全部消息，必须按 [com.lanchat.protocol.model.MessageOrder] 升序返回。 */
    suspend fun messages(convId: String): List<ChatMessage>

    fun observeMessages(convId: String): Flow<List<ChatMessage>>

    /**
     * 只观察会话最近 [limit] 条消息（按 [com.lanchat.protocol.model.MessageOrder] 升序）。
     * 千条历史不能一次全量加载（R-018/E-04）；更早的消息由 UI 上翻时再用 [messagesBefore] 取。
     */
    fun observeRecentMessages(convId: String, limit: Int): Flow<List<ChatMessage>>

    /**
     * 早于游标的最近 [limit] 条消息（升序），供上翻加载更早历史。
     *
     * 游标是 `(localOrder, msgId)`：`localOrder` 是**本机**会话内单调序号，会话内唯一，
     * 因此不需要再拼 seq/tsSent（D-024 之后 seq 已不参与显示排序）。
     */
    suspend fun messagesBefore(
        convId: String,
        beforeOrder: Long,
        beforeMsgId: String,
        limit: Int,
    ): List<ChatMessage>

    /** 会话最后一条消息，供会话列表预览，避免为每行加载全部历史。 */
    fun observeLastMessage(convId: String): Flow<ChatMessage?>

    /** 更新会话最后活跃时间（收到消息时调用）。 */
    suspend fun touchConversation(convId: String, lastMsgAt: Long)

    suspend fun close()
}
