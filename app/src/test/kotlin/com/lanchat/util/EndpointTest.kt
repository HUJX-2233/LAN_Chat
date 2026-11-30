package com.lanchat.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-01：非法 IP / 空端口必须被拒绝，UI 才能给出提示且不崩溃。 */
class EndpointTest {

    @Test
    fun 合法地址可解析() {
        val parsed = Endpoint.parse(" 192.168.1.45:50001 ")
        assertEquals("192.168.1.45", parsed!!.host)
        assertEquals(50001, parsed.port)
        assertEquals("192.168.1.45:50001", parsed.toString())
    }

    @Test
    fun 非法地址全部返回null() {
        listOf(
            "",
            "   ",
            "192.168.1.45",
            "192.168.1.45:",
            ":50001",
            "192.168.1.45:0",
            "192.168.1.45:65536",
            "192.168.1.45:abc",
            "999.1.1.1:50001",
            "192.168.1:50001",
            "192.168.1.45.6:50001",
            "a.b.c.d:50001",
            "192.168.1.45:50001:extra",
        ).forEach { raw ->
            assertNull("应拒绝: " + raw, Endpoint.parse(raw))
        }
    }

    @Test
    fun ipv4与端口校验() {
        assertTrue(Endpoint.isValidIpv4("0.0.0.0"))
        assertTrue(Endpoint.isValidIpv4("255.255.255.255"))
        assertFalse(Endpoint.isValidIpv4("256.0.0.1"))
        assertFalse(Endpoint.isValidIpv4("1.2.3"))
        assertFalse(Endpoint.isValidIpv4("1.2.3.4.5"))
        assertFalse(Endpoint.isValidIpv4("01..2.3"))
        assertTrue(Endpoint.isValidPort("1"))
        assertTrue(Endpoint.isValidPort("65535"))
        assertFalse(Endpoint.isValidPort("0"))
        assertFalse(Endpoint.isValidPort("65536"))
    }

    // ---------------------------------------------------------- 宽松解析（粘贴/扫码）

    @Test
    fun 宽松解析能从整句里捞出地址() {
        val cases = listOf(
            "192.168.1.45:50001" to "192.168.1.45:50001",
            "  192.168.1.45:50001  " to "192.168.1.45:50001",
            "我的地址是 192.168.1.45:50001，你连一下" to "192.168.1.45:50001",
            "地址\n192.168.1.45:50001\n" to "192.168.1.45:50001",
            "[链接] 192.168.1.45:50001 复制打开" to "192.168.1.45:50001",
        )
        cases.forEach { (input, expected) ->
            assertEquals("输入: " + input, expected, Endpoint.parseLenient(input)?.toString())
        }
    }

    @Test
    fun 只有IP时用默认端口补齐() {
        assertEquals("192.168.1.45:50001", Endpoint.parseLenient("192.168.1.45")?.toString())
        assertEquals(
            "192.168.1.45:50002",
            Endpoint.parseLenient("对方 IP：192.168.1.45", defaultPort = 50002)?.toString(),
        )
    }

    @Test
    fun 宽松解析不会把非法IP当成地址() {
        assertNull("无 IP", Endpoint.parseLenient("对方不在线"))
        assertNull("非法段", Endpoint.parseLenient("999.1.1.1:50001"))
        assertNull("空串", Endpoint.parseLenient("   "))
    }

    @Test
    fun 宽松解析遇到非法端口时退回默认端口() {
        // 端口 99999 越界：宁可退回默认端口，也不要直接失败——
        // 两台设备用同一端口的场景占绝大多数。
        assertEquals("192.168.1.45:50001", Endpoint.parseLenient("192.168.1.45:99999")?.toString())
    }
}
