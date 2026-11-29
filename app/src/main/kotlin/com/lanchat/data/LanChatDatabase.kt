package com.lanchat.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lanchat.data.dao.ConversationDao
import com.lanchat.data.dao.MessageDao
import com.lanchat.data.dao.PeerDao
import com.lanchat.data.entity.ConversationEntity
import com.lanchat.data.entity.MessageEntity
import com.lanchat.data.entity.PeerEntity

@Database(
    entities = [ConversationEntity::class, MessageEntity::class, PeerEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class LanChatDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao

    abstract fun messageDao(): MessageDao

    abstract fun peerDao(): PeerDao

    companion object {
        /**
         * v1 → v2：删除 (convId, seq, outgoing) 唯一索引。
         * 唯一索引会把"对端重装后序号从 1 重来"的新消息当重复拒收，却仍然回 ACK，导致静默丢失。
         */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP INDEX IF EXISTS index_messages_convId_seq_outgoing")
            }
        }

        fun build(context: Context): LanChatDatabase =
            Room.databaseBuilder(context.applicationContext, LanChatDatabase::class.java, "lanchat.db")
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
