package com.lanchat.protocol

import com.lanchat.protocol.link.PeerLink
import com.lanchat.protocol.link.PeerLinkConfig
import com.lanchat.protocol.model.MessageStatus
import com.lanchat.protocol.testing.MemoryChatStore
import com.lanchat.protocol.time.SystemClock
import com.lanchat.protocol.transport.UdpTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 真实 UDP 回环集成测试：两个端点各自 bind 随机端口，经 127.0.0.1 互发并等待 ACK。
 * 这是"无真机"环境下对 UdpTransport + PeerLink 的端到端证据（G1 替代方案，plan.md P-B4）。
 */
class UdpLoopbackIntegrationTest {

    @Test(timeout = 30_000)
    fun 两个真实UDP端点互发消息并确认() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transportA = UdpTransport.open(port = 0, scope = scope)
        val transportB = UdpTransport.open(port = 0, scope = scope)
        val portA = transportA.localPort
        val portB = transportB.localPort

        val storeA = MemoryChatStore()
        val storeB = MemoryChatStore()
        val convA = "peer-127.0.0.1:" + portB
        val convB = "peer-127.0.0.1:" + portA
        storeA.openConversation(convA, "B", "127.0.0.1", portB)
        storeB.openConversation(convB, "A", "127.0.0.1", portA)

        val config = PeerLinkConfig(heartbeatMs = 500, offlineAfterMs = 2_000)
        val linkA = PeerLink(
            convA, "device-a", "A", "127.0.0.1", portB,
            storeA, transportA, SystemClock, config, scope,
        )
        val linkB = PeerLink(
            convB, "device-b", "B", "127.0.0.1", portA,
            storeB, transportB, SystemClock, config, scope,
        )
        linkA.start()
        linkB.start()

        try {
            waitUntil("两端互相在线") { linkA.online.value && linkB.online.value }

            repeat(5) { index ->
                linkA.send("真实 UDP 第 " + (index + 1) + " 条")
            }
            linkB.send("B 侧回一条")

            waitUntil("A 的 5 条全部 ACKED") {
                storeA.messages(convA).count { it.outgoing && it.status == MessageStatus.ACKED } == 5
            }
            waitUntil("B 收到 5 条") {
                storeB.messages(convB).count { !it.outgoing } == 5
            }
            waitUntil("B 发出的一条也 ACKED") {
                storeB.messages(convB).count { it.outgoing && it.status == MessageStatus.ACKED } == 1
            }

            val receivedOnA = storeA.messages(convA).filter { !it.outgoing }
            assertEquals(1, receivedOnA.size)
            assertEquals("B 侧回一条", receivedOnA.single().body)
            assertEquals((1L..5L).toList(), storeB.messages(convB).filter { !it.outgoing }.map { it.seq })
            assertTrue(linkA.online.value && linkB.online.value)

            // 低延迟目标：本机回环下 20 条消息的平均确认时间应 < 100ms（真实 LAN 需真机复测）。
            repeat(20) { index -> linkA.send("延迟样本 " + index) }
            val startedAt = System.nanoTime()
            waitUntil("25 条出站消息全部 ACKED", timeoutMs = 5_000) {
                storeA.messages(convA).count { it.outgoing && it.status == MessageStatus.ACKED } == 25
            }
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
            println("[latency] 20 条本机回环消息全部确认耗时 " + elapsedMs + "ms，平均 " + (elapsedMs / 20) + "ms/条")
            assertTrue("本机回环 20 条应在 2s 内全部确认，实际 " + elapsedMs + "ms", elapsedMs < 2_000)
        } finally {
            linkA.close()
            linkB.close()
            transportA.close()
            transportB.close()
            storeA.close()
            storeB.close()
            scope.cancel()
        }
    }

    private suspend fun waitUntil(what: String, timeoutMs: Long = 10_000, condition: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            kotlinx.coroutines.delay(25)
        }
        throw AssertionError("超时：" + what)
    }
}
