package com.lanchat.ui.model

import com.lanchat.protocol.model.MessageStatus

/** 会话列表一行。 */
data class ConversationUi(
    val id: String,
    val name: String,
    val preview: String,
    val timeLabel: String,
    val online: Boolean,
)

/** 聊天页一条消息。 */
data class MessageUi(
    val msgId: String,
    val body: String,
    val timeLabel: String,
    val outgoing: Boolean,
    val status: MessageStatus,
    val attempts: Int = 0,
)

/** 聊天页顶部状态。 */
data class ChatHeaderUi(
    val peerName: String,
    val peerAddress: String,
    val online: Boolean,
)

/** 新建会话页的「最近连接过」一行：点一下直接把地址填进输入框。 */
data class HistoryPeerUi(
    val id: String,
    val name: String,
    /** `ip:port`，填进输入框用。 */
    val address: String,
)
