package com.lanchat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lanchat.protocol.Protocol
import com.lanchat.protocol.model.MessageStatus
import com.lanchat.ui.components.EmptyState
import com.lanchat.ui.components.OnlineDot
import com.lanchat.ui.components.PeerAvatar
import com.lanchat.ui.components.StatusTail
import com.lanchat.ui.components.WarnSurface
import com.lanchat.ui.components.WarnText
import com.lanchat.ui.model.ChatHeaderUi
import com.lanchat.ui.model.MessageUi
import com.lanchat.ui.theme.BrandBlue
import com.lanchat.ui.theme.BubbleIn
import com.lanchat.ui.theme.BubbleOut
import com.lanchat.ui.theme.BubbleOutText
import com.lanchat.ui.theme.HairLine
import com.lanchat.ui.theme.ScreenBg
import com.lanchat.ui.theme.SurfaceWhite
import com.lanchat.ui.theme.TextMuted
import com.lanchat.ui.theme.TextPrimary
import com.lanchat.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged

private const val LOAD_OLDER_THRESHOLD = 8

/** 键盘动画约 300ms；视口高度需稳定这么久才认为布局已定型。 */
private const val IME_SETTLE_MS = 350L

/**
 * 聊天页（UI 原型第 2、3 屏）：四态尾标、离线横幅、300 字计数、长文本不撑破气泡。
 * 消息顺序由数据层保证，这里不排序（review.md §3.5）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    header: ChatHeaderUi,
    messages: List<MessageUi>,
    connected: Boolean = true,
    hasMore: Boolean = false,
    onLoadOlder: () -> Unit = {},
    onReconnect: () -> Unit = {},
    onBack: () -> Unit,
    onSend: (String) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val charCount = remember(draft) { draft.codePointCount(0, draft.length) }

    // 首帧 layout 完成前 layoutInfo 一定为空，不能用它判断"首次组合"（review d751677 R-303）。
    // 用 rememberSaveable 记录"已做过首次定位"，旋转/切换会话后不重复把用户拽到底部。
    var didInitialScroll by rememberSaveable { mutableStateOf(false) }

    // 用户点了发送：下一条消息到达时无条件滚到底部。
    // 发送是明确的"我要看结果"动作，即使之前在上翻历史也必须跟到底（review 反馈）。
    var jumpToBottomOnSend by remember { mutableStateOf(false) }

    // 发送后标志若因消息被拒而没被消费，2 秒后清掉，避免影响后续行为。
    LaunchedEffect(jumpToBottomOnSend) {
        if (!jumpToBottomOnSend) return@LaunchedEffect
        delay(2_000)
        jumpToBottomOnSend = false
    }

    // 只在"新增了最新的消息"时滚到底部；加载更早历史导致的条数增加不能把用户拽走。
    val latestMsgId = messages.lastOrNull()?.msgId
    LaunchedEffect(latestMsgId, messages.size) {
        if (messages.isEmpty()) return@LaunchedEffect
        val info = listState.layoutInfo
        // 用实际布局的条目数判断"是否在底部"，比 messages.size 准确（后者可能还没布局完）。
        val total = info.totalItemsCount
        val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
        // 三条规则见 BottomScrollPolicy：发送后必跟 → 首次进入必跟 → 本来在底部才跟。
        if (BottomScrollPolicy.shouldFollow(jumpToBottomOnSend, didInitialScroll, lastVisible, total)) {
            // 立即滚到底，不用 animate：发送后要"秒到"，动画会让用户看到自己消息滑上来。
            listState.scrollToItem(messages.size - 1)
            didInitialScroll = true
            jumpToBottomOnSend = false
        }
    }

    // 滚到顶部附近时加载更早一页，保证千条历史不全量加载（E-04）。
    //
    // 两个细节（review 0c01a0a R-503）：
    // 1. messages.size 不能作为 key —— 加载完一页它就会变，effect 重启后位置仍在阈值内。
    // 2. 用"请求计数"而不是布尔标记：每页返回后允许再请求一次，但不会在阈值区间内
    //    反复触发；同一时刻的并发由 ViewModel 的 loadingOlder 挡住。
    val requestGate = remember { MutableStateFlow(0) }
    LaunchedEffect(listState, hasMore, messages.size) {
        if (!hasMore || messages.isEmpty()) return@LaunchedEffect
        // 新一页到达后放行一次（messages.size 变化说明上一次加载已完成）。
        requestGate.value++
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { first ->
                if (first <= LOAD_OLDER_THRESHOLD) {
                    // 只有"从阈值外进入阈值内"才请求，避免区间内每次滚动都触发。
                    if (requestGate.value > 0) {
                        requestGate.value--
                        onLoadOlder()
                    }
                }
            }
    }

    // 键盘弹出会改变列表可用高度，必须重新贴底，否则最后一条被输入框遮住（D-026）。
    //
    // 监听 LazyColumn 视口高度：键盘出现 → 视口变矮 → 重新贴底。
    // 两个必须踩对的点（都靠实测日志才定位到）：
    //   1. debounce 等键盘动画结束，否则滚完又被下一帧挤走；
    //   2. **视口变矮时不能判断"是否在底部"**。键盘压缩后 lastVisible 会瞬间落后于 total，
    //      看起来像"用户上翻了"，其实是被挤走的；此时必须无条件贴底。
    val latestMessages by rememberUpdatedState(messages)
    LaunchedEffect(listState) {
        var previousHeight = 0
        snapshotFlow { listState.layoutInfo.viewportSize.height }
            .distinctUntilChanged()
            .debounce(IME_SETTLE_MS)
            .collect { height ->
                if (height <= 0) return@collect
                val shrunk = previousHeight > 0 && height < previousHeight
                previousHeight = height
                // 键盘压缩视口后 lastVisible 会落后于 total，此时不能判断"是否在底部"
                // （看起来像上翻，其实是被挤走），必须无条件贴底。
                if (!BottomScrollPolicy.shouldRealignAfterShrink(shrunk, latestMessages.isNotEmpty())) return@collect
                withFrameNanos { }
                listState.scrollToItem(latestMessages.size - 1)
            }
    }

    // 键盘弹出时整体上移：在根容器统一处理，列表与输入框一起被让出来（D-026）。
    // 用 imePadding 让容器在键盘区域「让位」：内部 weight(1f) 的列表随之变矮。
    Column(
        Modifier
            .fillMaxSize()
            .background(ScreenBg)
            .imePadding(),
    ) {
        ChatTopBar(header = header, onBack = onBack)

        if (!connected) {
            // 没有链路时不能说"每 30 秒自动重试"（review R-005）。
            ReconnectBanner(onReconnect)
        } else if (!header.online) {
            OfflineBanner()
        }

        if (messages.isEmpty()) {
            // 聊天页空态（test-plan E-03）：没有消息时给一句可操作的提示，不要留一片空白。
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                EmptyState(
                    icon = Icons.Filled.MailOutline,
                    title = "还没有消息",
                    description = if (connected) {
                        "发一条试试，消息会直接经局域网送到对方设备。"
                    } else {
                        "当前未连接，点击上方横幅重新连接后再发消息。"
                    },
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(messages, key = { it.msgId }) { message ->
                    MessageRow(message = message, peerName = header.peerName)
                }
            }
        }
        InputBar(
            draft = draft,
            charCount = charCount,
            enabled = connected,
            onDraftChange = { draft = it },
            onSend = {
                // 只有真正发出去了才设置标志：空消息 / 超长会被上层拒绝，
                // 否则标志残留在那，下次收到别人消息时会莫名跳到顶部。
                if (draft.isNotBlank()) {
                    jumpToBottomOnSend = true
                }
                onSend(draft)
                draft = ""
            },
        )
    }
}

@Composable
private fun ChatTopBar(header: ChatHeaderUi, onBack: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(54.dp)
            .background(SurfaceWhite)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = TextPrimary)
        }
        Column(Modifier.weight(1f)) {
            Text(header.peerName, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OnlineDot(online = header.online, size = 6.dp)
                Spacer(Modifier.width(4.dp))
                Text(
                    (if (header.online) "在线 · " else "离线 · ") + header.peerAddress,
                    fontSize = 10.sp,
                    color = TextMuted,
                )
            }
        }
    }
}

@Composable
private fun ReconnectBanner(onReconnect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFFE7EFFC))
            .clickable(onClick = onReconnect)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("未连接", fontSize = 11.sp, color = BrandBlue, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(8.dp))
        Text("点击此处重新连接对端", fontSize = 11.sp, color = BrandBlue)
    }
}

@Composable
private fun OfflineBanner() {
    Row(
        Modifier
            .fillMaxWidth()
            .background(WarnSurface)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("⚠", fontSize = 11.sp, color = WarnText)
        Spacer(Modifier.width(6.dp))
        Text(
            "对方已离线，消息每 30 秒自动重试，收到即确认",
            fontSize = 11.sp,
            color = WarnText,
        )
    }
}

@Composable
private fun MessageRow(message: MessageUi, peerName: String) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom,
    ) {
        if (message.outgoing) {
            Spacer(Modifier.width(40.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                BubbleColumn(message)
            }
        } else {
            PeerAvatar(name = peerName, size = 26.dp)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                BubbleColumn(message)
            }
            Spacer(Modifier.width(40.dp))
        }
    }
}

@Composable
private fun BubbleColumn(message: MessageUi) {
    val shape = RoundedCornerShape(
        topStart = 13.dp,
        topEnd = 13.dp,
        bottomEnd = if (message.outgoing) 5.dp else 13.dp,
        bottomStart = if (message.outgoing) 13.dp else 5.dp,
    )
    Column(horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start) {
        Box(
            Modifier
                .clip(shape)
                .background(if (message.outgoing) BubbleOut else BubbleIn)
                .then(if (message.outgoing) Modifier else Modifier.border(1.dp, HairLine, shape))
                .padding(horizontal = 11.dp, vertical = 8.dp),
        ) {
            Text(
                text = message.body,
                fontSize = 14.5.sp,
                lineHeight = 21.sp,
                color = if (message.outgoing) BubbleOutText else TextPrimary,
            )
        }
        Spacer(Modifier.height(3.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(message.timeLabel, fontSize = 9.5.sp, color = TextMuted)
            if (message.outgoing) {
                Spacer(Modifier.width(5.dp))
                StatusTail(status = message.status, attempts = message.attempts, onBubble = false)
            }
        }
    }
}

@Composable
private fun InputBar(
    draft: String,
    charCount: Int,
    enabled: Boolean,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
) {
    val overLimit = charCount > Protocol.MAX_BODY_CHARS
    Column(
        Modifier
            .fillMaxWidth()
            .background(SurfaceWhite)
            // imePadding 由外层根容器统一处理（D-026）：
            // 如果加在这里，列表高度不会跟着键盘缩减，最后一条会被输入框遮住。
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFFF1F4F9))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                if (draft.isEmpty()) {
                    Text(
                        if (enabled) "输入消息…" else "未连接，先点上方重新连接",
                        fontSize = 14.sp,
                        color = Color(0xFF9AA2B1),
                    )
                }
                BasicTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    enabled = enabled,
                    textStyle = LocalTextStyle.current.copy(fontSize = 14.sp, color = TextPrimary),
                    cursorBrush = SolidColor(BrandBlue),
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(if (enabled && draft.isNotBlank() && !overLimit) BrandBlue else Color(0xFFD8DEE9))
                    .clickable(enabled = enabled && draft.isNotBlank() && !overLimit, onClick = onSend),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = "发送",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (draft.isNotEmpty()) {
            Text(
                text = charCount.toString() + "/" + Protocol.MAX_BODY_CHARS,
                fontSize = 10.sp,
                color = if (overLimit) Color(0xFFD93A3A) else TextMuted,
                modifier = Modifier.align(Alignment.End).padding(top = 4.dp, end = 2.dp),
            )
        }
    }
}
