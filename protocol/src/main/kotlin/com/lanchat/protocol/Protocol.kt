package com.lanchat.protocol

/**
 * 协议常量。数值改动必须同步 docs/design.md 第 3 节。
 */
object Protocol {
    /** 协议版本，版本不符的包一律丢弃。 */
    const val VERSION: Int = 1

    /** 单条正文上限（按 Unicode 码点计），超长直接拒绝，不做分片。 */
    const val MAX_BODY_CHARS: Int = 300

    /** 单包字节上限，超过即拒绝编码/解码。 */
    const val MAX_PACKET_BYTES: Int = 1200

    /** 默认监听端口。 */
    const val DEFAULT_PORT: Int = 50001

    /** deviceId 长度上限，防止坏包构造超长字段。 */
    const val MAX_ID_CHARS: Int = 64

    /** 设备显示名长度上限。 */
    const val MAX_NAME_CHARS: Int = 32

    /** 报文正文中 URL 以外的纯数字字段上限，抵御异常大数（seq/ts）。 */
    const val MAX_SEQ: Long = Long.MAX_VALUE
}

/** 报文类型，与 design.md §3 一致。 */
enum class FrameType {
    HELLO,
    DATA,
    ACK,
    PING,
    PONG;

    companion object {
        fun fromWire(value: String): FrameType? = entries.firstOrNull { it.name == value }
    }
}
