package com.lanchat.protocol.link

/**
 * 重传与心跳参数。默认值与 development.md §6.2 / §6.6 一致：
 * 前 5 次 1/2/4/8/16s 快退避，第 6 次起每 30s 定长轮询，直到收到 ACK。
 */
data class PeerLinkConfig(
    val heartbeatMs: Long = 10_000,
    val offlineAfterMs: Long = 30_000,
    val fastRetriesMs: List<Long> = listOf(1_000, 2_000, 4_000, 8_000, 16_000),
    val slowRetryMs: Long = 30_000,
    /** 收到对端任意帧时"立即补发全部未确认"的最短间隔，防止 ACK 风暴。 */
    val resendAllCooldownMs: Long = 1_000,
    /** 收到 HELLO 时回 HELLO 的最小间隔：对端重启后也能重新拿到我方设备名。 */
    val helloReplyCooldownMs: Long = 2_000,
) {
    /**
     * [attempts] 为第几次发送（从 1 开始），返回下一次重发前的等待毫秒。
     * 仅在已发送过至少一次后调用；无对端流量时严格按 1/2/4/8/16/30s。
     */
    fun retryDelayMs(attempts: Int): Long {
        require(attempts >= 1) { "attempts 从 1 开始" }
        return fastRetriesMs.getOrNull(attempts - 1) ?: slowRetryMs
    }

    init {
        require(heartbeatMs > 0) { "heartbeatMs 必须为正" }
        require(offlineAfterMs >= heartbeatMs) { "offlineAfterMs 不应小于心跳周期" }
        require(resendAllCooldownMs >= 0) { "resendAllCooldownMs 不能为负" }
    }
}
