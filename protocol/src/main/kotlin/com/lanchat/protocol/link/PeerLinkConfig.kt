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
    /**
     * 内存中在途消息的容量上限（R-010/R-110）。
     * 超出部分不丢：消息已落库，留在 PENDING，调度协程有空位时再按 seq 顺序捞回。
     */
    val maxPending: Int = 200,
    /** 单轮最多发送多少条，避免积压时一次性打出成百上千个包。 */
    val maxBatchPerRound: Int = 20,
    /** 一轮打满后到下一轮的间隔：给对端收包队列留出消费时间（R-113/R-115）。 */
    val batchPacingMs: Long = 50,
    /**
     * 是否只接受来自 [PeerLink.peerHost] / [PeerLink.peerPort] 的数据报（R-210）。
     * 生产必须开启：固定端口下关掉它，内网任意主机都能往会话里注入消息。
     * 测试替身与"对端换 IP 后仍要收包"的特殊场景可显式关闭。
     */
    val verifySource: Boolean = true,
    /**
     * 是否把 ACK / PONG / HELLO 的响应发回**数据报实际来源地址**，而不是用户手输的地址。
     *
     * 真机联调必须开启：若对端因 NAT、多网卡、或端口被占用后退到临时端口，
     * 数据报的真实源端口与配置值不同，回 ACK 到手输地址会永远到不了对端，
     * 表现就是"能收到对方消息，但自己的消息永远停在待重发"（D-022）。
     */
    val replyToSource: Boolean = true,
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
        require(maxPending > 0) { "maxPending 必须为正" }
        require(maxBatchPerRound in 1..maxPending) {
            "maxBatchPerRound 必须在 1..maxPending 之间"
        }
    }
}
