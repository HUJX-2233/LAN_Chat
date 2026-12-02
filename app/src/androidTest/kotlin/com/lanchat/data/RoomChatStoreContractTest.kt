package com.lanchat.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lanchat.protocol.store.ChatStore
import com.lanchat.protocol.store.ChatStoreContract
import org.junit.runner.RunWith

/**
 * 合同用例的 Android 实现：跑真实 [RoomChatStore]（内存库，避免污染设备数据）。
 *
 * 断言全部来自 [ChatStoreContract]，与 `:protocol:test` 的 `MemoryChatStore` 逐字相同。
 * 之前只测内存替身，SQL 排序、事务边界、主键冲突的真实行为没有自动化覆盖（test-report 限制 3）。
 */
@RunWith(AndroidJUnit4::class)
class RoomChatStoreContractTest : ChatStoreContract() {

    override fun newStore(): ChatStore = RoomChatStore(
        Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            LanChatDatabase::class.java,
        ).build(),
    )
}
