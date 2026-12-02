package com.lanchat.protocol.store

import com.lanchat.protocol.testing.MemoryChatStore

/**
 * 合同用例的 JVM 实现：跑 [MemoryChatStore]。
 *
 * Room 实现的同一组断言在 `app/src/androidTest` 的 `RoomChatStoreContractTest`，
 * 两边继承同一个 [ChatStoreContract]。改断言只改这一处，两边一起回归。
 */
class ChatStoreContractTest : ChatStoreContract() {
    override fun newStore(): ChatStore = MemoryChatStore()
}
