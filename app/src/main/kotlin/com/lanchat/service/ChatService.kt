package com.lanchat.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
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
 * 前台服务：持有一个常驻通知，防止进程在熄屏/切后台时被回收（development.md §6.6、D-02）。
 *
 * 职责边界：链路与心跳仍由 [ChatController] 在进程级 scope 里跑，本服务只做两件事——
 * 1. 用 `startForeground` 把进程钉在前台服务状态，让 socket 与心跳在 Doze 下继续工作；
 * 2. 进程被系统杀掉后按 `START_STICKY` 重启，调用 [ChatController.restoreLastConnection] 恢复链路，
 *    `PeerLink.start()` 会读 `pendingOutgoing` 自动续传。
 *
 * Android 13+ 未授予通知权限时服务照常运行，只是通知不出现在通知栏（D-05 的降级路径）。
 */
class ChatService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observeJob: Job? = null
    private var idleWatchdog: Job? = null
    private var controller: ChatController? = null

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
        // 进程被系统回收后重启：没有活链路就按上次保存的对端地址恢复，并续传未确认消息。
        if (link.activeConvId.value == null) {
            scope.launch {
                val restored = link.restoreLastConnection()
                if (restored == null || restored.isFailure) {
                    // 没有可恢复的对端（首次安装或地址已被清空）：常驻通知没有意义，停掉服务。
                    Log.i(TAG, "无可恢复链路，停止前台服务")
                    stopSelf()
                }
            }
        }
        observeState()
        return START_STICKY
    }

    override fun onDestroy() {
        Log.i(TAG, "onDestroy")
        observeJob?.cancel()
        idleWatchdog?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun observeState() {
        if (observeJob != null) return
        val link = controller ?: return
        observeJob = scope.launch {
            combine(link.status, link.online, link.activeConvId) { status, online, convId ->
                Triple(status, online, convId)
            }.collect { (status, online, convId) ->
                notify(statusText(status, online, convId))
                idleSince = if (convId == null && status is EngineStatus.Idle) {
                    idleSince ?: System.currentTimeMillis()
                } else {
                    null
                }
            }
        }
        // 链路断开后不会再有状态变化事件，必须靠定时器复查才可能自停（R-404）。
        idleWatchdog = scope.launch {
            while (isActive) {
                delay(IDLE_STOP_DELAY_MS / 2)
                val since = idleSince ?: continue
                if (System.currentTimeMillis() - since >= IDLE_STOP_DELAY_MS) {
                    Log.i(TAG, "链路已断开超时，停止前台服务")
                    stopSelf()
                    return@launch
                }
            }
        }
    }

    /** 开始处于"无活动链路"的时刻；恢复连接后清空。延迟自停，避免切换对端时误停。 */
    @Volatile
    private var idleSince: Long? = null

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

        /** 链路断开后多久自停前台服务：留足"切换对端"的窗口，避免断连瞬间被误停。 */
        private const val IDLE_STOP_DELAY_MS = 15_000L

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

        fun stop(context: Context) {
            context.stopService(Intent(context, ChatService::class.java))
        }
    }
}
