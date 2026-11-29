package com.lanchat.service

import com.lanchat.link.EngineStatus

/**
 * 前台服务通知文案的状态映射。
 *
 * 抽成纯函数是为了能在 JVM 上回归（M4 的其余部分依赖通知栏与锁屏，只能人工验证）：
 * 文案必须与链路真实状态一致，不能在"对方离线"时还写"即时送达"。
 */
object ServiceStatusText {

    fun of(status: EngineStatus, online: Boolean, convId: String?): String = when {
        status is EngineStatus.Error -> "链路异常：" + status.message
        convId == null -> "等待连接"
        online -> "已连接，消息即时送达"
        else -> "对方离线，消息将在其上线后自动补发"
    }
}
