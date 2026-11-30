package com.lanchat.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * 后台保活的系统级补救（D-023）。
 *
 * 事实：**没有任何 API 能让 App 保证在国产 ROM 上后台常驻**。前台服务 + Wi-Fi/CPU 锁能解决
 * 原生 Android 的 Doze 与射频休眠，但小米/华为/OPPO/vivo 还有自己的电池管控，需要用户手动放行。
 *
 * 这个工具类只做两件事：检测是否已豁免、给出一条能跳到设置页的路。不假装能自动解决。
 */
object BatteryOptimization {

    /** 是否已加入电池优化白名单（原生 API，国产 ROM 不一定认）。 */
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return power.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * 跳转电池优化设置。优先用系统标准页；失败则退到应用详情页。
     * 国产 ROM 的"自启动"/"后台运行"权限页各不相同，这里不硬编码各家 Activity，
     * 统一退到详情页让用户自己找。
     */
    fun openSettings(context: Context) {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:" + context.packageName))
        if (runCatching { context.startActivity(direct) }.isSuccess) return

        val appDetails = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        )
        runCatching { context.startActivity(appDetails) }
    }

    /**
     * 是否可能是"国产 ROM 需要额外白名单"的机型。
     * 只用于决定是否显示提示，不做任何自动化处置。
     */
    fun mayNeedManualAllowlist(): Boolean {
        val brand = (Build.BRAND ?: "").lowercase()
        val manufacturer = (Build.MANUFACTURER ?: "").lowercase()
        val vendors = listOf("xiaomi", "redmi", "huawei", "honor", "oppo", "vivo", "oneplus", "realme", "meizu", "samsung")
        return vendors.any { brand.contains(it) || manufacturer.contains(it) }
    }
}
