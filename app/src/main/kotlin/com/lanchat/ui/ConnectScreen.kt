package com.lanchat.ui

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lanchat.ui.components.ErrorSurface
import com.lanchat.ui.model.HistoryPeerUi
import com.lanchat.ui.theme.BrandBlue
import com.lanchat.ui.theme.HairLine
import com.lanchat.ui.theme.ScreenBg
import com.lanchat.ui.theme.SurfaceWhite
import com.lanchat.ui.theme.TextMuted
import com.lanchat.ui.theme.TextPrimary
import com.lanchat.ui.theme.TextSecondary
import com.lanchat.util.QrCode

/**
 * 新建会话（UI 原型第 4 屏）。
 *
 * 连接方式按「省力程度」排序：扫码 → 历史对端 → 手输。
 * 端口对普通用户没有意义（两台设备默认同端口），界面上只显示 IP；
 * 输入框接受任意脏文本，靠 [com.lanchat.util.Endpoint.parseLenient] 捞出地址。
 */
@Composable
fun ConnectScreen(
    localAddress: String,
    localQrPayload: String,
    addressInput: String,
    error: String?,
    history: List<HistoryPeerUi> = emptyList(),
    connecting: Boolean = false,
    onAddressChange: (String) -> Unit,
    onConnect: () -> Unit,
    onBack: () -> Unit,
    onForgetHistory: (String) -> Unit = {},
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    // 二维码生成有一定开销（编码 + 位图），只在地址变化时重算。
    val qrBitmap = remember(localQrPayload) { QrCode.encode(localQrPayload) }

    Column(Modifier.fillMaxSize().background(ScreenBg)) {
        Row(
            Modifier.fillMaxWidth().height(54.dp).background(SurfaceWhite).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = TextPrimary)
            }
            Text("新建会话", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        }

        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            // ---------------- 我的地址 + 二维码 ----------------
            Text("让对方扫这个码", fontSize = 11.sp, color = TextSecondary)
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SurfaceWhite)
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (qrBitmap != null) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "本机地址二维码",
                        modifier = Modifier
                            .size(104.dp)
                            .clip(RoundedCornerShape(6.dp)),
                    )
                    Spacer(Modifier.size(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text("我的地址", fontSize = 10.5.sp, color = TextMuted)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        localAddress.substringBefore(':'),
                        fontSize = 15.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF1A3F7A),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row {
                        Text(
                            "复制链接",
                            fontSize = 11.sp,
                            color = BrandBlue,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clickable {
                                    clipboard.setText(AnnotatedString(localAddress))
                                    Toast.makeText(context, "已复制地址", Toast.LENGTH_SHORT).show()
                                }
                                .padding(end = 14.dp, top = 2.dp, bottom = 2.dp),
                        )
                        Text(
                            "微信发给对方",
                            fontSize = 11.sp,
                            color = TextMuted,
                            modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
                        )
                    }
                }
            }

            // ---------------- 历史对端 ----------------
            if (history.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Text("最近连接过", fontSize = 11.sp, color = TextSecondary)
                Spacer(Modifier.height(6.dp))
                history.forEach { peer ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(SurfaceWhite)
                            .clickable { onAddressChange(peer.address) }
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                peer.name,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TextPrimary,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                peer.address.substringBefore(':'),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = TextMuted,
                            )
                        }
                        Text(
                            "忘记",
                            fontSize = 10.5.sp,
                            color = TextMuted,
                            modifier = Modifier
                                .clickable { onForgetHistory(peer.id) }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }

            // ---------------- 对方地址 ----------------
            Spacer(Modifier.height(20.dp))
            Text("对方的地址", fontSize = 11.sp, color = TextSecondary)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = addressInput,
                onValueChange = onAddressChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    Text("粘贴对方发来的地址，或直接扫上面的码", fontSize = 13.sp, color = Color(0xFF9AA2B1))
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                shape = RoundedCornerShape(10.dp),
                isError = error != null,
            )
            if (error != null) {
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(ErrorSurface)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    Text(error, fontSize = 11.sp, color = Color(0xFFB3261E))
                }
            }

            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onConnect,
                enabled = !connecting,
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(11.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
            ) {
                Text(
                    if (connecting) "连接中…" else "连接",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Spacer(Modifier.height(16.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(SurfaceWhite)
                    .padding(12.dp),
            ) {
                Text("连接不上？", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = TextSecondary)
                Spacer(Modifier.height(6.dp))
                Text(
                    "两台设备需连同一个 Wi-Fi。若网络开启了「客户端隔离」（校园网、公共热点常见），" +
                        "两台设备将无法互通——此时改用其中一台开热点、另一台连上即可。",
                    fontSize = 11.sp,
                    color = TextMuted,
                    lineHeight = 17.sp,
                )
            }
        }
    }
}
