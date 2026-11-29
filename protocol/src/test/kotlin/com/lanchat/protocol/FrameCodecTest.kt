package com.lanchat.protocol

import com.lanchat.protocol.model.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A 组：协议与编解码（test-plan.md §5-A）。
 * 所有断言都要求「坏包返回 null，不抛异常」。
 */
class FrameCodecTest {

    private val me = "device-0001"
    private val body = """在吗？PPT 那页我又改了一版
换行、引号 "x"、反斜杠 \ 和 emoji 😀🚀"""

    @Test
    fun a01_中文引号换行emoji往返编解码完全一致() {
        val frame = Frame.data(from = me, msgId = "m-1", seq = 7, body = body, ts = 1_700_000_000_000)
        val bytes = FrameCodec.encode(frame)
        assertNotNull("合法报文必须能编码", bytes)
        val decoded = FrameCodec.decode(bytes!!)
        assertEquals(frame, decoded)
        assertEquals(body, decoded!!.body)
    }

    @Test
    fun a02_300字中文单包不超过1200字节且可解回() {
        val text = "中".repeat(300)
        val frame = Frame.data(from = me, msgId = "m-300", seq = 300, body = text, ts = 1L)
        val bytes = FrameCodec.encode(frame)
        assertNotNull(bytes)
        assertTrue("单包应 <= 1200 字节，实际 " + bytes!!.size, bytes.size <= Protocol.MAX_PACKET_BYTES)
        assertEquals(frame, FrameCodec.decode(bytes))
    }

    @Test
    fun a02b_emoji仍受单包字节上限约束() {
        // 300 个 emoji = 1200 字节正文，加报文头必然超过 1200 字节上限，应拒绝而不是触发 IP 分片。
        val oversized = Frame.data(from = me, msgId = "m-emoji", seq = 1, body = "😀".repeat(300), ts = 1L)
        assertNull(FrameCodec.encode(oversized))

        // 200 个 emoji（800 字节）仍在单包预算内。
        val text = "😀".repeat(200)
        val frame = Frame.data(from = me, msgId = "m-emoji", seq = 1, body = text, ts = 1L)
        val bytes = FrameCodec.encode(frame)
        assertNotNull(bytes)
        assertEquals(frame, FrameCodec.decode(bytes!!))
    }

    @Test
    fun a03_301字正文编码被拒绝() {
        val frame = Frame.data(from = me, msgId = "m-301", seq = 1, body = "中".repeat(301), ts = 1L)
        assertNull(FrameCodec.encode(frame))
    }

    @Test
    fun a04_版本号不符的包静默丢弃() {
        val json = """{"v":2,"type":"DATA","from":"peer","msgId":"m-1","seq":1,"ts":0,"body":"hi"}"""
        assertNull(FrameCodec.decode(json))
    }

    @Test
    fun a05_坏包全部返回null且不抛异常() {
        assertNull(FrameCodec.decode(ByteArray(0)))
        assertNull(FrameCodec.decode(""))
        assertNull(FrameCodec.decode("   "))
        assertNull(FrameCodec.decode("""{"v":1,"type":"DATA","from":"""))
        assertNull(FrameCodec.decode("""{"v":1,"type":"DATA","from":"peer","msgId":"m","seq":1}"""))
        assertNull(FrameCodec.decode(ByteArray(4000) { (it % 251).toByte() }))
        assertNull(FrameCodec.decode("""[1,2,3]"""))
        assertNull(FrameCodec.decode("""{"v":1,"type":"DATA","from":"peer","msgId":"m","seq":1,"body":{"a":1}}"""))
        assertNull(FrameCodec.decode("""{"v":1,"type":"DATA","from":"peer","msgId":"m","seq":1,"body":""}"""))
        assertNull(FrameCodec.decode("""{"v":1,"type":"NOPE","from":"peer"}"""))
    }

    @Test
    fun a06_缺from或缺msgId视为非法() {
        assertNull(FrameCodec.decode("""{"v":1,"type":"HELLO"}"""))
        assertNull(FrameCodec.decode("""{"v":1,"type":"DATA","from":"","msgId":"m","seq":1,"body":"x"}"""))
        assertNull(FrameCodec.decode("""{"v":1,"type":"DATA","from":"peer","seq":1,"body":"x"}"""))
        assertNull(FrameCodec.decode("""{"v":1,"type":"ACK","from":"peer"}"""))
        // 只有 ts 允许缺省
        assertNotNull(FrameCodec.decode("""{"v":1,"type":"PING","from":"peer"}"""))
    }

    @Test
    fun helloAckPingPong往返() {
        listOf(
            Frame.hello(me, 10L),
            Frame.ping(me, 11L),
            Frame.pong(me, 12L),
            Frame.ack(me, "m-9", 13L),
        ).forEach { frame ->
            val bytes = FrameCodec.encode(frame)
            assertNotNull("编码失败: " + frame, bytes)
            assertEquals(frame, FrameCodec.decode(bytes!!))
        }
    }

    @Test
    fun hello携带设备名往返() {
        val frame = Frame.hello(me, 10L, name = "张三的手机")
        val bytes = FrameCodec.encode(frame)
        assertNotNull(bytes)
        assertEquals("张三的手机", FrameCodec.decode(bytes!!)!!.name)
        // 超长名字视为非法包
        assertNull(FrameCodec.decode("""{"v":1,"type":"HELLO","from":"peer","name":"长长长长长长长长长长长长长长长长长长长长长长长长长长长长长长长长长长长长长长长长"}"""))
    }

    @Test
    fun ack指向不存在的msgId编解码本身合法() {
        val bytes = FrameCodec.encode(Frame.ack(me, "does-not-exist", 1L))
        assertNotNull(bytes)
        assertEquals("does-not-exist", FrameCodec.decode(bytes!!)!!.ackMsgId)
    }

    @Test
    fun 状态枚举只有四态() {
        assertEquals(listOf("PENDING", "SENT", "RETRYING", "ACKED"), MessageStatus.entries.map { it.name })
        assertTrue(MessageStatus.ACKED.isTerminal)
        assertEquals(MessageStatus.PENDING, MessageStatus.fromDb("garbage"))
    }
}
