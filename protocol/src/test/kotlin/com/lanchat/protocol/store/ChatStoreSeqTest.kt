package com.lanchat.protocol.store

import com.lanchat.protocol.testing.MemoryChatStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 去重语义回归（review R-001）：msgId 是唯一去重键，seq 只用于排序。
 * 对端卸载重装后 seq 会从 1 重来，此时同 seq 的不同 msgId 必须落库，否则回 ACK 却丢消息。
 */
class ChatStoreSeqTest {

    @Test(timeout = 10_000)
    fun 同seq不同msgId都是新消息() = runBlocking {
        val store = MemoryChatStore()
        store.openConversation("c", "A", "127.0.0.1", 50001)

        assertTrue(store.saveIncomingIfAbsent("m-old", "c", 1, "重装前的第 1 条", 1_000, 1_000))
        assertTrue(store.saveIncomingIfAbsent("m-new", "c", 1, "重装后的第 1 条", 2_000, 2_000))

        val messages = store.messages("c")
        assertEquals(2, messages.size)
        assertEquals(listOf(1L, 1L), messages.map { it.seq })
    }

    @Test(timeout = 10_000)
    fun 同msgId重复投递只落一条() = runBlocking {
        val store = MemoryChatStore()
        store.openConversation("c", "A", "127.0.0.1", 50001)

        assertTrue(store.saveIncomingIfAbsent("m-1", "c", 1, "只应出现一次", 1_000, 1_000))
        assertFalse(store.saveIncomingIfAbsent("m-1", "c", 1, "只应出现一次", 1_000, 2_000))
        assertEquals(1, store.messages("c").size)
    }
}
