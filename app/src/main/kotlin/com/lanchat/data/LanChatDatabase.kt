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
    version = 4,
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

        /**
         * v2 → v3：引入本机显示序号 localOrder（D-024）。
         *
         * 旧版按 `(seq, tsSent, msgId)` 排序，而 seq 是双方各自从 1 开始的，
         * 双向对话会被交织成 A1,B1,A2,B2——这就是"消息乱序"。
         *
         * 迁移要点：**按旧排序给历史消息补号**，保证升级前后用户看到的顺序不变；
         * 不能全部填 0，否则所有历史消息挤在同一个序号上。
         */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN lastLocalOrder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN localOrder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_messages_convId_localOrder ON messages(convId, localOrder)")
                // 按旧排序（seq, tsSent, msgId）逐会话补号：用相关子查询数"排在我前面的行数"。
                db.execSQL(
                    "UPDATE messages SET localOrder = (" +
                        "SELECT COUNT(*) FROM messages AS m2 " +
                        "WHERE m2.convId = messages.convId AND (" +
                        "m2.seq < messages.seq OR " +
                        "(m2.seq = messages.seq AND m2.tsSent < messages.tsSent) OR " +
                        "(m2.seq = messages.seq AND m2.tsSent = messages.tsSent AND m2.msgId <= messages.msgId)" +
                        "))",
                )
                // 会话的 lastLocalOrder 取该会话最大 localOrder。
                db.execSQL(
                    "UPDATE conversations SET lastLocalOrder = " +
                        "COALESCE((SELECT MAX(localOrder) FROM messages WHERE messages.convId = conversations.id), 0)",
                )
            }
        }

        /**
         * v3 → v4：会话表增加用户别名 [ConversationEntity.alias]。
         * 与 peerName 分开存：对端每次 HELLO 都会刷新 peerName，
         * 若共用一个字段，用户改的名字会在下次重连时被冲掉。历史数据 alias 为 NULL（未设置）。
         */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations ADD COLUMN alias TEXT")
            }
        }

        /**
         * 全部迁移链。对外可见是为了让 `androidTest` 的迁移用例能直接喂给 `MigrationTestHelper`；
         * 业务代码请用 [build]，不要自己拼迁移数组。
         *
         * 必须定义在三个 Migration 之后：Kotlin 的 companion object 属性按书写顺序初始化，
         * 写在前面会拿到 null。
         */
        @JvmField
        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)

        fun build(context: Context): LanChatDatabase =
            Room.databaseBuilder(context.applicationContext, LanChatDatabase::class.java, "lanchat.db")
                .addMigrations(*MIGRATIONS)
                .build()
    }
}
