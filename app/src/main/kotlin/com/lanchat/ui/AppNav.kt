package com.lanchat.ui

import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lanchat.data.Prefs
import com.lanchat.link.EngineStatus
import com.lanchat.ui.model.ChatHeaderUi
import com.lanchat.ui.vm.LanChatViewModel
import com.lanchat.util.Endpoint
import com.lanchat.util.NetworkInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ROUTE_LIST = "conversations"
private const val ROUTE_CONNECT = "connect"
private const val ROUTE_CHAT = "chat"

/**
 * 应用内导航：会话列表 ↔ 聊天页 ↔ 新建会话。
 * 数据全部来自 LanChatViewModel（真实 Room + UDP 链路），W1 的假数据已移除。
 *
 * @param notificationDenied 通知权限被拒时为 true：只降级提示，不阻塞收发（D-05）。
 * @param onOpenNotificationSettings 点降级横幅时跳系统通知设置（R-402）。
 */
@Composable
fun LanChatRoot(
    notificationDenied: Boolean = false,
    onOpenNotificationSettings: () -> Unit = {},
) {
    val context = LocalContext.current
    val vm: LanChatViewModel = viewModel()
    val prefs = remember { Prefs(context) }
    val nav = rememberNavController()

    var localIp by remember { mutableStateOf<String?>(null) }
    var showSettings by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        localIp = withContext(Dispatchers.IO) { NetworkInfo.localIpv4(context) }
    }

    // 进程重启/冷启动：有上次对端地址就恢复链路，并续传未确认消息（development.md §6.5）。
    LaunchedEffect(Unit) {
        vm.restoreLastConnection()
    }

    // 每次回到前台确保前台服务在跑：后台保活可能被系统停掉，这是最可靠的补救时机（D-023）。
    LifecycleResumeEffect(Unit) {
        vm.ensureServiceRunning()
        onPauseOrDispose { }
    }

    val boundPort by vm.boundPort.collectAsStateWithLifecycle()
    val port = if (boundPort > 0) boundPort else prefs.localPort
    val localAddress = (localIp ?: "未连接局域网") + ":" + port

    val conversations by vm.conversations.collectAsStateWithLifecycle()
    val online by vm.online.collectAsStateWithLifecycle()
    val activeConvId by vm.activeConvId.collectAsStateWithLifecycle()

    var connectInput by remember { mutableStateOf("") }
    var connectError by remember { mutableStateOf<String?>(null) }
    var connecting by remember { mutableStateOf(false) }

    NavHost(navController = nav, startDestination = ROUTE_LIST) {
        composable(ROUTE_LIST) {
            ConversationListScreen(
                conversations = conversations,
                localAddress = localAddress,
                notificationDenied = notificationDenied,
                onNotificationSettings = onOpenNotificationSettings,
                onOpen = { nav.navigate(chatRoute(it)) },
                onNewConversation = {
                    connectError = null
                    nav.navigate(ROUTE_CONNECT)
                },
                onSettings = { showSettings = true },
            )
        }

        composable(
            route = ROUTE_CHAT + "/{convId}",
            arguments = listOf(navArgument("convId") { type = NavType.StringType }),
        ) { entry ->
            val convId = entry.arguments?.getString("convId").orEmpty()
            val messages by vm.messages.collectAsStateWithLifecycle()
            val hasMore by vm.hasMore.collectAsStateWithLifecycle()
            val conversation by remember(convId) { vm.conversation(convId) }
                .collectAsStateWithLifecycle(initialValue = null)
            val connected = activeConvId == convId

            LaunchedEffect(convId) {
                vm.selectConversation(convId)
                vm.ensureConnected(convId)
            }

            ChatScreen(
                header = ChatHeaderUi(
                    peerName = conversation?.peerName ?: prefs.peerName.ifBlank { "对端" },
                    peerAddress = conversation?.let { it.peerIp + ":" + it.peerPort } ?: "未连接",
                    online = online && connected,
                ),
                messages = messages,
                connected = connected,
                hasMore = hasMore,
                onLoadOlder = { vm.loadOlder() },
                onReconnect = { vm.ensureConnected(convId) },
                onBack = { nav.popBackStack() },
                onSend = { text ->
                    vm.send(convId, text) { message ->
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    }
                },
                onResend = { msgId -> vm.resendNow(msgId) },
            )
        }

        composable(ROUTE_CONNECT) {
            val recentPeers by vm.recentPeers.collectAsStateWithLifecycle()
            ConnectScreen(
                localAddress = localAddress,
                localQrPayload = localAddress,
                addressInput = connectInput,
                error = connectError,
                history = recentPeers,
                connecting = connecting,
                onAddressChange = {
                    connectInput = it
                    connectError = null
                },
                onConnect = {
                    // 宽松解析：粘贴/扫码来的脏文本也能捞出地址，不用用户先删干净。
                    val parsed = Endpoint.parseLenient(connectInput, prefs.localPort)
                    if (parsed == null) {
                        connectError = "没找到可用的地址，请让对方把地址发给你，或直接扫上方的码"
                    } else if (!connecting) {
                        connecting = true
                        vm.connect(parsed.host, parsed.port) { result ->
                            connecting = false
                            result.onSuccess { convId ->
                                connectInput = ""
                                nav.popBackStack()
                                nav.navigate(chatRoute(convId))
                            }.onFailure {
                                connectError = (vm.status.value as? EngineStatus.Error)?.message ?: "连接失败"
                            }
                        }
                    }
                },
                onBack = { nav.popBackStack() },
                onForgetHistory = { vm.forgetPeer(it) },
            )
        }
    }

    if (showSettings) {
        val diagnostics by vm.diagnostics.collectAsStateWithLifecycle()
        SettingsDialog(
            prefs = prefs,
            connected = activeConvId != null,
            diagnostics = diagnostics,
            onDisconnect = { vm.disconnect() },
            onDismiss = { showSettings = false },
        )
    }
}

private fun chatRoute(convId: String): String = ROUTE_CHAT + "/" + Uri.encode(convId)
