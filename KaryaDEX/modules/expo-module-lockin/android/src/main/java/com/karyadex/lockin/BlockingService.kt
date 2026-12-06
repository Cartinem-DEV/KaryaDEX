package com.karyadex.lockin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Calendar
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class BlockingService : Service() {
    private var statsManager: UsageStatsManager? = null
    private var overlayManager: OverlayManager? = null
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var monitorFuture: ScheduledFuture<*>? = null

    @Volatile
    private var lastRealityCheckApp: String? = null
    @Volatile
    private var lastRealityCheckAt: Long = 0L

    companion object {
        private const val TAG = "BlockingService"
        private const val CHANNEL_ID = "lockin_blocker"
        private const val NOTIFICATION_ID = 1002

        const val ACTION_START_BLOCKING = "com.karyadex.lockin.ACTION_START_BLOCKING"
        const val ACTION_STOP_BLOCKING = "com.karyadex.lockin.ACTION_STOP_BLOCKING"
        const val ACTION_BLOCKED_PACKAGES_UPDATED = "com.karyadex.lockin.ACTION_BLOCKED_PACKAGES_UPDATED"
        const val ACTION_REALITY_CHECK_CONTINUE = "com.karyadex.lockin.ACTION_REALITY_CHECK_CONTINUE"
        const val ACTION_QUOTA_EXCEEDED = "com.karyadex.lockin.QUOTA_EXCEEDED"

        fun startMonitoring(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, BlockingService::class.java).apply {
                action = ACTION_START_BLOCKING
            }
            try {
                ContextCompat.startForegroundService(appCtx, intent)
            } catch (e: Exception) {
                Log.w(TAG, "Unable to start foreground BlockingService: ${e.message}")
            }
        }

        fun stopMonitoring(context: Context) {
            val appCtx = context.applicationContext
            appCtx.stopService(Intent(appCtx, BlockingService::class.java))
        }

        fun detectForegroundPackage(context: Context): String? {
            val appCtx = context.applicationContext
            val stats = appCtx.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
            val now = System.currentTimeMillis()
            val events = try {
                stats.queryEvents(now - 60_000L, now)
            } catch (_: Exception) {
                return null
            } ?: return null

            val event = UsageEvents.Event()
            var latestPkg: String? = null
            var latestTime = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val isForegroundEvent =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
                    } else {
                        @Suppress("DEPRECATION")
                        event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
                    }
                if (isForegroundEvent && event.timeStamp >= latestTime && !event.packageName.isNullOrBlank()) {
                    latestTime = event.timeStamp
                    latestPkg = event.packageName
                }
            }
            return latestPkg
        }
    }

    private val blocklistUpdateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val updatedPackages = intent.getStringArrayListExtra("blocked_packages") ?: return
            LockinStorageHelper.saveBlockedPackages(context, updatedPackages.toSet())
            LockinModule.syncBlockedPackages(updatedPackages.toSet())
            Log.d(TAG, "Blocklist updated mid-session: $updatedPackages")
        }
    }

    private val realityCheckGraceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val packageName = intent.getStringExtra("package_name") ?: return
            val graceMinutes = intent.getIntExtra("grace_minutes", 5)
            val expiry = System.currentTimeMillis() + (graceMinutes * 60_000L)
            LockinStorageHelper.saveGracePeriod(context, packageName, expiry)
            overlayManager?.hideOverlay()
            Log.d(TAG, "Granted ${graceMinutes}m Reality Check grace period for $packageName")
        }
    }

    private val quotaExceededReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val packageName = intent.getStringExtra("package_name") ?: return
            val usedMinutes = intent.getIntExtra("used_minutes", 0)
            val limitMinutes = intent.getIntExtra("limit_minutes", 0)
            val rc = LockinStorageHelper.loadRealityCheckConfig(context)
            triggerAppIntervention(
                packageName,
                "Daily limit reached ($usedMinutes/${limitMinutes} min). ${rc.prompt}",
                forceOverlayOnHard = false
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        statsManager = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null) {
            overlayManager = OverlayManager(applicationContext, wm)
        }
        createNotificationChannel()
        registerReceivers()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        if (intent?.action == ACTION_STOP_BLOCKING) {
            overlayManager?.hideOverlay()
            stopSelf()
            return START_NOT_STICKY
        }

        ensurePollingStarted()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        monitorFuture?.cancel(true)
        monitorFuture = null
        scheduler.shutdownNow()
        overlayManager?.hideOverlay()
        unregisterReceivers()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun registerReceivers() {
        val blockFilter = IntentFilter(ACTION_BLOCKED_PACKAGES_UPDATED)
        val rcFilter = IntentFilter(ACTION_REALITY_CHECK_CONTINUE)
        val quotaFilter = IntentFilter(ACTION_QUOTA_EXCEEDED)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(blocklistUpdateReceiver, blockFilter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(realityCheckGraceReceiver, rcFilter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(quotaExceededReceiver, quotaFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(blocklistUpdateReceiver, blockFilter)
            registerReceiver(realityCheckGraceReceiver, rcFilter)
            registerReceiver(quotaExceededReceiver, quotaFilter)
        }
    }

    private fun unregisterReceivers() {
        try {
            unregisterReceiver(blocklistUpdateReceiver)
        } catch (_: Exception) {}
        try {
            unregisterReceiver(realityCheckGraceReceiver)
        } catch (_: Exception) {}
        try {
            unregisterReceiver(quotaExceededReceiver)
        } catch (_: Exception) {}
    }

    private fun ensurePollingStarted() {
        if (monitorFuture != null && monitorFuture?.isCancelled == false) return
        monitorFuture = scheduler.scheduleWithFixedDelay({
            try {
                pollAndEnforce()
            } catch (e: Exception) {
                Log.e(TAG, "Error in blocking poll loop", e)
            }
        }, 500L, 2500L, TimeUnit.MILLISECONDS)
    }

    private fun pollAndEnforce() {
        val topPackage = detectForegroundPackage(applicationContext)
        val session = LockinStorageHelper.loadActiveSession(applicationContext)
        val blockedPackages = LockinStorageHelper.loadBlockedPackages(applicationContext)
        val strictMode = LockinStorageHelper.loadStrictMode(applicationContext)
        val rc = LockinStorageHelper.loadRealityCheckConfig(applicationContext)

        if (!topPackage.isNullOrBlank()) {
            // Skip own app and system UI
            if (topPackage == applicationContext.packageName || topPackage == "com.android.systemui") {
                overlayManager?.hideOverlay()
            } else {
                // 1) Active session blocklist check
                val sessionBlockingActive = session.isActive && strictMode != "none" && topPackage in blockedPackages
                if (sessionBlockingActive && !LockinStorageHelper.isInGracePeriod(applicationContext, topPackage)) {
                    LockinModule.emitEvent(
                        "onBlockingEvent",
                        mapOf("packageName" to topPackage, "action" to "blocked")
                    )
                    triggerAppIntervention(
                        topPackage,
                        rc.prompt,
                        forceOverlayOnHard = (strictMode == "hard")
                    )
                    return
                }
            }
        }

        // 2) Active daily quota check against foreground app
        val quotas = LockinStorageHelper.loadQuotas(applicationContext)
        if (quotas.isNotEmpty() && !topPackage.isNullOrBlank()) {
            val quota = quotas[topPackage]
            if (quota != null && quota.isActive && quota.dailyLimitMinutes > 0 &&
                !LockinStorageHelper.isInGracePeriod(applicationContext, topPackage)
            ) {
                val stats = statsManager ?: return
                val now = System.currentTimeMillis()
                val usageStats = stats.queryUsageStats(
                    UsageStatsManager.INTERVAL_DAILY,
                    getStartOfDayMillis(),
                    now
                ) ?: emptyList()

                val pkgUsage = usageStats.firstOrNull { it.packageName == topPackage }
                val usedMinutes = ((pkgUsage?.totalTimeInForeground ?: 0L) / 60_000L).toInt()
                if (usedMinutes >= quota.dailyLimitMinutes) {
                    LockinModule.emitEvent(
                        "onBlockingEvent",
                        mapOf("packageName" to topPackage, "action" to "blocked")
                    )
                    triggerAppIntervention(
                        topPackage,
                        "Daily limit reached ($usedMinutes/${quota.dailyLimitMinutes} min). ${rc.prompt}",
                        forceOverlayOnHard = false
                    )
                }
            }
        }
    }

    private fun triggerAppIntervention(
        packageName: String,
        prompt: String,
        forceOverlayOnHard: Boolean
    ) {
        if (forceOverlayOnHard) {
            overlayManager?.showOverlay(packageName, "Focus Shield active. Return to your study session.")
            return
        }

        val now = System.currentTimeMillis()
        if (lastRealityCheckApp == packageName && (now - lastRealityCheckAt) < 15_000L) {
            return
        }

        val rc = LockinStorageHelper.loadRealityCheckConfig(applicationContext)
        if (!rc.enabled && LockinStorageHelper.loadStrictMode(applicationContext) == "soft") {
            overlayManager?.showOverlay(packageName, prompt)
            return
        }

        lastRealityCheckApp = packageName
        lastRealityCheckAt = now

        val intent = Intent(applicationContext, RealityCheckActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            putExtra("package_name", packageName)
            putExtra("delay_seconds", rc.delaySeconds)
            putExtra("prompt_question", prompt)
        }
        try {
            applicationContext.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to open RealityCheckActivity, showing overlay fallback", e)
            overlayManager?.showOverlay(packageName, prompt)
        }
    }

    private fun getStartOfDayMillis(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Lockin App Shield",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Monitors distraction limits and active focus blocklists"
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                ?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val blockedCount = LockinStorageHelper.loadBlockedPackages(applicationContext).size
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("KaryaDEX LockIn Shield")
            .setContentText("Monitoring $blockedCount restricted apps")
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }
}
