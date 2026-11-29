package com.lanchat.protocol.transport

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.BindException

/**
 * F-02 的底层保证（review R-002）：端口被占用必须抛 BindException，
 * 否则 UI 的"端口被占用"提示是死代码，两个 socket 会静默抢包。
 */
class UdpTransportTest {

    @Test(timeout = 10_000)
    fun 同一端口第二次绑定抛出BindException(): Unit = runBlocking {
        val first = UdpTransport.open(port = 0)
        try {
            val port = first.localPort
            assertThrows(BindException::class.java) {
                UdpTransport.open(port = port)
            }
        } finally {
            first.close()
        }
    }

    @Test(timeout = 10_000)
    fun 关闭后可重新绑定同一端口(): Unit = runBlocking {
        val first = UdpTransport.open(port = 0)
        val port = first.localPort
        first.close()
        val second = UdpTransport.open(port = port)
        try {
            org.junit.Assert.assertEquals(port, second.localPort)
        } finally {
            second.close()
        }
    }
}
