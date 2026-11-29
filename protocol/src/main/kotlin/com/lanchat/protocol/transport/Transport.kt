package com.lanchat.protocol.transport

import kotlinx.coroutines.flow.Flow

/** 一个到达的原始数据报，附带来源地址，供回 ACK 使用。 */
class Datagram(
    val bytes: ByteArray,
    val host: String,
    val port: Int,
)

/**
 * 传输抽象（development.md §4.2）。UDP 只是其实现之一，测试用内存实现注入丢包/乱序/重复。
 *
 * 语义：允许乱序、重复、截断；[send] 尽力而为，允许静默失败；[close] 幂等。
 */
interface Transport {
    /** 本端实际监听的端口；未绑定返回 0。 */
    val localPort: Int

    /** 收到的原始字节流。 */
    val incoming: Flow<Datagram>

    /** 尽力发送一包。 */
    suspend fun send(bytes: ByteArray, host: String, port: Int)

    /** 释放资源，幂等。 */
    fun close()
}
