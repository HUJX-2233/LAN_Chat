package com.lanchat.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lanchat.LanChatApp
import com.lanchat.MainActivity
import com.lanchat.R
import com.lanchat.link.ChatController
import com.lanchat.link.EngineStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 前台服务：把进程钉在前台服务状态，并持有 Wi-Fi 与 CPU 锁（D-023）。
 *
 * 为什么需要三样东西：
 * 1. **前台服务** —— 防进程被系统回收；
 * 2. **WifiLock（WIFI_MODE_FULL_HIGH_PERF）** —— 防 Wi-Fi 射频休眠。只有前台服务不够：
 *    息屏/后台一段时间后系统会关掉 Wi-Fi 射频省电，此时**UDP 包根本进不来**，
 *    表现为"App 还活着、通知还在，但收不到消息"；
 * 3. **PARTIAL_WAKE_LOCK** —— 防 CPU 休眠导致收包线程不被调度。
 *
 * 三把锁必须成对释放，否则会显著耗电。服务停止即释放。
 */
class ChatService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observeJob: Job? = null
    private var controller: ChatController? = null

    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        controller = (application as LanChatApp).graph.controller
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 必须在 5 秒内进入前台，否则系统会抛 ANR/RemoteServiceException。
        startInForeground(statusText())
        Log.i(TAG, "onStartCommand startId=" + startId + " online=" + (controller?.online?.value == true))

        val link = controller
        if (link == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        // 前台服务只防进程被杀；收包还需要 Wi-Fi 射频与 CPU 不睡（D-023）。
        acquireLocks()
        // 进程被系统回收后重启：没有活链路就按上次保存的对端地址恢复，并续传未确认消息。
        if (link.activeConvId.value == null) {
            scope.launch {
                // 冷启动时网络栈常常还没就绪，首次恢复失败是常态，不能因此自杀——
                // 重试若干次后再放弃，否则"开机后一直收不到"就是这么来的。
                var attempt = 0
                while (isActive && attempt < RESTORE_MAX_ATTEMPTS) {
                    attempt++
                    val restored = link.restoreLastConnection()
                    if (restored != null && restored.isSuccess) {
                        Log.i(TAG, "链路已恢复（第 " + attempt + " 次尝试）")
                        return@launch
                    }
                    if (restored == null) {
                        // 没有可恢复的对端（从未连接过）：常驻通知没有意义。
                        Log.i(TAG, "无可恢复的对端地址，停止前台服务")
                        stopSelf()
                        return@launch
                    }
                    Log.w(TAG, "恢复链路失败（第 " + attempt + " 次），稍后重试")
                    delay(RESTORE_RETRY_DELAY_MS)
                }
                Log.w(TAG, "多次恢复失败，停止前台服务")
                stopSelf()
            }
        }
        observeState()
        return START_STICKY
    }

    /**
     * 用户从最近任务划掉 App 时，原生 Android 默认**不**停止服务（`stopWithTask` 默认 false），
     * 但小米/华为/OPPO 等 ROM 会直接杀进程。这里只记日志，不做额外拉起：
     * Android 12+ 从后台启动前台服务会抛 `ForegroundServiceStartNotAllowedException`，
     * 强行拉起只会得到一个被系统拒绝的调用。真正可靠的做法是用户重新打开 App 时恢复链路，
     * 未确认消息由数据库续传（D-023 / D-033）。
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i(TAG, "onTaskRemoved：任务被划掉；能否继续接收取决于 ROM，未确认消息重开 App 后自动补发")
        super.onTaskRemoved(rootIntent)
    }

    private fun acquireLocks() {
        if (wifiLock == null) {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "LANChat:wifi")
            lock?.setReferenceCounted(false)
            runCatching { lock?.acquire() }
                .onSuccess { wifiLock = lock; Log.i(TAG, "已持有 Wi-Fi 高性能锁") }
                .onFailure { Log.w(TAG, "获取 Wi-Fi 锁失败: " + it.message) }
        }
        if (wakeLock == null) {
            val power = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val lock = power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LANChat:cpu")
            lock?.setReferenceCounted(false)
            runCatching { lock?.acquire() }
                .onSuccess { wakeLock = lock; Log.i(TAG, "已持有 CPU 唤醒锁") }
                .onFailure { Log.w(TAG, "获取 CPU 锁失败: " + it.message) }
        }
    }

    private fun releaseLocks() {
        // 释放必须容错：没拿到锁、已被系统回收都要能安全走过。
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wifiLock = null
        wakeLock = null
        Log.i(TAG, "已释放前后台锁")
    }

    override fun onDestroy() {
        Log.i(TAG, "onDestroy")
        observeJob?.cancel()
        scope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    /**
     * 只更新通知文案，**不因链路状态自停**。
     *
     * 关键：不能用"对方离线"或"链路 Idle"当停止条件。聊天场景下对方离线是常态，
     * 服务必须继续跑，才能在对方上线时立刻收到消息并触发补发（D-023）。
     * 服务只在用户主动断开（[stop]）或无可恢复对端时停止。
     */
    private fun observeState() {
        if (observeJob != null) return
        val link = controller ?: return
        observeJob = scope.launch {
            combine(link.status, link.online, link.activeConvId) { status, online, convId ->
                Triple(status, online, convId)
            }.collect { (status, online, convId) ->
                notify(statusText(status, online, convId))
            }
        }
    }

    private fun statusText(
        status: EngineStatus? = controller?.status?.value ?: EngineStatus.Idle,
        online: Boolean = controller?.online?.value == true,
        convId: String? = controller?.activeConvId?.value,
    ): String = ServiceStatusText.of(status ?: EngineStatus.Idle, online, convId)

    private fun startInForeground(text: String) {
        val notification = buildNotification(text)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            // Android 12+ 从非法时机重启会抛 ForegroundServiceStartNotAllowedException，
            // 14+ 缺权限会抛 SecurityException。降级为"后台保活失效"，绝不让服务崩（R-408）。
            Log.w(TAG, "进入前台失败，本次不保活: " + e.javaClass.simpleName + " " + e.message)
            stopSelf()
        }
    }

    private fun notify(text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("局域网聊天正在运行")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "聊天连接", NotificationManager.IMPORTANCE_LOW).apply {
            description = "保持局域网连接与消息补发"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val TAG = "LANChat/Service"
        private const val CHANNEL_ID = "lanchat_link"
        private const val NOTIFICATION_ID = 0x4C43

        /** 冷启动恢复链路的尝试次数与间隔：网络栈就绪通常需要几秒。 */
        private const val RESTORE_MAX_ATTEMPTS = 5
        private const val RESTORE_RETRY_DELAY_MS = 3_000L

        /** 建立链路后调用；已在运行时重复调用无副作用。 */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, ChatService::class.java))
            } catch (e: Exception) {
                // Android 12+ 从后台启动前台服务会抛 ForegroundServiceStartNotAllowedException：
                // 此时链路仍能在前台工作，不能因此让连接失败。
                Log.w(TAG, "启动前台服务失败: " + e.message)
            }
        }

        /** 用户主动断开时调用。服务被 stopService 终止，通知随之消失。 */
        fun stop(context: Context) {
            context.stopService(Intent(context, ChatService::class.java))
        }
    }
}
