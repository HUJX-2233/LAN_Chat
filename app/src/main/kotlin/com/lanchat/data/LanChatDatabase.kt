package com.lanchat.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.lanchat.data.dao.ConversationDao
import com.lanchat.data.dao.MessageDao
import com.lanchat.data.dao.PeerDao
import com.lanchat.data.entity.ConversationEntity
import com.lanchat.data.entity.MessageEntity
import com.lanchat.data.entity.PeerEntity

@Database(
    entities = [ConversationEntity::class, MessageEntity::class, PeerEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class LanChatDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao

    abstract fun messageDao(): MessageDao

    abstract fun peerDao(): PeerDao

    companion object {
        fun build(context: Context): LanChatDatabase =
            Room.databaseBuilder(context.applicationContext, LanChatDatabase::class.java, "lanchat.db")
                .build()
    }
}
