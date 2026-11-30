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
 * 三个序号，职责不同：
 * - [seq]：**发送方**的会话内单调序号。只对"同一发送方的消息"有意义：保证对方连发 3 条时，
 *   即使网络乱序到达，也能按其发送顺序展示。跨发送方比较没有意义（双方都从 1 开始）。
 * - [localOrder]：**本机**会话内单调序号，落库时分配。用于跨发送方定序——
 *   即"我收到的先后"。它免疫时钟偏移，也不受对方 seq 从 1 重来的影响。
 * - [tsSent]：气泡上显示的时刻，不参与排序。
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
    /** 本机会话内单调序号，跨发送方定序的依据（D-024）。 */
    val localOrder: Long = 0L,
)

/** 一个对端一条会话。 */
data class Conversation(
    val id: String,
    /** 对端自报的名字（HELLO 携带），会被对端更新覆盖。 */
    val peerName: String,
    val peerIp: String,
    val peerPort: Int,
    val lastSeq: Long = 0L,
    val lastMsgAt: Long = 0L,
    /** 本机已分配的最大 [ChatMessage.localOrder]，落库时自增取号。 */
    val lastLocalOrder: Long = 0L,
    /** 用户手动设置的会话名，非空时优先显示。与 [peerName] 分开存，避免被对端刷新覆盖。 */
    val alias: String? = null,
) {
    /**
     * 实际显示的名字：用户别名 > 对端自报名字 > 地址。
     *
     * UI 一律用这个属性，不要直接用 [peerName]——否则改了名之后
     * 界面上会同时出现两个名字（列表用别名、聊天页用 peerName）。
     */
    val displayName: String
        get() = alias?.takeIf { it.isNotBlank() }
            ?: peerName.takeIf { it.isNotBlank() && it != peerIp }
            ?: peerIp
}

/**
 * 会话内消息的统一排序规则。存储层必须按此顺序返回，UI 不再排序（review.md §3.5）。
 *
 * 两级排序，对应两个不同的语义：
 * 1. **同一批次内**（同一次落库的连续消息）按 `(localOrder, msgId)`——即"我看到的先后"；
 * 2. 同一发送方内部，`seq` 保证发送顺序；`localOrder` 已按到达顺序分配，
 *    而到达顺序在正常网络下与发送顺序一致，因此不需要额外重排。
 *
 * 为什么不再用 `seq` 做主序：`seq` 是每台设备各自的单调序列，
 * 双向会话里 A1/B1/A2/B2 会被交织成与真实时间无关的顺序（D-024）。
 *
 * 为什么保留 [ChatMessage.seq]：它是协议去重、乱序检测与重传的依据，
 * 也是"对方连发三条按原序显示"的证据，只是不再跨发送方参与排序。
 */
object MessageOrder {
    val COMPARATOR: Comparator<ChatMessage> =
        compareBy<ChatMessage> { it.localOrder }.thenBy { it.msgId }
}
