package com.lanchat.data

import android.content.Context
import android.os.Build
import java.util.UUID

/** 轻量设置：设备身份、本机端口、最近一次对端地址（手输 IP 为主，design.md D1）。 */
class Prefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("lanchat", Context.MODE_PRIVATE)

    val deviceId: String by lazy {
        sp.getString(KEY_DEVICE_ID, null) ?: UUID.randomUUID().toString().also {
            sp.edit().putString(KEY_DEVICE_ID, it).apply()
        }
    }

    var deviceName: String
        get() = sp.getString(KEY_DEVICE_NAME, null) ?: defaultName()
        set(value) = sp.edit().putString(KEY_DEVICE_NAME, value.take(32)).apply()

    var localPort: Int
        get() = sp.getInt(KEY_LOCAL_PORT, 50001)
        set(value) = sp.edit().putInt(KEY_LOCAL_PORT, value).apply()

    var peerHost: String
        get() = sp.getString(KEY_PEER_HOST, "") ?: ""
        set(value) = sp.edit().putString(KEY_PEER_HOST, value).apply()

    var peerPort: Int
        get() = sp.getInt(KEY_PEER_PORT, 50001)
        set(value) = sp.edit().putInt(KEY_PEER_PORT, value).apply()

    var peerName: String
        get() = sp.getString(KEY_PEER_NAME, "") ?: ""
        set(value) = sp.edit().putString(KEY_PEER_NAME, value).apply()

    /**
     * 清除"上次对端"记录。删除会话时必须调用：否则下次冷启动 `restoreLastConnection()`
     * 会按旧地址把刚删掉的会话原样建回来。
     */
    fun clearLastPeer() {
        sp.edit()
            .remove(KEY_PEER_HOST)
            .remove(KEY_PEER_PORT)
            .remove(KEY_PEER_NAME)
            .apply()
    }

    /**
     * 调试用弱网丢包率（0..100）。仅在 Debug 包生效（BuildConfig.FAULT_INJECTION），
     * Release 包里读写这个值也不会真的注入丢包。
     */
    var faultDropPercent: Int
        get() = sp.getInt(KEY_FAULT_DROP, 0)
        set(value) = sp.edit().putInt(KEY_FAULT_DROP, value.coerceIn(0, 100)).apply()

    /** 调试用弱网重复率（0..100），同样只在 Debug 包生效。 */
    var faultDuplicatePercent: Int
        get() = sp.getInt(KEY_FAULT_DUPLICATE, 0)
        set(value) = sp.edit().putInt(KEY_FAULT_DUPLICATE, value.coerceIn(0, 100)).apply()

    private fun defaultName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return if (model.isEmpty()) "我的设备" else model.take(24)
    }

    companion object {
        fun conversationId(host: String, port: Int): String = "peer@" + host + ":" + port

        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_LOCAL_PORT = "local_port"
        private const val KEY_PEER_HOST = "peer_host"
        private const val KEY_PEER_PORT = "peer_port"
        private const val KEY_PEER_NAME = "peer_name"
        private const val KEY_FAULT_DROP = "fault_drop_percent"
        private const val KEY_FAULT_DUPLICATE = "fault_duplicate_percent"
    }
}
