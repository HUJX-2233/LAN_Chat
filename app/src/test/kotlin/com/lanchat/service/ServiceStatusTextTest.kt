package com.lanchat.service

import com.lanchat.link.EngineStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** M4：前台服务通知文案必须跟随链路真实状态（D-01 / D-05 的可回归部分）。 */
class ServiceStatusTextTest {

    @Test
    fun 未连接时提示等待连接() {
        assertEquals("等待连接", ServiceStatusText.of(EngineStatus.Idle, online = false, convId = null))
    }

    @Test
    fun 在线时提示即时送达() {
        val text = ServiceStatusText.of(EngineStatus.Connected, online = true, convId = "peer@10.0.2.2:50002")
        assertEquals("已连接，消息即时送达", text)
    }

    @Test
    fun 对方离线时不得声称即时送达() {
        val text = ServiceStatusText.of(EngineStatus.Connected, online = false, convId = "peer@10.0.2.2:50002")
        assertTrue("离线文案应说明会自动补发", text.contains("自动补发"))
        assertTrue("不得在离线时声称即时送达", !text.contains("即时送达"))
    }

    @Test
    fun 链路异常时通知里带出原因() {
        val text = ServiceStatusText.of(EngineStatus.Error("端口被占用"), online = false, convId = null)
        assertEquals("链路异常：端口被占用", text)
    }
}
