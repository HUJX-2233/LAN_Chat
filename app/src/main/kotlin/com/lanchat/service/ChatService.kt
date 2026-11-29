package com.lanchat.service

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log

/**
 * 前台服务承载连接与心跳（W4 实现）。当前只有骨架，保证清单可解析。
 */
class ChatService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "onStartCommand")
        return START_STICKY
    }

    override fun onDestroy() {
        Log.i(TAG, "onDestroy")
        super.onDestroy()
    }

    companion object {
        const val TAG = "LANChat/Service"
    }
}
