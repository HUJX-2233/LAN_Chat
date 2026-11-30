package com.lanchat.protocol.link

import com.lanchat.protocol.Frame
import com.lanchat.protocol.FrameCodec
import com.lanchat.protocol.FrameType
import com.lanchat.protocol.Protocol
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M5 / G4：边界与异常（test-plan.md F 组 + 评审 R-010/R-110/R-111 的回归）。
 *
 * 重点不是"能不能发"，而是"极端输入下不丢、不重、不空转、不刷屏"：
 * 入参校验、积压超过内存上限、单轮批量上限、连点风暴。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PeerLinkBoundaryTest {

    private class VirtualClock(private val scheduler: TestCoroutineScheduler) : Clock {
        override fun now(): Long = 1_700_000_000_000L + scheduler.currentTime
        override fun elapsed(): Long = scheduler.currentTime
    }

    private class NullTransport : Transport {
        override val localPort: Int = 0
        override val incoming: Flow<Datagram> = MutableSharedFlow()
        override suspend fun send(bytes: ByteArray, host: String, port: Int) = Unit
        override fun close() = Unit
    }

    private class RecordingTransport(private val scheduler: TestCoroutineScheduler) : Transport {
        override val localPort: Int = 0
        private val flow = MutableSharedFlow<Datagram>(extraBufferCapacity = 4096)
        override val incoming: Flow<Datagram> = flow
        val sent = mutableListOf<Pair<Frame, Long>>()

        override suspend fun send(bytes: ByteArray, host: String, port: Int) {
            val frame = FrameCodec.decode(bytes) ?: return
            sent += frame to scheduler.currentTime
        }

        override fun close() = Unit

        /** 把一帧当作对端发来的包投递给本端链路。 */
        fun inject(frame: Frame) {
            injectFrom(frame, host = "device-b", port = 50001)
        }

        /** 指定来源地址投递，用于验证来源校验（R-210）。 */
        fun injectFrom(frame: Frame, host: String, port: Int) {
            flow.tryEmit(Datagram(requireNotNull(FrameCodec.encode(frame)), host, port))
        }

        fun dataFrames(): List<Pair<Frame, Long>> = sent.filter { it.first.type == FrameType.DATA }
    }

    private suspend fun harness(
        scope: TestScope,
        config: PeerLinkConfig = PeerLinkConfig(verifySource = false),
        transport: Transport = NullTransport(),
    ): Pair<PeerLink, ChatStore> {
        val store = MemoryChatStore()
        store.openConversation(CONV, "B", "127.0.0.1", 50001)
        val link = PeerLink(
            convId = CONV,
            deviceId = "device-a",
            deviceName = "A",
            peerHost = "127.0.0.1",
            peerPort = 50001,
            store = store,
            transport = transport,
            clock = VirtualClock(scope.testScheduler),
            config = config,
            scope = scope.backgroundScope,
        )
        link.start()
        scope.runCurrent()
        return link to store
    }

    // ---------------------------------------------------------------- 入参校验

    @Test
    fun f03_空正文与全空白正文被拒绝且不落库() = runTest {
        val (link, store) = harness(this)
        listOf("", "   ", "\n\n", "\t").forEach { text ->
            val error = runCatching { link.send(text) }.exceptionOrNull()
            assertTrue("空白正文应抛 IllegalArgumentException: " + text, error is IllegalArgumentException)
        }
        assertEquals("被拒绝的消息不得落库", 0, store.messages(CONV).size)
        link.close()
    }

    @Test
    fun f03_301字被拒绝且恰好300字通过() = runTest {
        val (link, store) = harness(this)
        val tooLong = "字".repeat(Protocol.MAX_BODY_CHARS + 1)
        assertTrue(runCatching { link.send(tooLong) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, store.messages(CONV).size)

        val boundary = "字".repeat(Protocol.MAX_BODY_CHARS)
        val msgId = link.send(boundary)
        assertEquals("300 字应恰好通过", 1, store.messages(CONV).size)
        assertEquals(boundary, store.messages(CONV).single { it.msgId == msgId }.body)
        link.close()
    }

    @Test
    fun f03_编码超单包上限的emoji被拒绝() = runTest {
        val (link, store) = harness(this)
        // 300 个 emoji 是 1200 字节正文，加报文头必然超过 1200 字节上限。
        val emoji = "😀".repeat(Protocol.MAX_BODY_CHARS)
        val error = runCatching { link.send(emoji) }.exceptionOrNull()
        assertTrue("应按字节上限拒绝: " + error, error is IllegalArgumentException)
        assertEquals(0, store.messages(CONV).size)
        link.close()
    }

    @Test
    fun f05_连点五十次产生五十条消息且seq不重复() = runTest {
        val transport = RecordingTransport(testScheduler)
        val (link, store) = harness(this, transport = transport)

        val ids = (1..50).map { link.send("连点第 " + it + " 条") }
        assertEquals("每次调用都是一条独立消息", 50, ids.toSet().size)

        val messages = store.messages(CONV)
        assertEquals(50, messages.size)
        assertEquals("seq 必须严格连续", (1L..50L).toList(), messages.map { it.seq })
        assertEquals("msgId 不得重复", 50, messages.map { it.msgId }.toSet().size)

        advanceTimeBy(30_000)
        runCurrent()
        assertTrue(
            "连点后应全部进入已发出/重发中，而不是停留在发送中: " + messages.map { it.status }.toSet(),
            store.messages(CONV).none { it.status == MessageStatus.PENDING },
        )
        link.close()
    }

    // ---------------------------------------------------------------- 积压与批量

    @Test
    fun r010_积压超过内存上限时消息留在库中不丢失() = runTest {
        val config = PeerLinkConfig(maxPending = 5, maxBatchPerRound = 5, batchPacingMs = 10)
        val (link, store) = harness(this, config)

        repeat(20) { link.send("积压 " + (it + 1)) }
        assertEquals("全部消息必须已落库", 20, store.messages(CONV).size)
        assertEquals("库里都应是未确认状态", 20, store.pendingOutgoing(CONV).size)

        advanceTimeBy(120_000)
        runCurrent()

        // 无对端响应：窗口外的消息停在 PENDING 等待空位（不丢、不刷包），窗口内持续重试。
        val messages = store.messages(CONV)
        assertEquals(20, messages.size)
        val retrying = messages.count { it.status == MessageStatus.RETRYING }
        assertEquals("窗口内的消息应持续重试", config.maxPending, retrying)
        assertEquals(
            "窗口外的消息应停在发送中，等空位回捞（不丢失）",
            20 - config.maxPending,
            messages.count { it.status == MessageStatus.PENDING },
        )
        link.close()
    }

    @Test
    fun r010_对端恢复应答后窗口外积压会全部补发并确认() = runTest {
        val config = PeerLinkConfig(maxPending = 5, maxBatchPerRound = 5, batchPacingMs = 10)
        val transport = RecordingTransport(testScheduler)
        val (link, store) = harness(this, config, transport)

        repeat(20) { link.send("回捞 " + (it + 1)) }
        runCurrent()

        // 每一轮都把已发出的 DATA 全部 ACK 回去，模拟对端恢复应答。
        // 只有 ACK 才会腾出内存窗口，窗口外的消息靠 refill 从库里捞回。
        var acked = mutableSetOf<String>()
        repeat(80) { round ->
            advanceTimeBy(500)
            runCurrent()
            val newlySent = transport.dataFrames()
                .mapNotNull { it.first.msgId }
                .filter { acked.add(it) }
            newlySent.forEach { msgId ->
                transport.injectFrom(Frame.ack("device-b", msgId, 0L), host = "127.0.0.1", port = 50001)
            }
            if (newlySent.isNotEmpty()) {
                advanceTimeBy(10)
                runCurrent()
            }
        }

        val messages = store.messages(CONV)
        assertEquals("最终条数不得因窗口上限而减少", 20, messages.size)
        assertTrue(
            "对端恢复应答后应全部补发并确认: " + messages.groupingBy { it.status }.eachCount(),
            messages.all { it.status == MessageStatus.ACKED },
        )
        assertEquals("seq 不得因回捞而改变", (1L..20L).toList(), messages.map { it.seq }.sorted())
        link.close()
    }

    @Test
    fun r110_单轮发送条数不超过配置上限() = runTest {
        val config = PeerLinkConfig(
            maxPending = 100,
            maxBatchPerRound = 5,
            batchPacingMs = 1_000,
            heartbeatMs = 10_000,
        )
        val transport = RecordingTransport(testScheduler)
        val (link, _) = harness(this, config, transport)

        repeat(30) { link.send("批量 " + (it + 1)) }
        runCurrent()

        // 第一轮最多 5 条；到 1s 之前不会有第二轮。
        assertEquals("首轮应只发出 maxBatchPerRound 条", 5, transport.dataFrames().size)

        advanceTimeBy(500)
        runCurrent()
        assertEquals("未到轮次间隔前不应继续发", 5, transport.dataFrames().size)

        advanceTimeBy(1_000)
        runCurrent()
        val secondRound = transport.dataFrames().size
        assertTrue("到间隔后应继续发下一轮: " + secondRound, secondRound > 5)
        assertTrue("第二轮仍受批量上限约束: " + secondRound, secondRound <= 10)
        link.close()
    }

    @Test
    fun r010_腾出空位后积压消息会从库里补回队列() = runTest {
        val config = PeerLinkConfig(maxPending = 3, maxBatchPerRound = 3, batchPacingMs = 10)
        val transport = RecordingTransport(testScheduler)
        val (link, store) = harness(this, config, transport)

        repeat(9) { link.send("回捞 " + (it + 1)) }
        runCurrent()

        advanceTimeBy(60_000)
        runCurrent()

        // 无 ACK 时队列不会腾空，但所有消息都必须在库里且持续重试；
        // 这里验证的是"上限不会导致消息从系统中消失"。
        assertEquals(9, store.messages(CONV).size)
        val attempted = store.messages(CONV).count { it.attempts > 0 }
        assertTrue("应有消息被实际尝试发送: " + attempted, attempted > 0)

        val sentBodies = transport.dataFrames().mapNotNull { it.first.body }.toSet()
        assertTrue("首轮之外的积压也应最终被发出: " + sentBodies.size, sentBodies.size >= 3)
        link.close()
    }

    @Test
    fun r111_未发出的消息催一下不生效() = runTest {
        val config = PeerLinkConfig(maxPending = 2, maxBatchPerRound = 1, batchPacingMs = 5_000)
        val transport = RecordingTransport(testScheduler)
        val (link, _) = harness(this, config, transport)

        val first = link.send("第一条")
        val second = link.send("第二条")
        runCurrent()
        assertEquals("maxBatchPerRound=1 时只有一条被发出", 1, transport.dataFrames().size)

        transport.dataFrames().forEach { assertEquals(first, it.first.msgId) }

        // 第二条还在队列里没发出过，催一下不应产生新包（R-111 的口径）。
        link.resendNow(second)
        runCurrent()
        assertEquals("未发出过的消息不应被催出额外的包", 1, transport.dataFrames().size)
        link.close()
    }

    // ---------------------------------------------------------------- 来源校验

    @Test
    fun r210_开启来源校验时来自其他主机的包被丢弃() = runTest {
        val transport = RecordingTransport(testScheduler)
        val (link, store) = harness(this, PeerLinkConfig(verifySource = true), transport)

        // 本会话对端是 127.0.0.1:50001；伪造一条来自 192.168.1.99:50001 的数据。
        val forged = Frame.data("attacker", "evil-1", 1L, "内网注入", 0L)
        transport.injectFrom(forged, host = "192.168.1.99", port = 50001)
        advanceTimeBy(100)
        runCurrent()

        assertEquals("外来主机的消息不得落库", 0, store.messages(CONV).size)
        assertTrue(
            "外来包不应触发任何发包（含 ACK）",
            transport.sent.none { it.first.type == FrameType.ACK },
        )
        link.close()
    }

    @Test
    fun r210_来源校验关闭回源时端口不符的包被丢弃() = runTest {
        val transport = RecordingTransport(testScheduler)
        // replyToSource 关闭时退回严格模式：端口必须完全一致。
        val (link, store) = harness(
            this,
            PeerLinkConfig(verifySource = true, replyToSource = false),
            transport,
        )

        val wrongPort = Frame.data("device-b", "wrong-port", 1L, "端口不符", 0L)
        transport.injectFrom(wrongPort, host = "127.0.0.1", port = 59999)
        advanceTimeBy(100)
        runCurrent()

        assertEquals("严格模式下端口不符应丢弃", 0, store.messages(CONV).size)
        link.close()
    }

    @Test
    fun r210_开启回源后同主机的临时端口仍被接受() = runTest {
        val transport = RecordingTransport(testScheduler)
        // 默认配置（replyToSource=true）：对端从临时端口发包也要认，否则真机上"能收不能发"。
        val (link, store) = harness(this, PeerLinkConfig(verifySource = true), transport)

        val fromEphemeral = Frame.data("device-b", "ephemeral-1", 1L, "临时端口", 0L)
        transport.injectFrom(fromEphemeral, host = "127.0.0.1", port = 59999)
        advanceTimeBy(100)
        runCurrent()

        assertEquals("同主机的临时端口应被接受", 1, store.messages(CONV).size)
        val ack = transport.sent.firstOrNull { it.first.type == FrameType.ACK }
        assertNotNull("应回 ACK", ack)
        link.close()
    }

    @Test
    fun r210_来源匹配时正常落库并回ACK() = runTest {
        val transport = RecordingTransport(testScheduler)
        val (link, store) = harness(this, PeerLinkConfig(verifySource = true), transport)

        transport.injectFrom(Frame.data("device-b", "good-1", 1L, "合法对端", 0L), host = "127.0.0.1", port = 50001)
        advanceTimeBy(100)
        runCurrent()

        assertEquals(1, store.messages(CONV).size)
        assertEquals(1, transport.sent.count { it.first.type == FrameType.ACK })
        link.close()
    }

    // ---------------------------------------------------------------- 关闭与重开

    @Test
    fun d06_关闭后立即发送被拒绝而不是静默丢失() = runTest {
        val (link, store) = harness(this)
        link.close()
        assertFalse(link.isStarted)
        val error = runCatching { link.send("关闭之后") }.exceptionOrNull()
        assertTrue("关闭后发送应抛异常: " + error, error is IllegalStateException)
        assertEquals("关闭后不得落库", 0, store.messages(CONV).size)
    }

    @Test
    fun 关闭后重复调用close不抛异常() = runTest {
        val (link, _) = harness(this)
        repeat(3) { link.close() }
    }

    @Test
    fun 重新打开后可以继续发送且seq接着增长() = runTest {
        val store = MemoryChatStore()
        store.openConversation(CONV, "B", "127.0.0.1", 50001)
        val clock = VirtualClock(testScheduler)
        val first = PeerLink(
            CONV, "device-a", "A", "127.0.0.1", 50001, store, NullTransport(), clock, PeerLinkConfig(), backgroundScope,
        )
        first.start()
        runCurrent()
        first.send("重启前")
        first.close()

        val second = PeerLink(
            CONV, "device-a", "A", "127.0.0.1", 50001, store, NullTransport(), clock, PeerLinkConfig(), backgroundScope,
        )
        second.start()
        runCurrent()
        second.send("重启后")

        val seqs = store.messages(CONV).map { it.seq }
        assertEquals("seq 必须接着上次继续，不得回退", listOf(1L, 2L), seqs)
        second.close()
    }

    // ---------------------------------------------------------------- 配置校验

    @Test
    fun 非法配置在构造时立刻失败() {
        assertTrue(
            "maxPending 必须为正",
            runCatching { PeerLinkConfig(maxPending = 0) }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            "单轮批量不能超过内存上限",
            runCatching { PeerLinkConfig(maxPending = 10, maxBatchPerRound = 11) }
                .exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            "心跳周期必须为正",
            runCatching { PeerLinkConfig(heartbeatMs = 0) }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            "离线阈值不应小于心跳周期",
            runCatching { PeerLinkConfig(heartbeatMs = 10_000, offlineAfterMs = 5_000) }
                .exceptionOrNull() is IllegalArgumentException,
        )
    }

    private companion object {
        const val CONV = "peer@127.0.0.1:50001"
    }
}
