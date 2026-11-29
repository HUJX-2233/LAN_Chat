package com.lanchat.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lanchat.ui.components.ErrorSurface
import com.lanchat.ui.theme.BrandBlue
import com.lanchat.ui.theme.HairLine
import com.lanchat.ui.theme.ScreenBg
import com.lanchat.ui.theme.SurfaceWhite
import com.lanchat.ui.theme.TextMuted
import com.lanchat.ui.theme.TextPrimary
import com.lanchat.ui.theme.TextSecondary

/**
 * 新建会话（UI 原型第 4 屏）：展示本机地址 + 手输对端地址。
 * 二维码扫描为 P1，W5 实现（T5.2），此处不放不可用的假按钮。
 */
@Composable
fun ConnectScreen(
    localAddress: String,
    addressInput: String,
    error: String?,
    connecting: Boolean = false,
    onAddressChange: (String) -> Unit,
    onConnect: () -> Unit,
    onBack: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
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

        Column(Modifier.padding(16.dp)) {
            Text("我的地址（给对方看）", fontSize = 11.sp, color = TextSecondary)
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFFEEF2FB))
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    localAddress,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF1A3F7A),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "复制",
                    fontSize = 11.sp,
                    color = BrandBlue,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable {
                        clipboard.setText(AnnotatedString(localAddress))
                        Toast.makeText(context, "已复制本机地址", Toast.LENGTH_SHORT).show()
                    },
                )
            }

            Spacer(Modifier.height(22.dp))
            Text("对方的地址", fontSize = 11.sp, color = TextSecondary)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = addressInput,
                onValueChange = onAddressChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("192.168.1.45:50001", fontSize = 14.sp, color = Color(0xFF9AA2B1)) },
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

            Spacer(Modifier.height(18.dp))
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

            Spacer(Modifier.height(18.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(SurfaceWhite)
                    .padding(12.dp),
            ) {
                Text("连接前提", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = TextSecondary)
                Spacer(Modifier.height(6.dp))
                Text(
                    "两台设备需连同一个局域网。若所在网络开启了「客户端隔离」（校园网、公共热点常见），两台设备将无法直接互通，请改用手机热点。",
                    fontSize = 11.sp,
                    color = TextMuted,
                    lineHeight = 17.sp,
                )
            }
        }
    }
}
