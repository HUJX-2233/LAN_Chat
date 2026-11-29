package com.lanchat.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** 一个对端一条会话（development.md §5）。 */
@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val peerName: String,
    val peerIp: String,
    val peerPort: Int,
    val lastSeq: Long = 0L,
    val lastMsgAt: Long = 0L,
)

/**
 * messages：msgId 主键天然去重；(convId, seq, outgoing) 唯一索引兜底"对端重号"。
 * status 存枚举名，避免 TypeConverter，迁移时可读。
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
        // 去重只认 msgId 主键；(convId, seq) 只用于排序与乱序检测，不能唯一，
        // 否则对端卸载重装后序号从 1 重来会把新消息判成重复。
        Index(value = ["convId", "seq"]),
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
