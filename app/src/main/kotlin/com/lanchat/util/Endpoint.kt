package com.lanchat.util

/**
 * 地址解析与校验（F-01：非法 IP / 空端口必须给提示，不崩溃）。
 *
 * 输入来源有三种，都要能吃下：
 * 1. 手输：`192.168.1.45:50001`
 * 2. 粘贴：微信/备忘录里复制来的，可能带空格、换行、前后杂字
 * 3. 扫码：二维码内容同样走这里
 *
 * 容错策略是「尽量从脏输入里捞出可用的 IP:端口」，而不是要求用户自己删干净。
 */
object Endpoint {

    data class Parsed(val host: String, val port: Int) {
        override fun toString(): String = host + ":" + port
    }

    /** IPv4 正则：放在字符串里全局搜，能从一段文字里捞出 IP。 */
    private val IPV4 = Regex("""\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\b""")

    fun parse(raw: String): Parsed? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val separator = text.lastIndexOf(':')
        if (separator <= 0 || separator == text.length - 1) return null
        val host = text.substring(0, separator).trim()
        val portText = text.substring(separator + 1).trim()
        if (!isValidIpv4(host)) return null
        val port = portText.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        return Parsed(host, port)
    }

    /**
     * 宽松解析：从任意文本里提取第一个 `IP:端口`。
     *
     * 用于粘贴与扫码——对端可能把地址夹在「我的地址是 192.168.1.5:50001，你连一下」里。
     * 找不到端口时按 [defaultPort] 补齐（端口对普通用户没有意义，两台设备通常同端口）。
     */
    fun parseLenient(raw: String, defaultPort: Int = 50001): Parsed? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        // 先按严格格式试一次，避免正则误判。
        parse(text)?.let { return it }

        val match = IPV4.find(text) ?: return null
        val host = match.value
        if (!isValidIpv4(host)) return null
        // 端口取 IP 后面紧邻的 ":数字"；没有就用默认端口。
        val after = text.substring(match.range.last + 1)
        val port = Regex("""^\s*:\s*(\d{1,5})""").find(after)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it in 1..65535 }
            ?: defaultPort
        return Parsed(host, port)
    }

    fun isValidIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all(Char::isDigit) &&
                part.toIntOrNull()?.let { it in 0..255 } == true
        }
    }

    fun isValidPort(value: String): Boolean = value.toIntOrNull()?.let { it in 1..65535 } == true
}
