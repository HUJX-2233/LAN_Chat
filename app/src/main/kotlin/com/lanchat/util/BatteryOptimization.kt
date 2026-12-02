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
     * 跳转电池优化设置。
     *
     * 三级回退，逐级放宽权限要求：
     * 1. `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` —— 直接弹本应用的豁免对话框，
     *    **需要 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 权限**；本项目不申请该权限
     *    （Google Play 对其有使用限制，课程侧载虽可用，但没必要为一个增强项引入权限），
     *    因此这一步在真机上会抛 `SecurityException`，属于预期内的快速失败；
     * 2. `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` —— 打开系统白名单列表页，
     *    **不需要任何权限**，用户自己在列表里找到本应用；
     * 3. 应用详情页 —— 少数 ROM 连列表页都没有时兜底。
     *
     * 注意：国产 ROM 的"自启动"/"后台运行"权限页各不相同，这里不硬编码各家 Activity。
     */
    fun openSettings(context: Context) {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:" + context.packageName))
        if (runCatching { context.startActivity(direct) }.isSuccess) return

        // 不需要权限的列表页：这是本应用在当前权限清单下唯一能稳定到达的入口。
        val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        if (runCatching { context.startActivity(list) }.isSuccess) return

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
