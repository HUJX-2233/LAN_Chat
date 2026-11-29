package com.lanchat.protocol

/**
 * 一条 UDP 报文。整包即一条报文，无分帧。
 *
 * @param v 协议版本
 * @param type 报文类型
 * @param from 发送方 deviceId
 * @param msgId 消息 UUID（仅 DATA）
 * @param seq 会话内单调序号（仅 DATA）
 * @param ts 发送方本机时间戳，仅用于显示
 * @param ackMsgId 被确认的 msgId（仅 ACK）
 * @param body 正文（仅 DATA）
 */
data class Frame(
    val v: Int = Protocol.VERSION,
    val type: FrameType,
    val from: String,
    val msgId: String? = null,
    val seq: Long = 0L,
    val ts: Long = 0L,
    val ackMsgId: String? = null,
    val body: String? = null,
    /** HELLO 可携带的对端显示名，可选字段，用于会话列表展示。 */
    val name: String? = null,
) {
    companion object {
        fun hello(from: String, ts: Long, name: String? = null): Frame =
            Frame(type = FrameType.HELLO, from = from, ts = ts, name = name)

        fun ping(from: String, ts: Long): Frame = Frame(type = FrameType.PING, from = from, ts = ts)

        fun pong(from: String, ts: Long): Frame = Frame(type = FrameType.PONG, from = from, ts = ts)

        fun data(from: String, msgId: String, seq: Long, body: String, ts: Long): Frame =
            Frame(type = FrameType.DATA, from = from, msgId = msgId, seq = seq, ts = ts, body = body)

        fun ack(from: String, ackMsgId: String, ts: Long): Frame =
            Frame(type = FrameType.ACK, from = from, ts = ts, ackMsgId = ackMsgId)
    }
}
