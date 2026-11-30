package com.lanchat.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.lanchat.data.entity.ConversationEntity
import com.lanchat.data.entity.MessageEntity
import com.lanchat.data.entity.PeerEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun find(id: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entity: ConversationEntity): Long

    @Query("UPDATE conversations SET peerName = :peerName, peerIp = :peerIp, peerPort = :peerPort WHERE id = :id")
    suspend fun updatePeer(id: String, peerName: String, peerIp: String, peerPort: Int)

    /** 只更新对端自报的名字；用户设置的 [alias] 不受影响。 */
    @Query("UPDATE conversations SET peerName = :peerName WHERE id = :id")
    suspend fun updatePeerName(id: String, peerName: String)

    /** 设置/清除用户别名（传 null 或空串表示恢复显示对端名字）。 */
    @Query("UPDATE conversations SET alias = :alias WHERE id = :id")
    suspend fun updateAlias(id: String, alias: String?)

    @Query("UPDATE conversations SET lastSeq = :seq WHERE id = :id")
    suspend fun updateLastSeq(id: String, seq: Long)

    @Query("UPDATE conversations SET lastLocalOrder = :order WHERE id = :id")
    suspend fun updateLastLocalOrder(id: String, order: Long)

    @Query("UPDATE conversations SET lastMsgAt = :at WHERE id = :id")
    suspend fun updateLastMsgAt(id: String, at: Long)

    @Query("UPDATE conversations SET lastMsgAt = :at WHERE id = :id AND lastMsgAt < :at")
    suspend fun raiseLastMsgAt(id: String, at: Long)

    @Query("SELECT * FROM conversations ORDER BY lastMsgAt DESC")
    fun observeAll(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations ORDER BY lastMsgAt DESC")
    suspend fun all(): List<ConversationEntity>

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface MessageDao {
    // 排序责任在存储层（review.md §3.5）：主序是 localOrder（本机落库顺序），
    // 不能用 seq——双方 seq 各自从 1 开始，会交织（D-024）。
    @Query("SELECT * FROM messages WHERE convId = :convId ORDER BY localOrder ASC, msgId ASC")
    fun observe(convId: String): Flow<List<MessageEntity>>

    /** 只取最近 limit 条：先按倒序截断，再交给上层按升序展示（E-04）。 */
    @Query("SELECT * FROM (SELECT * FROM messages WHERE convId = :convId ORDER BY localOrder DESC, msgId DESC LIMIT :limit) ORDER BY localOrder ASC, msgId ASC")
    fun observeRecent(convId: String, limit: Int): Flow<List<MessageEntity>>

    /**
     * 早于复合游标的最近 limit 条。localOrder 是会话内唯一且单调的，
     * 所以游标只需 (localOrder, msgId) 两段，不必再拼 seq/tsSent（R-501 已由 D-024 根治）。
     */
    @Query(
        "SELECT * FROM (" +
            "SELECT * FROM messages WHERE convId = :convId AND (" +
            "localOrder < :beforeOrder OR " +
            "(localOrder = :beforeOrder AND msgId < :beforeMsgId)" +
            ") ORDER BY localOrder DESC, msgId DESC LIMIT :limit" +
            ") ORDER BY localOrder ASC, msgId ASC",
    )
    suspend fun before(
        convId: String,
        beforeOrder: Long,
        beforeMsgId: String,
        limit: Int,
    ): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE convId = :convId ORDER BY localOrder ASC, msgId ASC")
    suspend fun list(convId: String): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE convId = :convId ORDER BY localOrder DESC, msgId DESC LIMIT 1")
    fun observeLast(convId: String): Flow<MessageEntity?>

    @Query("SELECT * FROM messages WHERE convId = :convId ORDER BY localOrder DESC, msgId DESC LIMIT 1")
    suspend fun last(convId: String): MessageEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: MessageEntity): Long

    @Query("SELECT * FROM messages WHERE msgId = :msgId")
    suspend fun find(msgId: String): MessageEntity?

    @Query("UPDATE messages SET status = :status, attempts = :attempts WHERE msgId = :msgId")
    suspend fun updateStatus(msgId: String, status: String, attempts: Int)

    @Query("SELECT * FROM messages WHERE convId = :convId AND outgoing = 1 AND status != 'ACKED' ORDER BY seq ASC")
    suspend fun pendingOutgoing(convId: String): List<MessageEntity>

    @Query("SELECT COUNT(*) FROM messages WHERE convId = :convId")
    suspend fun count(convId: String): Int

    @Query("SELECT COUNT(*) FROM messages")
    suspend fun countAll(): Int
}

@Dao
interface PeerDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(peer: PeerEntity)

    @Query("SELECT * FROM peers WHERE deviceId = :deviceId")
    suspend fun find(deviceId: String): PeerEntity?

    @Query("UPDATE peers SET online = :online, lastSeenAt = :at WHERE deviceId = :deviceId")
    suspend fun markOnline(deviceId: String, online: Boolean, at: Long)

    @Query("UPDATE peers SET online = 0")
    suspend fun markAllOffline()
}
