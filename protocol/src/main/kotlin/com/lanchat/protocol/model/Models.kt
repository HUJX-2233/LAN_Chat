package com.lanchat.protocol.model

/**
 * 消息四态（严格四态，与课程 PPT 逐字一致；没有"失败"出口）。
 */
enum class MessageStatus {
    /** 发送中：已落库、尚未发出。 */
    PENDING,

    /** 已发出：已发出，正在等待 ACK。 */
    SENT,

    /** 待重发：超时未收到 ACK，将按退避表重发。 */
    RETRYING,

    /** 已被确认：唯一终态。 */
    ACKED;

    val isTerminal: Boolean get() = this == ACKED

    companion object {
        fun fromDb(value: String): MessageStatus =
            entries.firstOrNull { it.name == value } ?: PENDING
    }
}

/**
 * 一条聊天消息。
 *
 * 排序键是 (seq, tsSent, msgId)：seq 由存储层分配、单机单调，是"不乱序"的唯一依据；
 * tsSent 只用于气泡显示（design.md D3）。
 */
data class ChatMessage(
    val msgId: String,
    val convId: String,
    val seq: Long,
    val body: String,
    val tsSent: Long,
    val tsReceived: Long,
    val outgoing: Boolean,
    val status: MessageStatus,
    val attempts: Int = 0,
)

/** 一个对端一条会话。 */
data class Conversation(
    val id: String,
    val peerName: String,
    val peerIp: String,
    val peerPort: Int,
    val lastSeq: Long = 0L,
    val lastMsgAt: Long = 0L,
)

/**
 * 会话内消息的统一排序规则。存储层必须按此顺序返回，UI 不再排序（review.md §3.5）。
 */
object MessageOrder {
    val COMPARATOR: Comparator<ChatMessage> =
        compareBy<ChatMessage> { it.seq }.thenBy { it.tsSent }.thenBy { it.msgId }
}
