package com.lanchat.protocol.store

import com.lanchat.protocol.model.ChatMessage
import com.lanchat.protocol.model.MessageStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ChatStore 合同用例：**一份断言，两个实现**。
 *
 * - JVM：`MemoryChatStore`（`protocol/src/test`）
 * - Android：`RoomChatStore`（`app/src/androidTest`，真实 SQLite）
 *
 * 为什么必须两边都跑：`MemoryChatStore` 是测试替身，它的语义由人写；
 * 线上跑的是 Room。只测替身等于只验证了"我以为的语义"，
 * SQL 排序、事务边界、主键冲突的真实行为一条都没覆盖（test-report 限制 3）。
 *
 * 放在独立模块 `:protocol-test` 而不是 `:protocol` 的 main 源集：
 * 后者会把 JUnit 带进发布产物；放 test 源集又无法被 androidTest 复用。
 */
abstract class ChatStoreContract {

    /** 每个用例拿一个干净的实现实例。Room 侧请用内存库（`inMemoryDatabaseBuilder`）。 */
    protected abstract fun newStore(): ChatStore

    private var opened: ChatStore? = null

    /** 建库并准备一个已存在的会话；绝大多数用例都从这个状态开始。 */
    protected fun store(): ChatStore = newStore()
        .also { opened = it }
        .also { runBlocking { it.openConversation(CONV, "A", "127.0.0.1", 50001) } }

    @After
    fun closeStore() {
        opened?.let { runBlocking { it.close() } }
        opened = null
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
    fun 乱序到达时按本机落库顺序返回而非按seq重排() = runBlocking {
        val store = store()
        // 网络乱序是常态：先到的可能是 seq=3 的那条。
        // 显示顺序必须反映"我实际收到的先后"，不能被 seq 重排回看似有序的假象（D-024）。
        store.saveIncomingIfAbsent("m-3", CONV, 3, "三", 3_000, 3_000)
        store.saveIncomingIfAbsent("m-1b", CONV, 1, "一（后到）", 2_000, 2_000)
        store.saveIncomingIfAbsent("m-1a", CONV, 1, "一（先到）", 1_000, 1_000)
        store.saveIncomingIfAbsent("m-2", CONV, 2, "二", 2_500, 2_500)

        val ordered = store.messages(CONV).map { it.msgId }
        assertEquals("按落库先后：m-3 → m-1b → m-1a → m-2", listOf("m-3", "m-1b", "m-1a", "m-2"), ordered)
        assertEquals("localOrder 必须连续递增", listOf(1L, 2L, 3L, 4L), store.messages(CONV).map { it.localOrder })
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

    @Test(timeout = 60_000)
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

    @Test(timeout = 60_000)
    fun 上翻加载更早历史不重不漏() = runBlocking {
        val store = store()
        repeat(1000) { index ->
            val seq = index + 1L
            store.saveIncomingIfAbsent("m-" + seq, CONV, seq, "第 " + seq + " 条", seq, seq)
        }

        // 游标是 (localOrder, msgId)；用远超最大值的占位游标表示"从尾部开始"。
        val page1 = store.messagesBefore(CONV, 99_999, "\uFFFF", 50)
        assertEquals(50, page1.size)
        assertEquals(1000L, page1.last().seq)

        val c1 = page1.first()
        val page2 = store.messagesBefore(CONV, c1.localOrder, c1.msgId, 50)
        assertEquals(50, page2.size)
        assertEquals("第二页应紧接第一页之前", 950L, page2.last().seq)

        val page1Ids = page1.map { it.msgId }.toSet()
        val overlap = page2.count { it.msgId in page1Ids }
        assertEquals("两页不得重叠", 0, overlap)

        // 取 seq 1..100 之前的 100 条，实际只有 50 条（1..50）。
        val earliest = store.messagesBefore(CONV, 51, "", 100)
        assertEquals(50, earliest.size)
        assertEquals("最早一页不应越界", 1L, earliest.first().seq)
    }

    @Test(timeout = 10_000)
    fun 最后一条消息取本机落库最晚的那条() = runBlocking {
        val store = store()
        // "最后一条"= 我最后收到的，而不是 seq 最大的。会话列表预览必须与聊天页末尾一致（D-024）。
        store.saveIncomingIfAbsent("m-3", CONV, 3, "第三条", 3_000, 3_000)
        store.saveIncomingIfAbsent("m-1", CONV, 1, "第一条", 1_000, 1_000)
        store.saveIncomingIfAbsent("m-2", CONV, 2, "第二条", 2_000, 2_000)

        assertEquals("最后落库的是 m-2", "m-2", store.observeLastMessage(CONV).first()?.msgId)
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

    @Test(timeout = 60_000)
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
        val collected = mutableListOf<ChatMessage>()
        var page = store.observeRecentMessages(CONV, 50).first()
        collected += page
        var guard = 0
        while (page.isNotEmpty() && guard++ < 20) {
            val cursor = page.first()
            page = store.messagesBefore(CONV, cursor.localOrder, cursor.msgId, 50)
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

    @Test(timeout = 20_000)
    fun 双向交替落库时显示顺序等于真实到达顺序() = runBlocking {
        val store = store()
        // 真实场景：我发一条、对方回一条，双方 seq 各自从 1 开始。
        // 旧实现按 seq 排序会变成 out1,in1,out2,in2… 但其实序是 in1,out1,in2,out2…
        // 更狠的是对方连发两条：in1(seq=1), in2(seq=2), out1(seq=1)
        // 旧排序 -> out1(seq1), in1(seq1), in2(seq2)  ← 明显错位
        store.saveIncomingIfAbsent("in-1", CONV, 1, "对方第 1 条", 1_000, 1_000)
        store.saveIncomingIfAbsent("in-2", CONV, 2, "对方第 2 条", 2_000, 2_000)
        store.appendOutgoing("out-1", CONV, "我方第 1 条", 3_000)

        val ordered = store.messages(CONV).map { it.msgId }
        assertEquals("显示顺序必须是真实到达顺序", listOf("in-1", "in-2", "out-1"), ordered)
    }

    @Test(timeout = 20_000)
    fun 双方seq完全相同时仍按到达顺序排列() = runBlocking {
        val store = store()
        // 最极端：双方 seq 完全重合，且时间戳也相同（时钟同步的极端情况）。
        // 任何基于 (seq, tsSent) 的排序都会退化成随机，只有 localOrder 能保序。
        store.appendOutgoing("out-1", CONV, "我方", 5_000)
        store.saveIncomingIfAbsent("in-1", CONV, 1, "对方", 5_000, 5_000)
        store.appendOutgoing("out-2", CONV, "我方 2", 5_000)
        store.saveIncomingIfAbsent("in-2", CONV, 2, "对方 2", 5_000, 5_000)

        assertEquals(
            listOf("out-1", "in-1", "out-2", "in-2"),
            store.messages(CONV).map { it.msgId },
        )
    }

    @Test(timeout = 20_000)
    fun localOrder会话内单调且不重复() = runBlocking {
        val store = store()
        repeat(30) { index ->
            if (index % 2 == 0) {
                store.saveIncomingIfAbsent("in-$index", CONV, (index / 2 + 1).toLong(), "对方 $index", index.toLong(), index.toLong())
            } else {
                store.appendOutgoing("out-$index", CONV, "我方 $index", index.toLong())
            }
        }
        val orders = store.messages(CONV).map { it.localOrder }
        assertEquals("条数", 30, orders.size)
        assertEquals("localOrder 必须连续且单调", (1L..30L).toList(), orders)
        assertEquals("不得重复", 30, orders.toSet().size)
    }

    // ------------------------------------------------------------ 会话改名（D-028）

    @Test(timeout = 10_000)
    fun 改名后显示名用别名() = runBlocking {
        val store = store()
        store.renameConversation(CONV, "老王的手机")
        assertEquals("老王的手机", store.conversation(CONV)?.displayName)
    }

    @Test(timeout = 10_000)
    fun 改名不会被对端HELLO覆盖() = runBlocking {
        val store = store()
        store.renameConversation(CONV, "老王的手机")
        // 对端重连后重新发 HELLO，peerName 被刷新——这是必然发生的。
        store.openConversation(CONV, "新对端名", "127.0.0.1", 50001)

        val conv = store.conversation(CONV)!!
        assertEquals("用户别名必须优先", "老王的手机", conv.displayName)
        assertEquals("对端自报名照常更新，只是不覆盖别名", "新对端名", conv.peerName)
    }

    @Test(timeout = 10_000)
    fun 清除别名后恢复显示对端名字() = runBlocking {
        val store = store()
        store.openConversation(CONV, "对端设备", "127.0.0.1", 50001)
        store.renameConversation(CONV, "临时改名")
        assertEquals("临时改名", store.conversation(CONV)?.displayName)

        store.renameConversation(CONV, null)
        assertEquals("对端设备", store.conversation(CONV)?.displayName)

        // 空串与空白等价于清除，避免库里出现 " " 这种既非别名也非空的值。
        store.renameConversation(CONV, "再改一次")
        store.renameConversation(CONV, "   ")
        assertEquals("对端设备", store.conversation(CONV)?.displayName)
    }

    @Test(timeout = 10_000)
    fun 对端名与IP相同时显示IP而不是重复() = runBlocking {
        val store = store()
        // openConversation 里 peerName 可能就是 IP（对端没发名字时的兜底）。
        store.openConversation(CONV, "192.168.1.45", "192.168.1.45", 50001)
        assertEquals("192.168.1.45", store.conversation(CONV)?.displayName)
    }

    // ------------------------------------------------------------ 会话删除（D-034）

    @Test(timeout = 10_000)
    fun 删除会话时连带删除全部消息() = runBlocking {
        val store = store()
        store.saveIncomingIfAbsent("m-1", CONV, 1, "对方说的", 1_000, 1_000)
        store.appendOutgoing("m-2", CONV, "我回的", 2_000)
        assertEquals(2, store.messages(CONV).size)

        store.deleteConversation(CONV)

        assertEquals("会话行必须消失", null, store.conversation(CONV))
        assertEquals("消息必须随会话级联删除", 0, store.messages(CONV).size)
        assertTrue("会话列表里不能再出现", store.observeConversations().first().isEmpty())
        assertEquals("待发队列也必须为空", 0, store.pendingOutgoing(CONV).size)
    }

    @Test(timeout = 10_000)
    fun 删除会话不影响其他会话() = runBlocking {
        val store = store()
        store.openConversation(OTHER, "B", "127.0.0.2", 50002)
        store.saveIncomingIfAbsent("m-keep", OTHER, 1, "留下的", 1_000, 1_000)
        store.saveIncomingIfAbsent("m-drop", CONV, 1, "删掉的", 1_000, 1_000)

        store.deleteConversation(CONV)

        assertEquals("另一个会话必须还在", "B", store.conversation(OTHER)?.peerName)
        assertEquals("另一个会话的消息不能被连带删除", listOf("m-keep"), store.messages(OTHER).map { it.msgId })
    }

    @Test(timeout = 10_000)
    fun 删除不存在的会话是空操作() = runBlocking {
        val store = store()
        store.saveIncomingIfAbsent("m-1", CONV, 1, "保留", 1_000, 1_000)

        // UI 重复点击删除会走到这里：不能抛异常，也不能误伤其他数据。
        store.deleteConversation("conv-does-not-exist")

        assertEquals("原会话不受影响", 1, store.messages(CONV).size)
    }

    @Test(timeout = 10_000)
    fun 删除后重建同名会话消息从零开始() = runBlocking {
        val store = store()
        store.appendOutgoing("m-old", CONV, "旧消息", 1_000)
        store.deleteConversation(CONV)

        store.openConversation(CONV, "A", "127.0.0.1", 50001)
        val fresh = store.appendOutgoing("m-new", CONV, "新消息", 2_000)

        assertEquals("重建的会话不得继承旧消息", listOf("m-new"), store.messages(CONV).map { it.msgId })
        assertEquals("序号重新从 1 开始", 1L, fresh.seq)
        assertEquals("显示序号同样重新从 1 开始", 1L, fresh.localOrder)
    }

    companion object {
        const val CONV = "conv-contract"

        /** 第二个会话的 id：验证删除只作用于目标会话。 */
        const val OTHER = "conv-other"
    }
}
