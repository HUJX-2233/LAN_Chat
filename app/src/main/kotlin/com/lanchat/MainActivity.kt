package com.lanchat

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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
            notificationGranted = granted
        }

    /**
     * 通知权限当前是否可用。三态语义由"是否弹过窗"与"是否授予"共同表达，
     * 每次 onResume 重算，用户去系统设置里打开后回来横幅会消失（R-402）。
     */
    private var notificationGranted by mutableStateOf(true)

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
                    LanChatRoot(
                        notificationDenied = !notificationGranted,
                        onOpenNotificationSettings = ::openNotificationSettings,
                    )
                }
            }
        }
        requestNotificationPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        // 用户可能刚从系统设置里改完权限回来：重算一次，否则横幅会一直停在错误状态。
        notificationGranted = notificationPermissionGranted()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            notificationGranted = true
            return
        }
        notificationGranted = notificationPermissionGranted()
        if (!notificationGranted) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun notificationPermissionGranted(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * 跳系统通知设置。Android 的通知权限被拒两次后不再弹系统对话框，
     * 这里必须给用户一条能自己救回来的路（R-402）。
     */
    private fun openNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        runCatching { startActivity(intent) }
            .onFailure {
                // 少数 ROM 没有这个页面，退回应用详情页。
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
                )
            }
    }
}
