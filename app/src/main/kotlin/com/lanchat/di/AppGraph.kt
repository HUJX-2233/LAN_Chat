package com.lanchat.di

import android.content.Context
import com.lanchat.data.LanChatDatabase
import com.lanchat.data.Prefs
import com.lanchat.data.RoomChatStore
import com.lanchat.link.ChatController
import com.lanchat.protocol.store.ChatStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * 手动装配（development.md §2：不引 Hilt）。Application 里只建对象图，不做业务。
 */
class AppGraph(context: Context) {

    val appContext: Context = context.applicationContext

    /** 进程级作用域：链路、心跳、续传都跑在这里，退出时随进程销毁。 */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val prefs: Prefs by lazy { Prefs(appContext) }

    val database: LanChatDatabase by lazy { LanChatDatabase.build(appContext) }

    val store: ChatStore by lazy { RoomChatStore(database) }

    val controller: ChatController by lazy { ChatController(store, prefs, appScope) }
}
