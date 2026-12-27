package fam.agentcam.kamera.core.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicInteger

/**
 * P0 Red Line #1: Android 14/15/16 compliant `shortService` keeping process priority alive
 * while staged DNG+JPG frames finish developing and publishing atomically to MediaStore.
 *
 * Automatically hands off to [CaptureRecoveryWorker] if the OS invokes `onTimeout`.
 */
class CapturePersistService : Service() {

    companion object {
        private const val TAG = "CapturePersistService"
        private const val CHANNEL_ID = "kamera_capture_persist"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_START = "fam.agentcam.kamera.action.PERSIST_START"
        private const val ACTION_STOP = "fam.agentcam.kamera.action.PERSIST_STOP"

        private val activeJobs = AtomicInteger(0)

        fun acquireKeepAlive(context: Context) {
            val count = activeJobs.incrementAndGet()
            if (count == 1) {
                runCatching {
                    val intent = Intent(context.applicationContext, CapturePersistService::class.java)
                        .setAction(ACTION_START)
                    ContextCompat.startForegroundService(context.applicationContext, intent)
                }.onFailure {
                    Log.w(TAG, "shortService start skipped (background restriction); WorkManager backup active", it)
                }
            }
        }

        fun releaseKeepAlive(context: Context) {
            val remaining = activeJobs.decrementAndGet().coerceAtLeast(0)
            if (remaining == 0) {
                runCatching {
                    val intent = Intent(context.applicationContext, CapturePersistService::class.java)
                    context.applicationContext.stopService(intent)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android 12–16 requires startForeground() to be called promptly for every
        // startForegroundService() invocation even if work already completed before delivery.
        ensureChannel()
        val notification = buildNotification()
        val promoted = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure {
            Log.w(TAG, "Unable to promote CapturePersistService to foreground", it)
        }.isSuccess

        if (!promoted || intent?.action == ACTION_STOP || activeJobs.get() <= 0) {
            stopSelfSafely()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "shortService timeout reached; handing off remaining staged captures to WorkManager")
        CaptureRecoveryWorker.enqueue(applicationContext)
        stopSelfSafely()
    }

    private fun stopSelfSafely() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "照片安全落盘",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "保障 DNG 与 JPG 原子写入不丢图"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Kamera 正在保存照片")
            .setContentText("正在完成无损底片与成片原子落盘")
            .setOngoing(true)
            .setSilent(true)
            .build()
}
