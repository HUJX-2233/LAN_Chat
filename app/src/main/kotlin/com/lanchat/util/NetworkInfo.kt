package com.lanchat.util

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

/**
 * 读取本机局域网 IPv4 地址。优先网卡枚举（不需要运行时权限），失败再退回 ConnectivityManager。
 */
object NetworkInfo {

    private const val TAG = "LANChat/Net"

    fun localIpv4(context: Context): String? =
        runCatching { fromInterfaces() }
            .onFailure { Log.w(TAG, "枚举网卡失败: " + it.message) }
            .getOrNull()
            ?: runCatching { fromConnectivity(context) }
                .onFailure { Log.w(TAG, "读取链路地址失败: " + it.message) }
                .getOrNull()

    private fun fromInterfaces(): String? {
        val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
        for (nic in interfaces) {
            if (!nic.isUp || nic.isLoopback) continue
            val addresses = Collections.list(nic.inetAddresses)
            for (address in addresses) {
                if (address is Inet4Address && address.isSiteLocalAddress) {
                    Log.i(TAG, "网卡 " + nic.name + " 地址 " + address.hostAddress)
                    return address.hostAddress
                }
            }
        }
        Log.w(TAG, "没有找到局域网 IPv4 地址")
        return null
    }

    private fun fromConnectivity(context: Context): String? {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val network = manager.activeNetwork ?: return null
        val properties = manager.getLinkProperties(network) ?: return null
        return properties.linkAddresses
            .map { it.address }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
            ?.also { Log.i(TAG, "ConnectivityManager 地址 " + it) }
    }
}
