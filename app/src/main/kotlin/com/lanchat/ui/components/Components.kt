package com.lanchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lanchat.protocol.model.MessageStatus
import com.lanchat.ui.theme.AvatarBlue
import com.lanchat.ui.theme.AvatarGreen
import com.lanchat.ui.theme.AvatarOrange
import com.lanchat.ui.theme.BrandBlue
import com.lanchat.ui.theme.BrandBlueDark
import com.lanchat.ui.theme.StatusOk
import com.lanchat.ui.theme.StatusWarn
import com.lanchat.ui.theme.TextMuted

/** 在线绿点 / 离线灰点。 */
@Composable
fun OnlineDot(online: Boolean, size: Dp = 8.dp) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (online) StatusOk else Color(0xFFB9C0CD)),
    )
}

/** 首字母头像，颜色随名字哈希固定，避免每次重组变色。 */
@Composable
fun PeerAvatar(name: String, online: Boolean? = null, size: Dp = 42.dp) {
    val palette = listOf(AvatarBlue, AvatarOrange, AvatarGreen)
    val start = palette[Math.floorMod(name.hashCode(), palette.size)]
    val end = when (start) {
        AvatarOrange -> Color(0xFFB8651F)
        AvatarGreen -> Color(0xFF1F6B49)
        else -> BrandBlueDark
    }
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(size.value * 0.3f)),
    ) {
        Box(
            Modifier
                .matchParentSize()
                .background(Brush.linearGradient(listOf(start, end))),
        )
        Text(
            text = if (name.isBlank()) "?" else name.take(1),
            color = Color.White,
            fontSize = (size.value * 0.36f).sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.Center),
        )
        if (online != null) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size((size.value * 0.28f).dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .padding(1.5.dp),
            ) {
                Box(
                    Modifier
                        .matchParentSize()
                        .clip(CircleShape)
                        .background(if (online) StatusOk else Color(0xFFB9C0CD)),
                )
            }
        }
    }
}

/** 10dp 细环，用作「发送中 / 待重发」的转圈尾标。 */
@Composable
fun TinySpinner(color: Color = TextMuted) {
    CircularProgressIndicator(
        modifier = Modifier.size(10.dp),
        color = color,
        strokeWidth = 1.4.dp,
    )
}

/**
 * 四态尾标：发送中 / 已发出 / 已被确认 / 待重发。
 * ACKED 是唯一终态；review.md 里「五种状态」为笔误，以 development.md §7 四态为准。
 */
@Composable
fun StatusTail(status: MessageStatus, attempts: Int, onBubble: Boolean) {
    val mutedColor = if (onBubble) Color(0xCCFFFFFF) else TextMuted
    when (status) {
        MessageStatus.PENDING -> Row(verticalAlignment = Alignment.CenterVertically) {
            TinySpinner(if (onBubble) Color(0xCCFFFFFF) else TextMuted)
            Spacer(Modifier.width(3.dp))
            TailText("发送中", mutedColor)
        }

        MessageStatus.SENT -> TailText("已发出 ✓", mutedColor)

        MessageStatus.ACKED -> TailText("已被确认 ✓✓", if (onBubble) Color.White else BrandBlue)

        MessageStatus.RETRYING -> Row(verticalAlignment = Alignment.CenterVertically) {
            TinySpinner(if (onBubble) Color.White else StatusWarn)
            Spacer(Modifier.width(3.dp))
            TailText(retryLabel(attempts), if (onBubble) Color.White else StatusWarn)
        }
    }
}

/**
 * 待重发尾标文案。
 *
 * 前 3 次显示具体次数——用户需要确认"它还在动、且刚试过"；
 * 超过 3 次收起为纯「待重发」：此时次数已无信息量，继续显示会把这一行撑长、
 * 把「催一下」挤到屏幕边缘，还容易让人误读成"重试有上限"
 * （设计上是无限重试直到 ACK，见 development.md §6.2）。
 */
internal fun retryLabel(attempts: Int): String = when {
    attempts <= 0 -> "待重发"
    attempts <= MAX_SHOWN_ATTEMPTS -> "待重发 · 已重试 " + attempts + " 次"
    else -> "待重发"
}

/** 超过这个次数就不再显示具体重试次数。 */
private const val MAX_SHOWN_ATTEMPTS = 3

@Composable
private fun TailText(text: String, color: Color) {
    Text(text = text, fontSize = 10.sp, color = color, lineHeight = 13.sp)
}

/** 空态：图标 + 标题 + 说明。 */
@Composable
fun EmptyState(icon: ImageVector, title: String, description: String) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(horizontal = 36.dp, vertical = 48.dp),
    ) {
        Box(
            Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFFEDF1F7)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = TextMuted, modifier = Modifier.size(30.dp))
        }
        Spacer(Modifier.size(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.size(6.dp))
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted,
            lineHeight = 18.sp,
        )
    }
}

val WarnSurface = Color(0xFFFFF6E5)
val WarnText = Color(0xFF9A6100)
val ErrorSurface = Color(0xFFFDECEC)
