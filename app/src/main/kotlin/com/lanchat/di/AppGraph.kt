package com.lanchat.di

import android.content.Context
import com.lanchat.data.LanChatDatabase
import com.lanchat.data.Prefs
import com.lanchat.data.RoomChatStore
import com.lanchat.protocol.store.ChatStore

/**
 * 手动装配（development.md §2：不引 Hilt）。Application 里只建对象图，不做业务。
 */
class AppGraph(context: Context) {

    val appContext: Context = context.applicationContext

    val prefs: Prefs by lazy { Prefs(appContext) }

    val database: LanChatDatabase by lazy { LanChatDatabase.build(appContext) }

    val store: ChatStore by lazy { RoomChatStore(database) }
}
