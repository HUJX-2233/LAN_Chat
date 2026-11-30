package com.lanchat.protocol.link

import com.lanchat.protocol.Frame
import com.lanchat.protocol.FrameCodec
import com.lanchat.protocol.FrameType
import com.lanchat.protocol.model.MessageStatus
import com.lanchat.protocol.store.ChatStore
import com.lanchat.protocol.testing.MemoryChatStore
import com.lanchat.protocol.time.Clock
import com.lanchat.protocol.transport.Datagram
import com.lanchat.protocol.transport.Transport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * B 组：可靠性与去重（test-plan.md §5-B）。
 * 全部跑在虚拟时间上：120 秒退避在测试里是 0 毫秒。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PeerLinkReliabilityTest {

    private class VirtualClock(private val scheduler: TestCoroutineScheduler) : Clock {
        override fun now(): Long = 1_700_000_000_000L + scheduler.currentTime
        override fun elapsed(): Long = scheduler.currentTime
    }

    private class BusTransport(private val scheduler: TestCoroutineScheduler) : Transport {
        override val localPort: Int = 0
        private val flow = MutableSharedFlow<Datagram>(extraBufferCapacity = 1024)
        override val incoming: Flow<Datagram> = flow

        var peer: BusTransport? = null
        var dropRate: Double = 0.0
        private val random = Random(20261129L)

        /** (报文, 发送时刻) */
        val sent = mutableListOf<Pair<Frame, Long>>()

        override suspend fun send(bytes: ByteArray, host: String, port: Int) {
            if (dropRate > 0.0 && random.nextDouble() < dropRate) return
            val frame = FrameCodec.decode(bytes) ?: return
            sent += frame to scheduler.currentTime
            peer?.deliver(bytes)
        }

        fun deliver(bytes: ByteArray) {
            flow.tryEmit(Datagram(bytes, "test-peer", 50001))
        }

        fun inject(frame: Frame) {
            deliver(requireNotNull(FrameCodec.encode(frame)))
        }

        fun sentOf(type: FrameType): List<Pair<Frame, Long>> = sent.filter { it.first.type == type }

        var closed = false

        override fun close() {
            closed = true
        }
    }

    private class Harness(scope: TestScope) {
        val storeA: ChatStore = MemoryChatStore()
        val storeB: ChatStore = MemoryChatStore()
        val transportA = BusTransport(scope.testScheduler)
        val transportB = BusTransport(scope.testScheduler)
        val clock = VirtualClock(scope.testScheduler)

        lateinit var linkA: PeerLink
        lateinit var linkB: PeerLink

        init {
            transportA.peer = transportB
            transportB.peer = transportA
        }

        /** 模拟"对端发来一帧"：投递到 A 的收包流。 */
        fun receiveOnA(frame: Frame) {
            transportA.deliver(requireNotNull(FrameCodec.encode(frame)))
        }

        /** 内存总线没有真实来源地址，关掉来源校验；生产默认开启（见 r210 用例）。 */
        suspend fun start(scope: TestScope, config: PeerLinkConfig = TEST_CONFIG) {
            storeA.openConversation(CONV, "B", "127.0.0.1", 50001)
            storeB.openConversation(CONV, "A", "127.0.0.1", 50001)
            linkA = PeerLink(CONV, DEVICE_A, "A", "127.0.0.1", 50001, storeA, transportA, clock, config, scope.backgroundScope)
            linkB = PeerLink(CONV, DEVICE_B, "B", "127.0.0.1", 50001, storeB, transportB, clock, config, scope.backgroundScope)
            linkA.start()
            linkB.start()
            scope.runCurrent()
        }
    }

    @Test
    fun b01_正常网络20条全部确认且seq连续() = runTest {
        val h = Harness(this)
        h.start(this)
        repeat(20) { h.linkA.send("第 " + (it + 1) + " 条") }
        advanceTimeBy(3_000)
        runCurrent()

        val outgoing = h.storeA.messages(CONV).filter { it.outgoing }
        assertEquals(20, outgoing.size)
        assertTrue("应全部 ACKED: " + outgoing.map { it.status }, outgoing.all { it.status == MessageStatus.ACKED })

        val incoming = h.storeB.messages(CONV).filter { !it.outgoing }
        assertEquals(20, incoming.size)
        assertEquals((1L..20L).toList(), incoming.map { it.seq })
    }

    @Test
    fun b02_30percent丢包下20条零丢失全部确认() = runTest {
        val h = Harness(this)
        h.start(this)
        h.transportA.dropRate = 0.3
        h.transportB.dropRate = 0.3
        repeat(20) { h.linkA.send("丢包场景 " + (it + 1)) }
        advanceTimeBy(180_000)
        runCurrent()

        val outgoing = h.storeA.messages(CONV).filter { it.outgoing }
        assertEquals(20, outgoing.size)
        assertEquals("全部已确认", 20, outgoing.count { it.status == MessageStatus.ACKED })
        assertEquals(20, h.storeB.messages(CONV).count { !it.outgoing })
    }

    @Test
    fun b03_倒序投递时全部落库且seq被正确保存() = runTest {
        val h = Harness(this)
        h.start(this)
        // 只保留 B 端链路，直接向它按倒序注入 DATA
        h.linkA.close()
        repeat(10) { index ->
            val seq = 10 - index
            h.transportB.inject(
                Frame.data(DEVICE_A, "out-of-order-" + seq, seq.toLong(), "倒序第 " + seq + " 条", 1_700_000_000_000L + seq),
            )
        }
        advanceTimeBy(100)
        runCurrent()

        val incoming = h.storeB.messages(CONV)
        assertEquals("乱序到达不得丢任何一条", 10, incoming.size)
        // 注意：显示的先后是「本机收到顺序」（D-024），不再假装按 seq 重排；
        // 但每条消息的 seq 必须原样保存，协议侧的重传与去重都依赖它。
        assertEquals(
            "seq 必须原样保存",
            (1L..10L).toSet(),
            incoming.map { it.seq }.toSet(),
        )
    }

    @Test
    fun b04_重复投递只落库一次且重复包仍回ACK() = runTest {
        val h = Harness(this)
        h.start(this)
        h.linkA.close()
        val frame = Frame.data(DEVICE_A, "dup-1", 1L, "重复包", 1_700_000_000_000L)
        repeat(3) { h.transportB.inject(frame) }
        advanceTimeBy(100)
        runCurrent()

        assertEquals(1, h.storeB.messages(CONV).size)
        val acks = h.transportB.sentOf(FrameType.ACK).filter { it.first.ackMsgId == "dup-1" }
        assertEquals("每个重复包都应回 ACK", 3, acks.size)
    }

    @Test
    fun b05_无响应时按1_2_4_8_16_30秒节奏无限重发() = runTest {
        val h = Harness(this)
        h.start(this)
        h.transportA.peer = null // 对端完全不响应
        h.linkB.close()

        h.linkA.send("没人接")
        runCurrent()

        advanceTimeBy(65_000)
        runCurrent()

        val times = h.transportA.sentOf(FrameType.DATA).map { it.second }
        assertEquals("发送时刻: " + times, listOf(0L, 1_000L, 3_000L, 7_000L, 15_000L, 31_000L, 61_000L), times)

        val message = h.storeA.messages(CONV).single()
        assertEquals(MessageStatus.RETRYING, message.status)
        assertFalse("不设失败终态", message.status.isTerminal)
        assertEquals(7, message.attempts)
    }

    @Test
    fun b06_离线十分钟后收到任意帧立即补发() = runTest {
        val h = Harness(this)
        h.start(this)
        h.transportA.dropRate = 1.0 // A 发出去的全丢，B 还能发 PING 但不影响补发判定
        repeat(3) { h.linkA.send("离线第 " + (it + 1) + " 条") }
        advanceTimeBy(600_000)
        runCurrent()

        val before = h.storeA.messages(CONV)
        assertEquals(3, before.size)
        assertTrue("离线期间应停在待重发", before.all { it.status == MessageStatus.RETRYING })

        h.transportA.dropRate = 0.0
        h.receiveOnA(Frame.hello(DEVICE_B, h.clock.now(), "B"))
        runCurrent()
        advanceTimeBy(3_000)
        runCurrent()

        val after = h.storeA.messages(CONV)
        assertTrue("恢复后应全部确认: " + after.map { it.status }, after.all { it.status == MessageStatus.ACKED })
        assertEquals("对端各收一条且不重复", 3, h.storeB.messages(CONV).count { !it.outgoing })
    }

    @Test
    fun b07_双向同时各发10条互不阻塞() = runTest {
        val h = Harness(this)
        h.start(this)
        repeat(10) {
            h.linkA.send("A-" + it)
            h.linkB.send("B-" + it)
        }
        advanceTimeBy(5_000)
        runCurrent()

        val a = h.storeA.messages(CONV)
        val b = h.storeB.messages(CONV)
        assertEquals(20, a.size)
        assertEquals(20, b.size)
        assertTrue(a.all { it.status == MessageStatus.ACKED })
        assertTrue(b.all { it.status == MessageStatus.ACKED })
        assertEquals((1L..10L).toList(), a.filter { it.outgoing }.map { it.seq })
        assertEquals((1L..10L).toList(), a.filter { !it.outgoing }.map { it.seq })
    }

    @Test
    fun b08_反复上下线五个来回不重复不丢失() = runTest {
        val h = Harness(this)
        h.start(this)
        repeat(5) { round ->
            h.transportA.dropRate = 1.0
            h.linkA.send("第 " + round + " 轮")
            advanceTimeBy(5_000)
            h.transportA.dropRate = 0.0
            h.receiveOnA(Frame.hello(DEVICE_B, h.clock.now(), "B"))
            runCurrent()
            advanceTimeBy(3_000)
            runCurrent()
        }

        val outgoing = h.storeA.messages(CONV).filter { it.outgoing }
        assertEquals(5, outgoing.size)
        assertTrue(outgoing.all { it.status == MessageStatus.ACKED })
        assertEquals(5, h.storeB.messages(CONV).count { !it.outgoing })
    }

    @Test
    fun heartbeat_收到帧转在线_三十秒静默转离线() = runTest {
        val h = Harness(this)
        h.start(this)
        h.receiveOnA(Frame.hello(DEVICE_B, h.clock.now(), "B"))
        runCurrent()
        assertTrue(h.linkA.online.value)

        // 让 B 完全静默（连心跳也不发）；离线判定发生在第 4 个心跳周期（约 40s）
        h.linkB.close()
        advanceTimeBy(41_000)
        runCurrent()
        assertFalse(h.linkA.online.value)
    }

    @Test
    fun c02_杀进程重启后未确认消息自动补发() = runTest {
        val h = Harness(this)
        h.start(this)
        h.transportA.peer = null
        repeat(3) { h.linkA.send("重启前 " + (it + 1)) }
        advanceTimeBy(2_000)
        runCurrent()
        h.linkA.close()

        val store = h.storeA
        val pending = store.pendingOutgoing(CONV)
        assertEquals(3, pending.size)

        // 模拟进程重启：新链路复用同一 store 与 transport
        h.transportA.peer = h.transportB
        val restarted = PeerLink(
            CONV, DEVICE_A, "A", "127.0.0.1", 50001,
            store, h.transportA, h.clock, TEST_CONFIG, backgroundScope,
        )
        restarted.start()
        runCurrent()
        advanceTimeBy(3_000)
        runCurrent()

        assertTrue(store.messages(CONV).all { it.status == MessageStatus.ACKED })
        assertEquals(3, h.storeB.messages(CONV).count { !it.outgoing })
        restarted.close()
    }

    @Test
    fun a05_坏包不会中断链路() = runTest {
        val h = Harness(this)
        h.start(this)
        h.linkA.close()

        h.transportB.deliver(ByteArray(0))
        h.transportB.deliver("not json at all".toByteArray())
        h.transportB.deliver(ByteArray(4000) { it.toByte() })
        h.transportB.inject(Frame.data(DEVICE_A, "after-garbage", 1L, "坏包之后仍然可用", 1_700_000_000_000L))
        advanceTimeBy(100)
        runCurrent()

        assertEquals(1, h.storeB.messages(CONV).size)
        assertEquals("after-garbage", h.storeB.messages(CONV).single().msgId)
    }

    @Test
    fun d06_关闭后心跳与重发全部停止() = runTest {
        val h = Harness(this)
        h.start(this)
        h.transportA.peer = null
        h.linkA.send("关闭前的最后一条")
        advanceTimeBy(3_000)
        runCurrent()
        val sentBeforeClose = h.transportA.sent.size
        assertTrue("关闭前应有过发送", sentBeforeClose > 0)

        h.linkA.close()
        advanceTimeBy(120_000)
        runCurrent()

        assertEquals("关闭后不应再有任何发包（含心跳）", sentBeforeClose, h.transportA.sent.size)
        assertTrue("close 必须关闭 transport", h.transportA.closed)
        assertFalse("关闭后不再在线", h.linkA.online.value)
    }

    @Test
    fun d06b_关闭幂等且之后不允许发送() = runTest {
        val h = Harness(this)
        h.start(this)

        h.linkA.close()
        h.linkA.close()
        h.transportA.close()

        var rejected = false
        try {
            h.linkA.send("关闭后发送")
        } catch (_: IllegalStateException) {
            rejected = true
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue("关闭后 send 必须被拒绝", rejected)
    }

    @Test
    fun start幂等_重复启动不会产生第二套心跳() = runTest {
        val h = Harness(this)
        h.start(this)
        h.linkA.start()
        h.linkA.start()
        advanceTimeBy(10_500)
        runCurrent()

        // 一个心跳周期内应只有 1 个 PING；重复 start 不生效。
        assertEquals(1, h.transportA.sentOf(FrameType.PING).size)
    }

    companion object {
        private const val CONV = "conv-test"
        private const val DEVICE_A = "device-a"
        private const val DEVICE_B = "device-b"

        /** 内存总线没有真实来源地址，关掉来源校验；生产默认开启（见 r210 用例）。 */
        private val TEST_CONFIG = PeerLinkConfig(verifySource = false)
    }
}
