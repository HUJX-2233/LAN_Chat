package com.lanchat.ui

/**
 * 聊天页滚动到底部的决策（纯函数，便于 JVM 单测）。
 *
 * 三条规则按优先级：
 * 1. **用户刚发了消息** → 必须滚到底。发送是明确的"我要看结果"动作，
 *    即使之前在上翻历史也要跟到底。
 * 2. **首次进入会话** → 滚到底，从最新一条开始看。
 * 3. **本来就在底部** → 跟随新消息。用户上翻看历史时收到别人的消息不打断他
 *    （review 64a13ce R-020）。
 */
object BottomScrollPolicy {

    /** 判定"是否在底部"允许的误差条数：最后一条可能只露出一半。 */
    const val BOTTOM_TOLERANCE = 1

    fun shouldFollow(
        afterSend: Boolean,
        initialScrollDone: Boolean,
        lastVisibleIndex: Int,
        totalItems: Int,
    ): Boolean {
        if (afterSend) return true
        if (!initialScrollDone) return true
        // 布局还没完成（totalItems = 0）时不要贸然滚动，交给下一次组合。
        if (totalItems <= 0) return false
        return lastVisibleIndex >= totalItems - 1 - BOTTOM_TOLERANCE
    }
}
