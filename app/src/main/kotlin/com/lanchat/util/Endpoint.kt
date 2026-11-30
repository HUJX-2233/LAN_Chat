package com.lanchat.util

/** 手输地址 "IP:端口" 的解析与校验（F-01：非法 IP / 空端口必须给提示，不崩溃）。 */
object Endpoint {

    data class Parsed(val host: String, val port: Int) {
        override fun toString(): String = host + ":" + port
    }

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
