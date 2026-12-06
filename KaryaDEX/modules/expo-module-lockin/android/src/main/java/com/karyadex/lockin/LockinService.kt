package com.karyadex.lockin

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
import androidx.core.app.NotificationCompat
import java.util.Locale
import java.util.Timer
import java.util.TimerTask

class LockinService : Service() {
    private var timer: Timer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val notificationId = 1001
    private val channelId = "lockin_timer"

    @Volatile
    private var remainingSeconds = 0
    private var totalDuration = 0
    private var currentSessionId: String? = null

    companion object {
        const val ACTION_PAUSE = "com.karyadex.lockin.ACTION_PAUSE"
        const val ACTION_ABANDON = "com.karyadex.lockin.ACTION_ABANDON"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) {
            remainingSeconds = intent.getIntExtra("remainingSeconds", 0).coerceAtLeast(0)
            totalDuration = intent.getIntExtra("totalDuration", remainingSeconds).coerceAtLeast(remainingSeconds)
            currentSessionId = intent.getStringExtra("sessionId")
        } else {
            val saved = LockinStorageHelper.loadActiveSession(applicationContext)
            remainingSeconds = saved.remainingSeconds
            totalDuration = saved.totalDuration
            currentSessionId = saved.sessionId
        }

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(notificationId, notification)
        }

        if (remainingSeconds > 0 && !currentSessionId.isNullOrBlank()) {
            acquireWakeLock(remainingSeconds * 1000L + 60_000L)
            startCountdown()
        } else {
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Lockin Timer",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Ongoing focus timer"
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                ?.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock(timeoutMs: Long) {
        releaseWakeLock()
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KaryaDEX::LockinWakeLock").apply {
            setReferenceCounted(false)
            acquire(timeoutMs.coerceAtLeast(60_000L))
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
            // Already released
        }
        wakeLock = null
    }

    private fun startCountdown() {
        timer?.cancel()
        timer = Timer("LockinTimer", true)
        timer?.scheduleAtFixedRate(object : TimerTask() {
            override fun run() {
                if (remainingSeconds > 0) {
                    remainingSeconds--
                    LockinModule.updateRemainingSeconds(applicationContext, remainingSeconds)
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    nm?.notify(notificationId, buildNotification())
                    LockinModule.emitEvent(
                        "onSessionTick",
                        mapOf("remainingSeconds" to remainingSeconds)
                    )
                } else {
                    val completedId = currentSessionId ?: ""
                    LockinModule.completeSessionFromService(applicationContext, completedId)
                    LockinModule.emitEvent(
                        "onSessionComplete",
                        mapOf("sessionId" to completedId)
                    )
                    timer?.cancel()
                    stopSelf()
                }
            }
        }, 1000L, 1000L)
    }

    private fun buildNotification(): Notification {
        val pauseIntent = Intent(this, LockinReceiver::class.java).apply {
            action = ACTION_PAUSE
        }
        val abandonIntent = Intent(this, LockinReceiver::class.java).apply {
            action = ACTION_ABANDON
        }

        val pausePendingIntent = PendingIntent.getBroadcast(
            this,
            0,
            pauseIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val abandonPendingIntent = PendingIntent.getBroadcast(
            this,
            1,
            abandonIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val openAppIntent = packageManager.getLaunchIntentForPackage(packageName)
        val contentIntent = if (openAppIntent != null) {
            PendingIntent.getActivity(
                this,
                2,
                openAppIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        } else null

        val builder = NotificationCompat.Builder(this, channelId)
            .setContentTitle("LOCKIN Focus Session")
            .setContentText("${formatTime(remainingSeconds)} remaining")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setSilent(true)
            .setProgress(totalDuration.coerceAtLeast(1), (totalDuration - remainingSeconds).coerceAtLeast(0), false)
            .addAction(android.R.drawable.ic_media_pause, "Pause", pausePendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Abandon", abandonPendingIntent)

        if (contentIntent != null) {
            builder.setContentIntent(contentIntent)
        }

        return builder.build()
    }

    private fun formatTime(seconds: Int): String {
        val mins = seconds / 60
        val secs = seconds % 60
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    override fun onDestroy() {
        timer?.cancel()
        timer = null
        releaseWakeLock()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
