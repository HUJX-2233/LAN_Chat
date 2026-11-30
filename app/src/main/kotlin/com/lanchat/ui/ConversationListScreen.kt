package com.lanchat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import android.widget.Toast
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lanchat.ui.components.EmptyState
import com.lanchat.ui.components.PeerAvatar
import com.lanchat.ui.components.WarnSurface
import com.lanchat.ui.components.WarnText
import com.lanchat.ui.model.ConversationUi
import com.lanchat.ui.theme.BrandBlue
import com.lanchat.ui.theme.HairLine
import com.lanchat.ui.theme.ScreenBg
import com.lanchat.ui.theme.SurfaceWhite
import com.lanchat.ui.theme.TextMuted
import com.lanchat.ui.theme.TextPrimary
import com.lanchat.ui.theme.TextSecondary

/**
 * 会话列表（UI 原型第 1、5 屏）：本机地址卡片 + 会话行 + 空态 + 新建按钮。
 * 未读数按 P2 不做（plan.md §2），避免超范围。
 *
 * @param notificationDenied 通知权限被拒：提示"后台保活仍生效，但通知栏看不到"，不阻塞使用（D-05）。
 * @param onNotificationSettings 点降级提示跳系统通知设置（R-402）。
 */
@Composable
fun ConversationListScreen(
    conversations: List<ConversationUi>,
    localAddress: String,
    notificationDenied: Boolean = false,
    onNotificationSettings: () -> Unit = {},
    onOpen: (String) -> Unit,
    onNewConversation: () -> Unit,
    onSettings: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    Box(Modifier.fillMaxSize().background(ScreenBg)) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .background(SurfaceWhite)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("会话", fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onSettings) {
                    Icon(Icons.Filled.Settings, contentDescription = "设置", tint = TextSecondary)
                }
            }

            LocalAddressCard(
                localAddress = localAddress,
                onCopy = {
                    clipboard.setText(AnnotatedString(localAddress))
                    Toast.makeText(context, "已复制本机地址", Toast.LENGTH_SHORT).show()
                },
            )

            if (notificationDenied) {
                NotificationDeniedHint(onClick = onNotificationSettings)
            }

            if (conversations.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    EmptyState(
                        icon = Icons.Filled.MailOutline,
                        title = "还没有会话",
                        description = "点右下角新建会话，输入对方的 IP 和端口即可开始。\n两台设备需处于同一局域网。",
                    )
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth().background(SurfaceWhite)) {
                    items(conversations, key = { it.id }) { conversation ->
                        ConversationRow(conversation) { onOpen(conversation.id) }
                    }
                }
            }
        }

        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 20.dp)
                .size(46.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(BrandBlue)
                .clickable(onClick = onNewConversation),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Add, contentDescription = "新建会话", tint = Color.White, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun LocalAddressCard(localAddress: String, onCopy: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(Color(0xFFEEF2FB))
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("本机地址", fontSize = 10.sp, color = TextSecondary)
        Spacer(Modifier.size(8.dp))
        Text(
            text = localAddress,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            color = Color(0xFF1A3F7A),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.weight(1f))
        Text(
            "复制",
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = BrandBlue,
            modifier = Modifier.clickable(onClick = onCopy).padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun NotificationDeniedHint(onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(WarnSurface)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("⚠", fontSize = 11.sp, color = WarnText)
        Spacer(Modifier.size(6.dp))
        Text(
            "通知权限未开启：后台连接仍会保持，点此去开启",
            fontSize = 10.5.sp,
            color = WarnText,
            modifier = Modifier.weight(1f),
        )
        Text("去设置", fontSize = 10.5.sp, color = BrandBlue, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ConversationRow(conversation: ConversationUi, onClick: () -> Unit) {
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            PeerAvatar(name = conversation.name, online = conversation.online)
            Column(Modifier.weight(1f)) {
                Text(
                    conversation.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    conversation.preview,
                    fontSize = 12.sp,
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(conversation.timeLabel, fontSize = 10.sp, color = Color(0xFF9AA2B1))
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(HairLine))
    }
}
