package com.lanchat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.ui.Modifier
import com.lanchat.ui.LanChatRoot
import com.lanchat.ui.theme.LanChatTheme
import com.lanchat.ui.theme.SurfaceWhite

class MainActivity : ComponentActivity() {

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
                    LanChatRoot()
                }
            }
        }
    }
}
