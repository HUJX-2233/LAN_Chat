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
}
