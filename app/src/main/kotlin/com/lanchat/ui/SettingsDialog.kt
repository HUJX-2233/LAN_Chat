package com.lanchat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lanchat.BuildConfig
import com.lanchat.data.Prefs
import com.lanchat.ui.components.WarnText
import com.lanchat.ui.theme.TextMuted
import com.lanchat.util.BatteryOptimization
import com.lanchat.util.Endpoint

/**
 * 设置：设备名、监听端口、Debug 包的弱网注入。
 * 保存后下次连接生效，避免运行中重建 socket。
 */
@Composable
fun SettingsDialog(
    prefs: Prefs,
    connected: Boolean = false,
    diagnostics: String? = null,
    onDisconnect: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(prefs.deviceName) }
    var portText by remember { mutableStateOf(prefs.localPort.toString()) }
    var dropPercent by remember { mutableIntStateOf(prefs.faultDropPercent) }
    var duplicatePercent by remember { mutableIntStateOf(prefs.faultDuplicatePercent) }
    var error by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    // 未加入电池优化白名单时提示用户手动放行：国产 ROM 的前台服务也会被杀。
    val needsBatteryHint = remember {
        !BatteryOptimization.isIgnoringBatteryOptimizations(context)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置", fontSize = 16.sp) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Text("设备名", fontSize = 11.sp)
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(32) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Text("监听端口", fontSize = 11.sp)
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )

                // 弱网注入只出现在 Debug 包：Release 里 BuildConfig.FAULT_INJECTION 为 false，整块不渲染。
                if (BuildConfig.FAULT_INJECTION) {
                    Spacer(Modifier.height(14.dp))
                    Text("弱网模拟（仅调试包）", fontSize = 11.sp, color = TextMuted)
                    PercentSlider("丢包率", dropPercent) { dropPercent = it }
                    PercentSlider("重复率", duplicatePercent) { duplicatePercent = it }
                    Text(
                        "用于演示「30% 丢包下消息零丢失」；Release 包不会注入。",
                        fontSize = 10.sp,
                        color = TextMuted,
                    )
                }

                // 有活动链路时给出断开入口（R-404：此前只能去系统设置里强停 App）。
                if (connected) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "断开当前连接",
                        fontSize = 12.sp,
                        color = Color(0xFFB3261E),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                onDisconnect()
                                onDismiss()
                            }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                    )
                    Text(
                        "断开后常驻通知消失，消息保留在本地，可随时重新连接。",
                        fontSize = 10.sp,
                        color = TextMuted,
                    )
                }

                // 电池优化提示：国产 ROM 有额外电池管控，前台服务也会被杀。
                if (needsBatteryHint) {
                    Spacer(Modifier.height(12.dp))
                    Text("允许后台运行", fontSize = 11.sp, color = TextMuted)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "关闭电池优化，否则退到后台或息屏后可能收不到消息。点此去设置。",
                        fontSize = 10.sp,
                        color = WarnText,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { BatteryOptimization.openSettings(context) }
                            .padding(vertical = 6.dp),
                    )
                }

                // 链路诊断：真机上"能收不能发"时靠它判断故障在哪个方向。
                if (diagnostics != null) {
                    Spacer(Modifier.height(12.dp))
                    Text("链路诊断", fontSize = 11.sp, color = TextMuted)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        diagnostics,
                        fontSize = 9.5.sp,
                        color = TextMuted,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 13.sp,
                    )
                }

                if (error != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(error!!, fontSize = 11.sp, color = Color(0xFFB3261E))
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    if (BuildConfig.FAULT_INJECTION) {
                        "设备名、端口与弱网设置在下次建立连接时生效。"
                    } else {
                        "设备名与端口在下次建立连接时生效。"
                    },
                    fontSize = 10.sp,
                    color = TextMuted,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (!Endpoint.isValidPort(portText)) {
                    error = "端口需为 1–65535"
                } else {
                    prefs.deviceName = name.ifBlank { prefs.deviceName }
                    prefs.localPort = portText.toInt()
                    prefs.faultDropPercent = dropPercent
                    prefs.faultDuplicatePercent = duplicatePercent
                    onDismiss()
                }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun PercentSlider(label: String, value: Int, onChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 10.5.sp, color = TextMuted, modifier = Modifier.width(52.dp))
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.toInt()) },
            valueRange = 0f..100f,
            steps = 19,
            modifier = Modifier.weight(1f),
        )
        Text(value.toString() + "%", fontSize = 10.5.sp, color = TextMuted, modifier = Modifier.width(38.dp))
    }
}
