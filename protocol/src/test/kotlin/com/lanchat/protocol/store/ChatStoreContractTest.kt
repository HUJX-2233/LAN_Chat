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

        val page1 = store.messagesBefore(CONV, beforeSeq = 1001, limit = 50)
        assertEquals(50, page1.size)
        assertEquals(1000L, page1.last().seq)

        val page2 = store.messagesBefore(CONV, beforeSeq = page1.first().seq, limit = 50)
        assertEquals(50, page2.size)
        assertEquals("第二页应紧接第一页之前", 950L, page2.last().seq)

        val page1Ids = page1.map { it.msgId }.toSet()
        val overlap = page2.count { it.msgId in page1Ids }
        assertEquals("两页不得重叠", 0, overlap)

        val earliest = store.messagesBefore(CONV, beforeSeq = 51, limit = 100)
        assertEquals(50, earliest.size)
        assertEquals("最早一页不应越界", 1L, earliest.first().seq)
    }

    companion object {
        private const val CONV = "conv-contract"
    }
}
