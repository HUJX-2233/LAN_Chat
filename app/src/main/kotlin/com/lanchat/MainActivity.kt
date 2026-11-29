package com.lanchat

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.lanchat.ui.LanChatRoot
import com.lanchat.ui.theme.LanChatTheme
import com.lanchat.ui.theme.SurfaceWhite

class MainActivity : ComponentActivity() {

    /** 通知权限被拒绝时只降级（服务照跑，只是通知栏看不见），不阻塞使用（D-05 / G-01）。 */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notifyPermissionResult(granted)
        }

    // 必须是 Compose 可观察状态，否则权限回调后提示条不会重组出来。
    private var permissionDenied by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 15 强制 edge-to-edge；统一处理后再用 systemBarsPadding 让内容避开状态栏与手势条。
        enableEdgeToEdge()
        setContent {
            LanChatTheme {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(SurfaceWhite)
                        .systemBarsPadding(),
                ) {
                    LanChatRoot(notificationDenied = permissionDenied)
                }
            }
        }
        requestNotificationPermissionIfNeeded()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun notifyPermissionResult(granted: Boolean) {
        permissionDenied = !granted
        if (!granted) {
            android.util.Log.i(
                "LANChat/Service",
                "未授予通知权限：前台服务照常运行，但通知栏不可见（降级路径）",
            )
        }
    }
}
