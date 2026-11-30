package com.lanchat.protocol.store

import com.lanchat.protocol.model.MessageStatus
import com.lanchat.protocol.testing.MemoryChatStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ChatStore 合同用例（review 64a13ce R-003 要求的最小集）：
 * 重复 msgId、撞号仍入库、终态不可回退、并发取号不重号、排序、pendingOutgoing 过滤。
 * Room 实现需跑同一组断言（当前由模拟器真实链路抽验，见 implementation-log）。
 */
class ChatStoreContractTest {

    private suspend fun store(): MemoryChatStore = MemoryChatStore().apply {
        openConversation(CONV, "A", "127.0.0.1", 50001)
    }

    @Test(timeout = 10_000)
    fun 重复msgId只落一条() = runBlocking {
        val store = store()
        assertTrue(store.saveIncomingIfAbsent("m-1", CONV, 1, "只应出现一次", 1_000, 1_000))
        assertFalse(store.saveIncomingIfAbsent("m-1", CONV, 1, "只应出现一次", 1_000, 2_000))
        assertEquals(1, store.messages(CONV).size)
    }

    @Test(timeout = 10_000)
    fun 撞号但msgId不同仍然入库() = runBlocking {
        val store = store()
        assertTrue(store.saveIncomingIfAbsent("m-old", CONV, 1, "重装前", 1_000, 1_000))
        assertTrue(store.saveIncomingIfAbsent("m-new", CONV, 1, "重装后", 2_000, 2_000))
        assertEquals(2, store.messages(CONV).size)
    }

    @Test(timeout = 10_000)
    fun ACKED终态不可回退() = runBlocking {
        val store = store()
        store.saveIncomingIfAbsent("m-in", CONV, 1, "入站即终态", 1_000, 1_000)
        store.updateStatus("m-in", MessageStatus.SENT, 0)
        assertEquals(MessageStatus.ACKED, store.messages(CONV).single().status)
    }

    @Test(timeout = 10_000)
    fun 并发取号不重号() = runBlocking {
        val store = store()
        val seqs = (1..20).map {
            async(Dispatchers.Default) { store.nextSeq(CONV) }
        }.awaitAll()
        assertEquals(20, seqs.distinct().size)
        assertEquals((1L..20L).toSet(), seqs.toSet())
    }

    @Test(timeout = 10_000)
    fun 乱序写入后按seq时间戳msgId升序返回() = runBlocking {
        val store = store()
        store.saveIncomingIfAbsent("m-3", CONV, 3, "三", 3_000, 3_000)
        store.saveIncomingIfAbsent("m-1b", CONV, 1, "一（后到）", 2_000, 2_000)
        store.saveIncomingIfAbsent("m-1a", CONV, 1, "一（先到）", 1_000, 1_000)
        store.saveIncomingIfAbsent("m-2", CONV, 2, "二", 2_500, 2_500)

        val ordered = store.messages(CONV).map { it.msgId }
        assertEquals(listOf("m-1a", "m-1b", "m-2", "m-3"), ordered)
    }

    @Test(timeout = 10_000)
    fun 取号与落库同一事务返回连续序号() = runBlocking {
        val store = store()
        val first = store.appendOutgoing("m-a", CONV, "第一条", 1_000)
        val second = store.appendOutgoing("m-b", CONV, "第二条", 2_000)
        assertEquals(1L, first.seq)
        assertEquals(2L, second.seq)
        assertEquals(2, store.pendingOutgoing(CONV).size)
    }

    @Test(timeout = 10_000)
    fun pendingOutgoing只返回未确认出站消息() = runBlocking {
        val store = store()
        val seq1 = store.nextSeq(CONV)
        store.saveOutgoing("out-1", CONV, seq1, "还没确认", 1_000)
        val seq2 = store.nextSeq(CONV)
        store.saveOutgoing("out-2", CONV, seq2, "已确认", 2_000)
        store.updateStatus("out-2", MessageStatus.ACKED, 1)

        val pending = store.pendingOutgoing(CONV)
        assertEquals(listOf("out-1"), pending.map { it.msgId })
        assertNotEquals(seq1, seq2)
    }

    @Test(timeout = 20_000)
    fun 最近N条只返回尾部且保持升序() = runBlocking {
        val store = store()
        repeat(1000) { index ->
            val seq = index + 1L
            store.saveIncomingIfAbsent("m-" + seq, CONV, seq, "第 " + seq + " 条", seq, seq)
        }

        val recent = store.observeRecentMessages(CONV, 50).first()
        assertEquals("只应加载最近 50 条", 50, recent.size)
        assertEquals("必须是最新的尾部", 951L, recent.first().seq)
        assertEquals(1000L, recent.last().seq)
        assertEquals("升序返回", (951L..1000L).toList(), recent.map { it.seq })
    }

    @Test(timeout = 20_000)
    fun 上翻加载更早历史不重不漏() = runBlocking {
        val store = store()
        repeat(1000) { index ->
            val seq = index + 1L
            store.saveIncomingIfAbsent("m-" + seq, CONV, seq, "第 " + seq + " 条", seq, seq)
        }

        // 游标是复合键 (seq, tsSent, msgId)；用远超最大值的占位游标表示"从尾部开始"。
        val page1 = store.messagesBefore(CONV, 99_999, 99_999, "\uFFFF", 50)
        assertEquals(50, page1.size)
        assertEquals(1000L, page1.last().seq)

        val c1 = page1.first()
        val page2 = store.messagesBefore(CONV, c1.seq, c1.tsSent, c1.msgId, 50)
        assertEquals(50, page2.size)
        assertEquals("第二页应紧接第一页之前", 950L, page2.last().seq)

        val page1Ids = page1.map { it.msgId }.toSet()
        val overlap = page2.count { it.msgId in page1Ids }
        assertEquals("两页不得重叠", 0, overlap)

        // 取 seq 1..100 之前的 100 条，实际只有 50 条（1..50）。
        val earliest = store.messagesBefore(CONV, 51, 0, "", 100)
        assertEquals(50, earliest.size)
        assertEquals("最早一页不应越界", 1L, earliest.first().seq)
    }

    @Test(timeout = 10_000)
    fun 最后一条消息取排序最大的而非最晚写入() = runBlocking {
        val store = store()
        // 乱序写入：最后写入的是 seq 最小的那条，但"最后一条"应按 seq 取。
        store.saveIncomingIfAbsent("m-3", CONV, 3, "第三条", 3_000, 3_000)
        store.saveIncomingIfAbsent("m-1", CONV, 1, "第一条", 1_000, 1_000)
        store.saveIncomingIfAbsent("m-2", CONV, 2, "第二条", 2_000, 2_000)

        assertEquals("m-3", store.observeLastMessage(CONV).first()?.msgId)
    }

    @Test(timeout = 10_000)
    fun 同seq下按时间戳与msgId定序取最后一条() = runBlocking {
        val store = store()
        store.saveIncomingIfAbsent("m-1a", CONV, 1, "早", 1_000, 1_000)
        store.saveIncomingIfAbsent("m-1b", CONV, 1, "晚", 2_000, 2_000)
        store.saveIncomingIfAbsent("m-1c", CONV, 1, "同刻但 msgId 最大", 2_000, 2_000)

        // (seq, tsSent, msgId) 升序的最后一条 = msgId 字典序最大的 m-1c
        assertEquals("m-1c", store.observeLastMessage(CONV).first()?.msgId)
    }

    @Test(timeout = 10_000)
    fun 空会话的最后一条消息为空() = runBlocking {
        assertEquals(null, store().observeLastMessage(CONV).first())
    }

    @Test(timeout = 30_000)
    fun 双向对话上翻到底不丢任何一条() = runBlocking {
        val store = store()
        // 真实形态：出站与入站各自从 1 开始编号，同一 seq 在表里有两行（R-501 的触发条件）。
        repeat(40) { index ->
            val seq = index + 1L
            store.appendOutgoing("out-$seq", CONV, "我方第 $seq 条", 1_000 + seq)
            store.saveIncomingIfAbsent("in-$seq", CONV, seq, "对方第 $seq 条", 2_000 + seq, 2_000 + seq)
        }
        // 对端多一条，总行数 81（奇数，切点必然落在某个撞号组中间）。
        store.saveIncomingIfAbsent("in-41", CONV, 41, "对方第 41 条", 3_000, 3_000)

        val all = store.messages(CONV)
        assertEquals("总行数", 81, all.size)

        // 从尾部开始反复上翻，直到取空。
        val collected = mutableListOf<com.lanchat.protocol.model.ChatMessage>()
        var page = store.observeRecentMessages(CONV, 50).first()
        collected += page
        var guard = 0
        while (page.isNotEmpty() && guard++ < 20) {
            val cursor = page.first()
            page = store.messagesBefore(CONV, cursor.seq, cursor.tsSent, cursor.msgId, 50)
            collected += page
        }

        val collectedIds = collected.map { it.msgId }.toSet()
        val allIds = all.map { it.msgId }.toSet()
        assertEquals("上翻必须取到全部消息，不得因撞号跳过", allIds, collectedIds)
        assertEquals("不得重复取到同一条", collected.size, collectedIds.size)
    }

    @Test(timeout = 10_000)
    fun 重复msgId调用appendOutgoing立即失败() = runBlocking {
        val store = store()
        store.appendOutgoing("dup-1", CONV, "第一次", 1_000)
        val error = runCatching { store.appendOutgoing("dup-1", CONV, "第二次", 2_000) }.exceptionOrNull()
        assertTrue("重复 msgId 必须显式失败而非静默返回旧消息: " + error, error is IllegalStateException)
        assertEquals("失败的调用不得改变库内容", 1, store.messages(CONV).size)
        assertEquals("第一条正文保持不变", "第一次", store.messages(CONV).single().body)
    }

    companion object {
        private const val CONV = "conv-contract"
    }
}
