package com.lanchat.protocol.transport

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException

/**
 * 原生 UDP 实现（design.md D2）：双方各固定 bind 自身端口，发包复用同一 socket、不 connect，
 * 端口天然对称，无需 client/server 角色。
 *
 * 构造时绑定端口，端口被占用会抛 [java.net.BindException]，由调用方提示（F-02）。
 * 纯 JVM 实现，放在 :protocol 便于集成测试与本机双端点演示（见 implementation-log I-04）。
 */
class UdpTransport private constructor(
    private val socket: DatagramSocket,
    private val faultInjector: FaultInjector?,
    parentScope: CoroutineScope,
    /**
     * 发送/收包异常的诊断出口。UDP 语义要求不把异常抛给上层（由重传补偿），
     * 但**必须能被观测到**——否则真机上一旦发包失败，界面只会显示"一直待重发"，
     * 没有任何线索（D-022 的教训）。
     */
    private val onError: ((String) -> Unit)? = null,
) : Transport {

    /** 发送统计，供诊断面板展示"到底发出去了没"。 */
    private val sentPackets = java.util.concurrent.atomic.AtomicLong()
    private val sendFailures = java.util.concurrent.atomic.AtomicLong()
    private val receivedPackets = java.util.concurrent.atomic.AtomicLong()

    fun stats(): String = "已发送=" + sentPackets.get() +
        " 发送失败=" + sendFailures.get() +
        " 已接收=" + receivedPackets.get()


    private val job = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + job)
    private val _incoming = MutableSharedFlow<Datagram>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val addressCache = java.util.concurrent.ConcurrentHashMap<String, java.net.InetAddress>()

    override val localPort: Int = socket.localPort

    override val incoming: Flow<Datagram> = _incoming

    init {
        scope.launch(Dispatchers.IO) { receiveLoop() }
    }

    override suspend fun send(bytes: ByteArray, host: String, port: Int) {
        val injector = faultInjector
        if (injector != null) {
            if (injector.shouldDrop()) return
            if (injector.extraDelayMs > 0) delay(injector.extraDelayMs)
        }
        try {
            val address = addressCache.getOrPut(host) { java.net.InetAddress.getByName(host) }
            socket.send(DatagramPacket(bytes, bytes.size, address, port))
            sentPackets.incrementAndGet()
            if (injector?.shouldDuplicate() == true) {
                socket.send(DatagramPacket(bytes, bytes.size, address, port))
                sentPackets.incrementAndGet()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // UDP 尽力而为：仍不抛给协议层，但必须记账并上报，否则真机上无从排查。
            sendFailures.incrementAndGet()
            onError?.invoke("send 失败 " + host + ":" + port + " " + e.javaClass.simpleName + ": " + e.message)
        }
    }

    override fun close() {
        job.cancel()
        try {
            socket.close()
        } catch (_: Exception) {
            // 幂等关闭
        }
    }

    private suspend fun receiveLoop() {
        val buffer = ByteArray(2048)
        while (scope.isActive) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val copy = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
                receivedPackets.incrementAndGet()
                _incoming.tryEmit(
                    Datagram(
                        bytes = copy,
                        host = packet.address?.hostAddress.orEmpty(),
                        port = packet.port,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: SocketException) {
                if (socket.isClosed) return
                // 非关闭原因的错误（如瞬时资源不足）退避一下，避免 receive 立刻失败导致忙等。
                delay(50)
            } catch (e: Exception) {
                // 单个坏包不终止收包循环，但要上报，否则真机上"收不到"无从排查。
                onError?.invoke("receive 失败 " + e.javaClass.simpleName + ": " + e.message)
            }
        }
    }

    companion object {
        /**
         * 绑定本机端口。[port] 传 0 表示随机端口（测试用）。
         *
         * @throws java.net.BindException 端口已被占用
         */
        fun open(
            port: Int,
            faultInjector: FaultInjector? = null,
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            reuseAddress: Boolean = false,
            onError: ((String) -> Unit)? = null,
        ): UdpTransport {
            val socket = DatagramSocket(null)
            // 默认不开 SO_REUSEADDR：UDP 下它允许两个 socket 绑同一端口并静默抢包，
            // 端口占用就抛不出 BindException，F-02"端口被占用要提示"会失效。
            socket.reuseAddress = reuseAddress
            socket.bind(InetSocketAddress(port))
            socket.receiveBufferSize = 64 * 1024
            return UdpTransport(socket, faultInjector, scope, onError)
        }
    }
}
