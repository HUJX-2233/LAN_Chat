package com.lanchat.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp

// 取自 docs/ui-demo.html 的配色：浅底、蓝色主色、四态用色区分。
val BrandBlue = Color(0xFF1A73E8)
val BrandBlueDark = Color(0xFF1557B0)
val ScreenBg = Color(0xFFF7F8FB)
val SurfaceWhite = Color(0xFFFFFFFF)
val HairLine = Color(0xFFE9ECF2)
val TextPrimary = Color(0xFF14181F)
val TextSecondary = Color(0xFF5A6479)
val TextMuted = Color(0xFF8A93A3)
val StatusOk = Color(0xFF22A06B)
val StatusWarn = Color(0xFFE8930C)
val StatusBad = Color(0xFFD93A3A)
val BubbleIn = Color(0xFFFFFFFF)
val BubbleOut = Color(0xFF1A73E8)
val BubbleOutText = Color(0xFFFFFFFF)
val AvatarBlue = Color(0xFF3F6FD4)
val AvatarOrange = Color(0xFFD9813A)
val AvatarGreen = Color(0xFF2E8B62)

private val LanChatColors = lightColorScheme(
    primary = BrandBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE7EFFC),
    onPrimaryContainer = Color(0xFF12305C),
    secondary = StatusOk,
    background = ScreenBg,
    onBackground = TextPrimary,
    surface = SurfaceWhite,
    onSurface = TextPrimary,
    surfaceVariant = Color(0xFFF1F4F9),
    onSurfaceVariant = TextSecondary,
    outline = HairLine,
    error = StatusBad,
)

private val LanChatTypography = Typography(
    titleLarge = TextStyle(fontSize = 19.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
    labelSmall = TextStyle(fontSize = 10.sp),
)

@Composable
fun LanChatTheme(content: @Composable () -> Unit) {
    // 原型只做浅色主题：深色主题列入 P2 扩展方向。
    @Suppress("UNUSED_EXPRESSION")
    isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = LanChatColors,
        typography = LanChatTypography,
        content = content,
    )
}
