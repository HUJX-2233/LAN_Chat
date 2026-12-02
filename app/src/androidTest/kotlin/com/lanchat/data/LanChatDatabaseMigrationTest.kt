package com.lanchat.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Room 迁移用例：v1 → v4 每一跳都走真实 SQLite。
 *
 * 为什么必须有：三个迁移只被手工 sqlite3 验过一次，之后改 schema 没有任何回归保护。
 * 这些 SQL 一旦写错，用户升级后要么打不开库（崩溃），要么历史消息顺序错乱。
 *
 * 每个用例都用 `runMigrationsAndValidate`：不仅跑 SQL，还让 Room 把迁移后的表结构
 * 与最新版 schema 逐字段比对（列类型、非空、索引、外键），对不上就失败。
 */
@RunWith(AndroidJUnit4::class)
class LanChatDatabaseMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        LanChatDatabase::class.java,
    )

    @Test
    fun v1到v2删除唯一索引后同seq不同msgId都能入库() {
        helper.createDatabase(DB, 1).use { db ->
            // v1 里 (convId, seq, outgoing) 是唯一索引——这正是 D-005 的根因。
            db.execSQL(
                "INSERT INTO conversations (id, peerName, peerIp, peerPort, lastSeq, lastMsgAt) " +
                    "VALUES ('c1', '对方', '192.168.1.2', 50001, 1, 1000)",
            )
            db.execSQL(
                "INSERT INTO messages (msgId, convId, seq, body, tsSent, tsReceived, outgoing, status, attempts) " +
                    "VALUES ('m-old', 'c1', 1, '重装前', 1000, 1000, 0, 'ACKED', 0)",
            )
        }

        val migrated = helper.runMigrationsAndValidate(DB, 2, true, *LanChatDatabase.MIGRATIONS)

        // 迁移后唯一索引必须消失，同 seq 的第二条（新 msgId）要能写入。
        migrated.execSQL(
            "INSERT INTO messages (msgId, convId, seq, body, tsSent, tsReceived, outgoing, status, attempts) " +
                "VALUES ('m-new', 'c1', 1, '重装后', 2000, 2000, 0, 'ACKED', 0)",
        )
        migrated.query("SELECT COUNT(*) FROM messages WHERE convId = 'c1' AND seq = 1").use {
            it.moveToFirst()
            assertEquals("同 seq 的两条都必须存在", 2, it.getInt(0))
        }
    }

    @Test
    fun v2到v3按旧排序给历史消息补localOrder() {
        helper.createDatabase(DB, 2).use { db ->
            db.execSQL(
                "INSERT INTO conversations (id, peerName, peerIp, peerPort, lastSeq, lastMsgAt) " +
                    "VALUES ('c1', '对方', '192.168.1.2', 50001, 3, 3000)",
            )
            // 故意乱序写入：旧实现按 (seq, tsSent, msgId) 排序显示。
            listOf(
                Triple("m-c", 3L, 3000L),
                Triple("m-a", 1L, 1000L),
                Triple("m-b", 2L, 2000L),
            ).forEach { (msgId, seq, ts) ->
                db.execSQL(
                    "INSERT INTO messages (msgId, convId, seq, body, tsSent, tsReceived, outgoing, status, attempts) " +
                        "VALUES ('$msgId', 'c1', $seq, '正文', $ts, $ts, 0, 'ACKED', 0)",
                )
            }
        }

        val migrated = helper.runMigrationsAndValidate(DB, 3, true, *LanChatDatabase.MIGRATIONS)

        // 迁移前后看到的顺序必须一致：按 seq 升序 → m-a(1), m-b(2), m-c(3)。
        migrated.query("SELECT msgId, localOrder FROM messages ORDER BY localOrder ASC").use { cursor ->
            val ids = mutableListOf<String>()
            val orders = mutableListOf<Long>()
            while (cursor.moveToNext()) {
                ids += cursor.getString(0)
                orders += cursor.getLong(1)
            }
            assertEquals("升级前后顺序必须一致", listOf("m-a", "m-b", "m-c"), ids)
            assertEquals("localOrder 必须连续补号而不是全 0", listOf(1L, 2L, 3L), orders)
        }
        migrated.query("SELECT lastLocalOrder FROM conversations WHERE id = 'c1'").use {
            it.moveToFirst()
            assertEquals("会话的最大显示序号取库内最大值", 3L, it.getLong(0))
        }
    }

    @Test
    fun v2到v3空会话的lastLocalOrder为0() {
        helper.createDatabase(DB, 2).use { db ->
            db.execSQL(
                "INSERT INTO conversations (id, peerName, peerIp, peerPort, lastSeq, lastMsgAt) " +
                    "VALUES ('empty', '对方', '192.168.1.2', 50001, 0, 0)",
            )
        }

        val migrated = helper.runMigrationsAndValidate(DB, 3, true, *LanChatDatabase.MIGRATIONS)

        migrated.query("SELECT lastLocalOrder FROM conversations WHERE id = 'empty'").use {
            it.moveToFirst()
            assertEquals("没有历史消息时不能是 NULL/负数", 0L, it.getLong(0))
        }
    }

    @Test
    fun v3到v4历史会话的alias为空() {
        helper.createDatabase(DB, 3).use { db ->
            db.execSQL(
                "INSERT INTO conversations (id, peerName, peerIp, peerPort, lastSeq, lastMsgAt, lastLocalOrder) " +
                    "VALUES ('c1', '对方', '192.168.1.2', 50001, 1, 1000, 1)",
            )
        }

        val migrated = helper.runMigrationsAndValidate(DB, 4, true, *LanChatDatabase.MIGRATIONS)

        migrated.query("SELECT alias FROM conversations WHERE id = 'c1'").use {
            it.moveToFirst()
            assertNull("历史数据升级后未设置别名", it.getString(0))
        }
    }

    @Test
    fun v1一路升到v4数据完整() {
        // 最接近真实用户的路径：装过最早版本、一直没重装。
        helper.createDatabase(DB, 1).use { db ->
            db.execSQL(
                "INSERT INTO conversations (id, peerName, peerIp, peerPort, lastSeq, lastMsgAt) " +
                    "VALUES ('c1', '老对端', '192.168.1.2', 50001, 2, 2000)",
            )
            db.execSQL(
                "INSERT INTO messages (msgId, convId, seq, body, tsSent, tsReceived, outgoing, status, attempts) " +
                    "VALUES ('m-1', 'c1', 1, '第一条', 1000, 1000, 0, 'ACKED', 0)",
            )
            db.execSQL(
                "INSERT INTO messages (msgId, convId, seq, body, tsSent, tsReceived, outgoing, status, attempts) " +
                    "VALUES ('m-2', 'c1', 2, '第二条', 2000, 2000, 1, 'ACKED', 1)",
            )
        }

        val migrated = helper.runMigrationsAndValidate(DB, 4, true, *LanChatDatabase.MIGRATIONS)

        migrated.query("SELECT id, peerName, peerPort, alias FROM conversations").use {
            it.moveToFirst()
            assertEquals("c1", it.getString(0))
            assertEquals("对端名不能丢", "老对端", it.getString(1))
            assertEquals(50001, it.getInt(2))
            assertNull(it.getString(3))
        }
        migrated.query("SELECT msgId, body, localOrder FROM messages ORDER BY localOrder ASC").use {
            val ids = mutableListOf<String>()
            while (it.moveToNext()) ids += it.getString(0)
            assertEquals("历史消息一条都不能少", listOf("m-1", "m-2"), ids)
        }
    }

    private companion object {
        const val DB = "migration-test.db"
    }
}
