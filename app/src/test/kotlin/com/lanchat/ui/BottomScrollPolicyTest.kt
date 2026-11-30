package com.lanchat.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-025：发送后必须滚到底；上翻历史时不被打断。 */
class BottomScrollPolicyTest {

    @Test
    fun 发送后即使在历史顶部也要滚到底() {
        assertTrue(
            "用户刚发了消息，必须看到自己的内容",
            BottomScrollPolicy.shouldFollow(
                afterSend = true,
                initialScrollDone = true,
                lastVisibleIndex = 0,
                totalItems = 100,
            ),
        )
    }

    @Test
    fun 首次进入会话滚到底() {
        assertTrue(
            BottomScrollPolicy.shouldFollow(
                afterSend = false,
                initialScrollDone = false,
                lastVisibleIndex = -1,
                totalItems = 0,
            ),
        )
    }

    @Test
    fun 本来在底部时跟随新消息() {
        assertTrue(
            BottomScrollPolicy.shouldFollow(
                afterSend = false,
                initialScrollDone = true,
                lastVisibleIndex = 99,
                totalItems = 100,
            ),
        )
    }

    @Test
    fun 用户在底部上一条内也算在底部() {
        // 最后一条可能只露出一半，容忍一条误差。
        assertTrue(
            BottomScrollPolicy.shouldFollow(
                afterSend = false,
                initialScrollDone = true,
                lastVisibleIndex = 98,
                totalItems = 100,
            ),
        )
    }

    @Test
    fun 用户上翻看历史时收到消息不打断() {
        assertFalse(
            "别人的消息不能把正在看历史的用户拽走",
            BottomScrollPolicy.shouldFollow(
                afterSend = false,
                initialScrollDone = true,
                lastVisibleIndex = 40,
                totalItems = 100,
            ),
        )
    }

    @Test
    fun 布局未完成时不贸然滚动() {
        assertFalse(
            "totalItems=0 说明还没布局，交给下一次组合",
            BottomScrollPolicy.shouldFollow(
                afterSend = false,
                initialScrollDone = true,
                lastVisibleIndex = -1,
                totalItems = 0,
            ),
        )
    }

    // ------------------------------------------------------------ 键盘弹出（D-026）

    @Test
    fun 键盘弹出且有消息时无条件贴底() {
        assertTrue(
            "视口变矮后 lastVisible 会落后于 total，看似上翻其实是被挤走，必须无条件贴底",
            BottomScrollPolicy.shouldRealignAfterShrink(imeVisible = true, hasMessages = true),
        )
    }

    @Test
    fun 键盘收起时不动作() {
        assertFalse(
            BottomScrollPolicy.shouldRealignAfterShrink(imeVisible = false, hasMessages = true),
        )
    }

    @Test
    fun 没有消息时不做无意义的滚动() {
        assertFalse(
            BottomScrollPolicy.shouldRealignAfterShrink(imeVisible = true, hasMessages = false),
        )
    }
}
