package com.lanchat.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lanchat.data.Prefs
import com.lanchat.ui.components.ErrorSurface
import com.lanchat.util.Endpoint

/** 设置：设备名与监听端口。保存后下次连接生效，避免运行中重建 socket。 */
@Composable
fun SettingsDialog(prefs: Prefs, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(prefs.deviceName) }
    var portText by remember { mutableStateOf(prefs.localPort.toString()) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置", fontSize = 16.sp) },
        text = {
            Column(Modifier.fillMaxWidth()) {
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
                if (error != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(error!!, fontSize = 11.sp, color = androidx.compose.ui.graphics.Color(0xFFB3261E))
                }
                Spacer(Modifier.height(8.dp))
                Text("设备名与端口在下次建立连接时生效。", fontSize = 10.sp, color = com.lanchat.ui.theme.TextMuted)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (!Endpoint.isValidPort(portText)) {
                    error = "端口需为 1–65535"
                } else {
                    prefs.deviceName = name.ifBlank { prefs.deviceName }
                    prefs.localPort = portText.toInt()
                    onDismiss()
                }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
