package cn.helilab.remeet.app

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
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import cn.helilab.remeet.shared.platform.SessionKeepAlive

/**
 * 会议录音期间的灭屏保活服务。
 *
 * - 前台服务类型 `microphone`：让系统在应用退到后台 / 熄屏时仍保持录制与转写；
 * - 持有 `PARTIAL_WAKE_LOCK`：避免 CPU 休眠导致 AudioRecord 采集与推理线程被挂起；
 * - 常驻通知可点击回到会议页，会议结束后由 [AndroidSessionKeepAlive.stop] 关闭。
 */
class RecordingForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        wakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "ReMeet:Recording",
        )?.apply {
            setReferenceCounted(false)
            runCatching { acquire() }.onFailure { Log.w(TAG, "获取唤醒锁失败", it) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "会议进行中" }
        val notification = buildNotification(title)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { lock ->
            if (lock.isHeld) runCatching { lock.release() }
        }
        wakeLock = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "会议录音",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "会议进行中保持录音与转写"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(title: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle("ReMeet 正在录音")
            .setContentText(title)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp)
            .build()
    }

    companion object {
        private const val TAG = "ReMeetKeepAlive"
        private const val CHANNEL_ID = "remeet_recording"
        private const val NOTIFICATION_ID = 1001
        const val EXTRA_TITLE = "title"
    }
}

/** [SessionKeepAlive] 的 Android 实现：启动 / 停止 [RecordingForegroundService]。 */
class AndroidSessionKeepAlive(context: Context) : SessionKeepAlive {

    private val appContext = context.applicationContext

    override fun start(title: String) {
        val intent = Intent(appContext, RecordingForegroundService::class.java)
            .putExtra(RecordingForegroundService.EXTRA_TITLE, title)
        ContextCompat.startForegroundService(appContext, intent)
    }

    override fun stop() {
        appContext.stopService(Intent(appContext, RecordingForegroundService::class.java))
    }
}
