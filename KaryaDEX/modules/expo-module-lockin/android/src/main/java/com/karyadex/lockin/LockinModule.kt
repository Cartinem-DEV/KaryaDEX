package com.karyadex.lockin

import android.Manifest
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.core.content.ContextCompat
import expo.modules.kotlin.functions.Coroutine
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.Calendar

class LockinModule : Module() {
    private var overlayManager: OverlayManager? = null

    private fun requireReactContext(): Context? = appContext.reactContext

    private fun hasOverlayPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    private fun hasUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    override fun definition() = ModuleDefinition {
        Name("LockinModule")

        Events(
            "onSessionTick",
            "onSessionComplete",
            "onBlockingEvent",
            "onStrictModeTriggered",
            "onError"
        )

        OnCreate {
            activeModuleRef = WeakReference(this@LockinModule)
            val ctx = appContext.reactContext ?: return@OnCreate
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (wm != null) {
                overlayManager = OverlayManager(ctx, wm)
            }
            // Hydrate in-memory snapshot from SharedPreferences
            blockedPackages = LockinStorageHelper.loadBlockedPackages(ctx)
            whitelistedYtChannels = LockinStorageHelper.loadWhitelistedChannels(ctx)
            strictMode = LockinStorageHelper.loadStrictMode(ctx)
            val session = LockinStorageHelper.loadActiveSession(ctx)
            sessionId = session.sessionId
            sessionRemainingSeconds = session.remainingSeconds
            sessionTotalDuration = session.totalDuration
            sessionIsActive = session.isActive

            try {
                EmergencyPassResetWorker.enqueue(ctx)
            } catch (e: Exception) {
                Log.w("LockinModule", "WorkManager init skipped: ${e.message}")
            }
        }

        OnDestroy {
            overlayManager?.hideOverlay()
            overlayManager = null
            if (activeModuleRef?.get() === this@LockinModule) {
                activeModuleRef = null
            }
        }

        // --- Session Management ---

        AsyncFunction("startSession") { params: Map<String, Any?> ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            val sId = params["sessionId"] as? String ?: return@AsyncFunction
            val plannedMins = (params["plannedDurationMinutes"] as? Number)?.toInt() ?: 25
            val packages = (params["blockedPackages"] as? List<*>)
                ?.mapNotNull { it as? String }
                ?.toSet()
                ?: emptySet()
            val channels = (params["whitelistedYtChannels"] as? List<*>)
                ?.mapNotNull { it as? String }
                ?.toSet()
                ?: emptySet()
            val mode = params["strictMode"] as? String ?: "none"

            val durationSeconds = (plannedMins.coerceAtLeast(1)) * 60
            sessionId = sId
            sessionRemainingSeconds = durationSeconds
            sessionTotalDuration = durationSeconds
            sessionIsActive = true
            strictMode = mode
            if (packages.isNotEmpty()) {
                blockedPackages.addAll(packages)
                LockinStorageHelper.saveBlockedPackages(ctx, blockedPackages)
            }
            if (channels.isNotEmpty()) {
                whitelistedYtChannels.addAll(channels)
                LockinStorageHelper.saveWhitelistedChannels(ctx, whitelistedYtChannels)
            }

            LockinStorageHelper.saveStrictMode(ctx, mode)
            LockinStorageHelper.saveActiveSession(ctx, sId, durationSeconds, durationSeconds, true)

            startForegroundService(ctx, sId, durationSeconds, durationSeconds)
            if (blockedPackages.isNotEmpty() && mode != "none") {
                BlockingService.startMonitoring(ctx)
            }
            emitEvent("onSessionTick", mapOf("remainingSeconds" to durationSeconds))
        }

        AsyncFunction("pauseSession") {
            val ctx = requireReactContext() ?: return@AsyncFunction Unit
            sessionIsActive = false
            LockinStorageHelper.saveActiveSession(
                ctx,
                sessionId,
                sessionRemainingSeconds,
                sessionTotalDuration,
                false
            )
            stopForegroundService(ctx)
            BlockingService.stopMonitoring(ctx)
            overlayManager?.hideOverlay()
            emitEvent("onSessionTick", mapOf("remainingSeconds" to sessionRemainingSeconds))
        }

        AsyncFunction("resumeSession") {
            val ctx = requireReactContext() ?: return@AsyncFunction Unit
            val saved = LockinStorageHelper.loadActiveSession(ctx)
            val sId = sessionId ?: saved.sessionId
            val rem = if (sessionRemainingSeconds > 0) sessionRemainingSeconds else saved.remainingSeconds
            val total = if (sessionTotalDuration > 0) sessionTotalDuration else saved.totalDuration

            if (!sId.isNullOrBlank() && rem > 0) {
                sessionId = sId
                sessionRemainingSeconds = rem
                sessionTotalDuration = total
                sessionIsActive = true
                LockinStorageHelper.saveActiveSession(ctx, sId, rem, total, true)
                startForegroundService(ctx, sId, total, rem)
                if (blockedPackages.isNotEmpty() && strictMode != "none") {
                    BlockingService.startMonitoring(ctx)
                }
                emitEvent("onSessionTick", mapOf("remainingSeconds" to rem))
            }
        }

        AsyncFunction("endSession") {
            val ctx = requireReactContext() ?: return@AsyncFunction Unit
            sessionIsActive = false
            sessionRemainingSeconds = 0
            sessionTotalDuration = 0
            sessionId = null
            strictMode = "none"

            LockinStorageHelper.saveStrictMode(ctx, "none")
            LockinStorageHelper.saveActiveSession(ctx, null, 0, 0, false)
            stopForegroundService(ctx)
            BlockingService.stopMonitoring(ctx)
            overlayManager?.hideOverlay()
            emitEvent("onSessionTick", mapOf("remainingSeconds" to 0))
        }

        AsyncFunction("getSessionState") {
            val ctx = requireReactContext()
            val saved = ctx?.let { LockinStorageHelper.loadActiveSession(it) }
            mapOf(
                "remainingSeconds" to (if (sessionIsActive) sessionRemainingSeconds else saved?.remainingSeconds ?: sessionRemainingSeconds),
                "isActive" to (sessionIsActive || (saved?.isActive == true))
            )
        }

        // --- Blocking ---

        AsyncFunction("addBlockedPackages") { packages: List<String> ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            blockedPackages.addAll(packages)
            LockinStorageHelper.saveBlockedPackages(ctx, blockedPackages)
            broadcastBlockedPackages(ctx, blockedPackages)
        }

        AsyncFunction("removeBlockedPackages") { packages: List<String> ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            blockedPackages.removeAll(packages.toSet())
            LockinStorageHelper.saveBlockedPackages(ctx, blockedPackages)
            broadcastBlockedPackages(ctx, blockedPackages)
        }

        AsyncFunction("getBlockedPackages") {
            val ctx = requireReactContext()
            if (ctx != null) {
                blockedPackages = LockinStorageHelper.loadBlockedPackages(ctx)
            }
            blockedPackages.toList()
        }

        AsyncFunction("updateBlockedPackages") { packages: List<String> ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            blockedPackages.clear()
            blockedPackages.addAll(packages)
            LockinStorageHelper.saveBlockedPackages(ctx, blockedPackages)
            broadcastBlockedPackages(ctx, blockedPackages)
        }

        AsyncFunction("getTopForegroundPackage") {
            val ctx = requireReactContext() ?: return@AsyncFunction null
            BlockingService.detectForegroundPackage(ctx)
        }

        AsyncFunction("isPackageForeground") { packageName: String ->
            val ctx = requireReactContext() ?: return@AsyncFunction false
            BlockingService.detectForegroundPackage(ctx) == packageName
        }

        // --- YouTube ---

        AsyncFunction("parseYoutubeUrl") { url: String ->
            val result = YoutubeUrlParser.parse(url)
            mapOf(
                "channelId" to result.channelId,
                "channelName" to result.channelName,
                "isValid" to result.isValid
            )
        }

        AsyncFunction("addWhitelistedChannel") { channelId: String ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            whitelistedYtChannels.add(channelId)
            LockinStorageHelper.saveWhitelistedChannels(ctx, whitelistedYtChannels)
        }

        AsyncFunction("removeWhitelistedChannel") { channelId: String ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            whitelistedYtChannels.remove(channelId)
            LockinStorageHelper.saveWhitelistedChannels(ctx, whitelistedYtChannels)
        }

        // --- Strict Mode ---

        AsyncFunction("setStrictMode") { mode: String ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            strictMode = mode
            LockinStorageHelper.saveStrictMode(ctx, mode)
            when (mode) {
                "soft" -> {
                    emitEvent("onStrictModeTriggered", mapOf("mode" to "soft"))
                    if (sessionIsActive && blockedPackages.isNotEmpty()) {
                        BlockingService.startMonitoring(ctx)
                    }
                }
                "hard" -> {
                    emitEvent("onStrictModeTriggered", mapOf("mode" to "hard"))
                    if (sessionIsActive && blockedPackages.isNotEmpty()) {
                        BlockingService.startMonitoring(ctx)
                    }
                }
                else -> overlayManager?.hideOverlay()
            }
        }

        AsyncFunction("getStrictMode") {
            val ctx = requireReactContext()
            if (ctx != null) LockinStorageHelper.loadStrictMode(ctx) else strictMode
        }

        // --- Permissions ---

        AsyncFunction("requestOverlayPermission") {
            val ctx = requireReactContext() ?: return@AsyncFunction false
            if (hasOverlayPermission(ctx)) return@AsyncFunction true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + ctx.packageName)
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(intent)
            }
            false
        }

        AsyncFunction("requestUsageStatsPermission") {
            val ctx = requireReactContext() ?: return@AsyncFunction false
            if (hasUsageStatsPermission(ctx)) return@AsyncFunction true
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
            false
        }

        AsyncFunction("requestNotificationPermission") {
            val ctx = requireReactContext() ?: return@AsyncFunction false
            if (hasNotificationPermission(ctx)) return@AsyncFunction true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(intent)
            }
            false
        }

        AsyncFunction("hasAllPermissions") {
            val ctx = requireReactContext() ?: return@AsyncFunction false
            hasOverlayPermission(ctx) &&
                hasUsageStatsPermission(ctx) &&
                hasNotificationPermission(ctx)
        }

        AsyncFunction("getPermissionDetails") {
            val ctx = requireReactContext() ?: return@AsyncFunction mapOf(
                "overlay" to false,
                "usageStats" to false,
                "notifications" to false,
                "exactAlarm" to false
            )
            val alarmManager = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val exactAlarmAllowed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                alarmManager?.canScheduleExactAlarms() == true
            } else {
                true
            }
            mapOf(
                "overlay" to hasOverlayPermission(ctx),
                "usageStats" to hasUsageStatsPermission(ctx),
                "notifications" to hasNotificationPermission(ctx),
                "exactAlarm" to exactAlarmAllowed
            )
        }

        AsyncFunction("requestScreenTimePermission") {
            val ctx = requireReactContext() ?: return@AsyncFunction false
            hasOverlayPermission(ctx) && hasUsageStatsPermission(ctx)
        }

        AsyncFunction("isScreenTimeAuthorized") {
            val ctx = requireReactContext() ?: return@AsyncFunction false
            hasOverlayPermission(ctx) && hasUsageStatsPermission(ctx)
        }

        // --- Phase 3: Scheduled Focus Engine ---

        AsyncFunction("scheduleSchedules") { schedules: List<Map<String, Any?>> ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            val parsed = mutableListOf<StoredSchedule>()
            for (s in schedules) {
                val id = s["scheduleId"] as? String ?: continue
                val startTime = s["startTime"] as? String ?: continue
                val endTime = s["endTime"] as? String ?: continue
                val days = (s["daysOfWeek"] as? List<*>)?.mapNotNull { (it as? Number)?.toInt() } ?: emptyList()
                val mode = s["strictMode"] as? String ?: "none"
                parsed.add(StoredSchedule(id, startTime, endTime, days, mode))
            }
            LockinStorageHelper.saveSchedules(ctx, parsed)
            scheduleNativeAlarms(ctx, parsed)
        }

        AsyncFunction("cancelSchedule") { scheduleId: String ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            LockinStorageHelper.removeScheduleById(ctx, scheduleId)
            val alarmManager = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return@AsyncFunction
            for (day in 1..7) {
                val intent = Intent(ctx, ScheduleAlarmReceiver::class.java)
                val pendingIntent = PendingIntent.getBroadcast(
                    ctx,
                    scheduleId.hashCode() * 31 + day,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                alarmManager.cancel(pendingIntent)
            }
        }

        // --- Reality Check & Quotas ---

        AsyncFunction("launchRealityCheck") { params: Map<String, Any?> ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            val pkg = params["packageName"] as? String ?: ""
            val delaySeconds = (params["delaySeconds"] as? Number)?.toInt() ?: 10
            val promptQuestion = params["promptQuestion"] as? String ?: "Why are you opening this app?"

            val intent = Intent(ctx, RealityCheckActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                putExtra("package_name", pkg)
                putExtra("delay_seconds", delaySeconds)
                putExtra("prompt_question", promptQuestion)
            }
            ctx.startActivity(intent)
        }

        AsyncFunction("updateQuotas") { quotas: List<Map<String, Any?>> ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            val list = mutableListOf<StoredQuota>()
            for (q in quotas) {
                val pkg = q["packageName"] as? String ?: continue
                val limit = (q["dailyLimitMinutes"] as? Number)?.toInt() ?: 0
                val used = (q["usedMinutesToday"] as? Number)?.toInt() ?: 0
                val active = q["isActive"] as? Boolean ?: false
                list.add(StoredQuota(pkg, limit, used, active))
            }
            LockinStorageHelper.saveQuotas(ctx, list)
            if (list.any { it.isActive }) {
                BlockingService.startMonitoring(ctx)
            }
        }

        AsyncFunction("updateRealityCheck") { enabled: Boolean, delaySeconds: Int, prompt: String ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            LockinStorageHelper.saveRealityCheckConfig(ctx, enabled, delaySeconds, prompt)
        }

        AsyncFunction("startBlockingSession") { params: Map<String, Any?> ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            val sId = params["sessionId"] as? String ?: "blocking_session"
            val packages = (params["blockedPackages"] as? List<*>)
                ?.mapNotNull { it as? String }
                ?.toSet()
                ?: emptySet()
            val mode = params["strictMode"] as? String ?: "soft"

            blockedPackages.addAll(packages)
            strictMode = mode
            LockinStorageHelper.saveBlockedPackages(ctx, blockedPackages)
            LockinStorageHelper.saveStrictMode(ctx, mode)
            LockinStorageHelper.saveActiveSession(ctx, sId, sessionRemainingSeconds, sessionTotalDuration, true)
            if (blockedPackages.isNotEmpty() && mode != "none") {
                BlockingService.startMonitoring(ctx)
            }
        }

        AsyncFunction("endBlockingSession") {
            val ctx = requireReactContext() ?: return@AsyncFunction Unit
            BlockingService.stopMonitoring(ctx)
            overlayManager?.hideOverlay()
        }

        // --- Installed Applications ---

        AsyncFunction("getInstalledApps") Coroutine { ->
            val ctx = requireReactContext() ?: return@Coroutine emptyList<Map<String, String>>()
            withContext(Dispatchers.IO) {
                val pm = ctx.packageManager
                val launcherIntent = Intent(Intent.ACTION_MAIN, null).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(launcherIntent, 0)
                }

                val seen = mutableSetOf<String>()
                val apps = mutableListOf<Map<String, String>>()
                for (info in resolveInfos) {
                    val pkg = info.activityInfo?.packageName ?: continue
                    if (pkg == ctx.packageName || !seen.add(pkg)) continue
                    // Skip core Google Play Services / non-launchable framework packages if duplicated
                    val label = info.loadLabel(pm)?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: pkg
                    val appInfo = info.activityInfo?.applicationInfo
                    val isUpdatedSystem = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                    val isPureSystem = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 && !isUpdatedSystem
                    // Keep well-known social/video apps (YouTube, Chrome) even when factory system apps!
                    val keepSystem = pkg.contains("youtube", ignoreCase = true) ||
                        pkg.contains("chrome", ignoreCase = true) ||
                        pkg.contains("instagram", ignoreCase = true) ||
                        pkg.contains("netflix", ignoreCase = true)
                    if (!isPureSystem || keepSystem) {
                        apps.add(mapOf("packageName" to pkg, "appName" to label))
                    }
                }
                apps.sortedBy { it["appName"]?.lowercase() }
            }
        }

        // --- Emergency Pass Grace Period ---

        AsyncFunction("startEmergencyPassGracePeriod") { packageName: String, graceMinutes: Int ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            val expiry = System.currentTimeMillis() + (graceMinutes.coerceAtLeast(1) * 60_000L)
            LockinStorageHelper.saveGracePeriod(ctx, packageName, expiry)
        }

        AsyncFunction("cancelEmergencyPassGracePeriod") { packageName: String ->
            val ctx = requireReactContext() ?: return@AsyncFunction
            LockinStorageHelper.clearGracePeriod(ctx, packageName)
        }

        AsyncFunction("isInEmergencyPassGracePeriod") { packageName: String ->
            val ctx = requireReactContext() ?: return@AsyncFunction false
            LockinStorageHelper.isInGracePeriod(ctx, packageName)
        }
    }

    companion object {
        @Volatile
        var sessionId: String? = null
        @Volatile
        var sessionRemainingSeconds = 0
        @Volatile
        var sessionTotalDuration = 0
        @Volatile
        var sessionIsActive = false
        @Volatile
        var strictMode: String = "none"
        var blockedPackages = mutableSetOf<String>()
        var whitelistedYtChannels = mutableSetOf<String>()

        private var activeModuleRef: WeakReference<LockinModule>? = null

        fun emitEvent(eventName: String, payload: Map<String, Any?>) {
            try {
                activeModuleRef?.get()?.sendEvent(eventName, payload)
            } catch (e: Exception) {
                Log.w("LockinModule", "Failed emitting $eventName: ${e.message}")
            }
        }

        fun syncBlockedPackages(packages: Set<String>) {
            blockedPackages = packages.toMutableSet()
        }

        fun updateRemainingSeconds(context: Context, remaining: Int) {
            sessionRemainingSeconds = remaining
            LockinStorageHelper.saveActiveSession(context, sessionId, remaining, sessionTotalDuration, sessionIsActive)
        }

        fun completeSessionFromService(context: Context, completedSessionId: String) {
            sessionIsActive = false
            sessionRemainingSeconds = 0
            sessionId = null
            LockinStorageHelper.saveActiveSession(context, null, 0, 0, false)
            BlockingService.stopMonitoring(context)
        }

        fun startForegroundService(context: Context, sId: String, totalDuration: Int, remainingSeconds: Int = totalDuration) {
            sessionId = sId
            sessionTotalDuration = totalDuration
            sessionRemainingSeconds = remainingSeconds
            sessionIsActive = true

            val intent = Intent(context.applicationContext, LockinService::class.java).apply {
                putExtra("sessionId", sId)
                putExtra("totalDuration", totalDuration)
                putExtra("remainingSeconds", remainingSeconds)
            }
            try {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } catch (e: Exception) {
                Log.w("LockinModule", "Unable to start LockinService: ${e.message}")
            }
        }

        fun stopForegroundService(context: Context) {
            context.applicationContext.stopService(Intent(context.applicationContext, LockinService::class.java))
            sessionIsActive = false
        }

        fun onPauseAction(context: Context) {
            sessionIsActive = false
            LockinStorageHelper.saveActiveSession(context, sessionId, sessionRemainingSeconds, sessionTotalDuration, false)
            stopForegroundService(context)
            BlockingService.stopMonitoring(context)
            emitEvent("onSessionTick", mapOf("remainingSeconds" to sessionRemainingSeconds))
        }

        fun onAbandonAction(context: Context) {
            val completedId = sessionId ?: ""
            sessionIsActive = false
            sessionRemainingSeconds = 0
            sessionTotalDuration = 0
            sessionId = null
            LockinStorageHelper.saveActiveSession(context, null, 0, 0, false)
            stopForegroundService(context)
            BlockingService.stopMonitoring(context)
            emitEvent("onSessionComplete", mapOf("sessionId" to completedId))
        }

        fun broadcastBlockedPackages(context: Context, packages: Set<String>) {
            val intent = Intent(BlockingService.ACTION_BLOCKED_PACKAGES_UPDATED).apply {
                setPackage(context.packageName)
                putStringArrayListExtra("blocked_packages", ArrayList(packages))
            }
            context.sendBroadcast(intent)
        }

        fun scheduleNativeAlarms(context: Context, schedules: List<StoredSchedule>) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                alarmManager.canScheduleExactAlarms()
            } else {
                true
            }
            val currentBlocked = ArrayList(LockinStorageHelper.loadBlockedPackages(context))
            val currentChannels = ArrayList(LockinStorageHelper.loadWhitelistedChannels(context))

            for (s in schedules) {
                val startParts = s.startTime.split(":").mapNotNull { it.toIntOrNull() }
                val endParts = s.endTime.split(":").mapNotNull { it.toIntOrNull() }
                if (startParts.size < 2 || endParts.size < 2) continue
                val startMins = startParts[0] * 60 + startParts[1]
                val endMins = endParts[0] * 60 + endParts[1]
                val durationMins = if (endMins > startMins) endMins - startMins else 25

                for (day in s.daysOfWeek) {
                    val calendar = Calendar.getInstance().apply {
                        set(Calendar.DAY_OF_WEEK, day)
                        set(Calendar.HOUR_OF_DAY, startParts[0])
                        set(Calendar.MINUTE, startParts[1])
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                        if (timeInMillis <= System.currentTimeMillis()) {
                            add(Calendar.WEEK_OF_YEAR, 1)
                        }
                    }

                    val intent = Intent(context, ScheduleAlarmReceiver::class.java).apply {
                        action = "START"
                        putExtra("schedule_id", s.scheduleId)
                        putExtra("strict_mode", s.strictMode)
                        putStringArrayListExtra("blocked_packages", currentBlocked)
                        putStringArrayListExtra("whitelisted_yt_channels", currentChannels)
                        putExtra("planned_duration_minutes", durationMins)
                    }

                    val pendingIntent = PendingIntent.getBroadcast(
                        context,
                        s.scheduleId.hashCode() * 31 + day,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )

                    try {
                        if (canExact && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, calendar.timeInMillis, pendingIntent)
                        } else if (canExact) {
                            alarmManager.setExact(AlarmManager.RTC_WAKEUP, calendar.timeInMillis, pendingIntent)
                        } else {
                            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, calendar.timeInMillis, pendingIntent)
                        }
                    } catch (e: SecurityException) {
                        Log.w("LockinModule", "Exact alarm permission missing, falling back to inexact alarm", e)
                        alarmManager.set(AlarmManager.RTC_WAKEUP, calendar.timeInMillis, pendingIntent)
                    }
                }
            }
        }
    }
}
