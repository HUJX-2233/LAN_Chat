package com.lanchat.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.lanchat.ui.theme.StatusBad
import com.lanchat.ui.theme.SurfaceWhite
import com.lanchat.ui.theme.TextMuted
import com.lanchat.ui.theme.TextPrimary
import com.lanchat.ui.theme.TextSecondary

/**
 * 会话列表（UI 原型第 1、5 屏）：本机地址卡片 + 会话行 + 空态 + 新建按钮。
 * 未读数按 P2 不做（plan.md §2），避免超范围。
 *
 * @param onRename 长按会话行 → 修改名称。
 * @param onDelete 长按会话行 → 删除会话（含全部消息，二次确认）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConversationListScreen(
    conversations: List<ConversationUi>,
    localAddress: String,
    onOpen: (String) -> Unit,
    onNewConversation: () -> Unit,
    onSettings: () -> Unit,
    onRename: (String, String) -> Unit = { _, _ -> },
    onDelete: (String) -> Unit = {},
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    // 长按打开的操作菜单；null 表示没有打开。
    var actionTarget by remember { mutableStateOf<ConversationUi?>(null) }
    // 正在改名的会话；null 表示没有打开改名对话框。
    var renaming by remember { mutableStateOf<ConversationUi?>(null) }
    // 等待二次确认删除的会话。
    var deleting by remember { mutableStateOf<ConversationUi?>(null) }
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
                        ConversationRow(
                            conversation = conversation,
                            onClick = { onOpen(conversation.id) },
                            onLongClick = { actionTarget = conversation },
                        )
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

    // 长按会话行打开操作菜单：改名 / 删除。
    actionTarget?.let { target ->
        ConversationActionsDialog(
            target = target,
            onRename = {
                actionTarget = null
                renaming = target
            },
            onDelete = {
                actionTarget = null
                deleting = target
            },
            onDismiss = { actionTarget = null },
        )
    }

    renaming?.let { target ->
        RenameDialog(
            current = target,
            onConfirm = { newName -> onRename(target.id, newName) },
            onDismiss = { renaming = null },
        )
    }

    // 删除不可撤销：必须二次确认，且文案写明"消息一并删除"。
    deleting?.let { target ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除会话", fontSize = 16.sp) },
            text = {
                Text(
                    "将删除与「" + target.name + "」的会话及全部聊天记录，此操作不可撤销。",
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(target.id)
                    deleting = null
                }) { Text("删除", color = StatusBad) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

/** 长按会话行的操作菜单：改名 / 删除。 */
@Composable
private fun ConversationActionsDialog(
    target: ConversationUi,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(target.name, fontSize = 15.sp) },
        text = {
            Column {
                Text(
                    "修改会话名称",
                    fontSize = 14.sp,
                    color = TextPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onRename)
                        .padding(vertical = 12.dp),
                )
                Text(
                    "删除会话",
                    fontSize = 14.sp,
                    color = StatusBad,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDelete)
                        .padding(vertical = 12.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(
    conversation: ConversationUi,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                // 长按改名：复用列表行本身，不额外加按钮，保持界面干净。
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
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

/**
 * 会话改名对话框。
 *
 * 语义按用户直觉：输入框留空并确定 = 清除自定义名、恢复显示对端名字（而不是"改名为空"）。
 */
@Composable
private fun RenameDialog(
    current: ConversationUi,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(current.name) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("修改会话名称", fontSize = 16.sp) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(32) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "留空并确定可恢复显示对方的设备名。",
                    fontSize = 10.sp,
                    color = Color(0xFF8A93A3),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(text.trim())
                onDismiss()
            }) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
