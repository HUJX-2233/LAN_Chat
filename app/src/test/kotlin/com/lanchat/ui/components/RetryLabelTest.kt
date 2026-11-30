package com.lanchat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** D-029：待重发尾标的次数显示上限。 */
class RetryLabelTest {

    @Test
    fun 未发出过只显示待重发() {
        assertEquals("待重发", retryLabel(0))
        assertEquals("待重发", retryLabel(-1))
    }

    @Test
    fun 前三次显示具体次数() {
        assertEquals("待重发 · 已重试 1 次", retryLabel(1))
        assertEquals("待重发 · 已重试 2 次", retryLabel(2))
        assertEquals("待重发 · 已重试 3 次", retryLabel(3))
    }

    @Test
    fun 超过三次收起为空文案() {
        // 4 次起不再显示具体次数：次数已无信息量，且会把「催一下」挤出屏幕。
        assertEquals("待重发", retryLabel(4))
        assertEquals("待重发", retryLabel(7))
        assertEquals("待重发", retryLabel(46))
        assertEquals("待重发", retryLabel(999))
    }

    @Test
    fun 文案不得暗示重试有上限() {
        // 设计是无限重试直到 ACK（development.md §6.2），文案里不能出现「失败」「放弃」这类词。
        listOf(0, 1, 3, 4, 100).forEach { attempts ->
            val text = retryLabel(attempts)
            assertEquals("不得出现失败暗示: $text", false, text.contains("失败"))
            assertEquals("不得出现放弃暗示: $text", false, text.contains("放弃"))
        }
    }
}
