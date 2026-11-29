package com.lanchat.ui

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lanchat.data.Prefs
import com.lanchat.ui.demo.DemoState
import com.lanchat.ui.model.ChatHeaderUi
import com.lanchat.util.NetworkInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ROUTE_LIST = "conversations"
private const val ROUTE_CONNECT = "connect"
private const val ROUTE_CHAT = "chat"

/**
 * 应用内导航：会话列表 ↔ 聊天页 ↔ 新建会话。
 * W1 用 DemoState 假数据；W2 起换成真实 ViewModel。
 */
@Composable
fun LanChatRoot() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val demo = remember(scope) { DemoState(scope) }
    val prefs = remember { Prefs(context) }
    val nav = rememberNavController()

    var localIp by remember { mutableStateOf<String?>(null) }
    var showSettings by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        localIp = withContext(Dispatchers.IO) { NetworkInfo.localIpv4(context) }
    }
    val localAddress = (localIp ?: "未连接局域网") + ":" + prefs.localPort

    NavHost(navController = nav, startDestination = ROUTE_LIST) {
        composable(ROUTE_LIST) {
            ConversationListScreen(
                conversations = demo.conversations,
                localAddress = localAddress,
                onOpen = { nav.navigate(ROUTE_CHAT + "/" + Uri.encode(it)) },
                onNewConversation = { nav.navigate(ROUTE_CONNECT) },
                onSettings = { showSettings = true },
            )
        }
        composable(
            route = ROUTE_CHAT + "/{convId}",
            arguments = listOf(navArgument("convId") { type = NavType.StringType }),
        ) { entry ->
            val convId = entry.arguments?.getString("convId") ?: DemoState.peerId
            ChatScreen(
                header = ChatHeaderUi(
                    peerName = demo.peerName,
                    peerAddress = demo.peerAddress,
                    online = demo.online,
                ),
                messages = demo.messages(convId),
                onBack = { nav.popBackStack() },
                onSend = { demo.send(convId, it) },
            )
        }
        composable(ROUTE_CONNECT) {
            ConnectScreen(
                localAddress = localAddress,
                addressInput = demo.connectInput,
                error = demo.connectError,
                onAddressChange = {
                    demo.connectInput = it
                    demo.connectError = null
                },
                onConnect = {
                    if (demo.connect()) {
                        nav.popBackStack()
                        nav.navigate(ROUTE_CHAT + "/" + Uri.encode("peer@" + demo.peerAddress))
                    }
                },
                onBack = { nav.popBackStack() },
            )
        }
    }

    if (showSettings) {
        SettingsDialog(prefs = prefs, onDismiss = { showSettings = false })
    }
}
