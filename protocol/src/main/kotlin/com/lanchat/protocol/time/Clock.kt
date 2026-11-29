package com.lanchat.protocol.time

/**
 * 时钟抽象：消息时间戳用 [now]，重传/心跳等计时用单调的 [elapsed]。
 * 测试用虚拟时间实现，120 秒退避在测试里是 0 毫秒（development.md §2）。
 */
interface Clock {
    /** 墙钟时间（epoch millis），仅用于展示。 */
    fun now(): Long

    /** 单调毫秒，用于超时与在线判定，不受系统改时间影响。 */
    fun elapsed(): Long
}

/** 生产实现。 */
object SystemClock : Clock {
    override fun now(): Long = System.currentTimeMillis()

    override fun elapsed(): Long = System.nanoTime() / 1_000_000L
}
