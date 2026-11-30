package com.lanchat.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** 一个对端一条会话（development.md §5）。 */
@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    /** 对端自报的名字（HELLO 携带），会被对端更新覆盖。 */
    val peerName: String,
    val peerIp: String,
    val peerPort: Int,
    val lastSeq: Long = 0L,
    val lastMsgAt: Long = 0L,
    /** 本机已分配的最大消息显示序号，落库时自增取号（跨设备排序的唯一依据）。 */
    val lastLocalOrder: Long = 0L,
    /**
     * 用户手动设置的会话名（别名）。非空时**优先于** [peerName] 显示。
     * 与 peerName 分开存的原因：对端每次 HELLO 都会刷新 peerName，
     * 若共用一个字段，用户改的名字会在下一次重连时被冲掉。
     */
    val alias: String? = null,
)

/**
 * messages：msgId 主键天然去重。
 *
 * 两套序号：`seq` 是发送方的会话内序号（协议用，两台设备各自从 1 开始）；
 * `localOrder` 是本机落库序号（显示用）。用 `seq` 做显示序会把双方消息交织，见 D-024。
 */
@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["convId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        // 去重只认 msgId 主键；(convId, seq) 只用于协议侧乱序检测，不能唯一。
        Index(value = ["convId", "seq"]),
        // 显示顺序与分页按本机序号走。
        Index(value = ["convId", "localOrder"]),
    ],
)
data class MessageEntity(
    @PrimaryKey val msgId: String,
    val convId: String,
    val seq: Long,
    val body: String,
    val tsSent: Long,
    val tsReceived: Long,
    val outgoing: Boolean,
    val status: String,
    val attempts: Int = 0,
    /** 本机会话内单调序号（显示顺序）。迁移时按旧排序补号。 */
    val localOrder: Long = 0L,
)

/** 对端设备信息；online 落库只是为了重启后先显示上次状态。 */
@Entity(tableName = "peers")
data class PeerEntity(
    @PrimaryKey val deviceId: String,
    val name: String,
    val ip: String,
    val port: Int,
    val lastSeenAt: Long,
    val online: Boolean = false,
)
