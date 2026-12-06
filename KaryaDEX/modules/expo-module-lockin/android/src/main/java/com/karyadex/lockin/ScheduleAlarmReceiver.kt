package com.karyadex.lockin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * BroadcastReceiver that fires at scheduled focus session start/end times.
 * Persists state cleanly and launches LockinService + BlockingService.
 */
class ScheduleAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val scheduleId = intent.getStringExtra("schedule_id") ?: return
        val strictMode = intent.getStringExtra("strict_mode") ?: "none"
        val blockedPackages = intent.getStringArrayListExtra("blocked_packages")
            ?: ArrayList(LockinStorageHelper.loadBlockedPackages(context))
        val plannedDurationMinutes = intent.getIntExtra("planned_duration_minutes", 25).coerceAtLeast(1)
        val action = intent.action ?: "START"

        Log.d("LockinSchedule", "Alarm fired for schedule: $scheduleId, action: $action")

        if (action == "START") {
            val sessionId = "sched_${scheduleId}_${System.currentTimeMillis()}"
            val durationSeconds = plannedDurationMinutes * 60

            LockinStorageHelper.saveStrictMode(context, strictMode)
            if (blockedPackages.isNotEmpty()) {
                LockinStorageHelper.saveBlockedPackages(context, blockedPackages.toSet())
            }
            LockinStorageHelper.saveActiveSession(
                context = context,
                sessionId = sessionId,
                remainingSeconds = durationSeconds,
                totalDuration = durationSeconds,
                isActive = true
            )

            LockinModule.startForegroundService(context, sessionId, durationSeconds, durationSeconds)
            if (blockedPackages.isNotEmpty() && strictMode != "none") {
                BlockingService.startMonitoring(context)
            }

            LockinModule.emitEvent(
                "onSessionTick",
                mapOf("remainingSeconds" to durationSeconds, "sessionId" to sessionId)
            )
        } else if (action == "END") {
            val sessionId = intent.getStringExtra("session_id")
                ?: LockinStorageHelper.loadActiveSession(context).sessionId
                ?: return
            LockinModule.completeSessionFromService(context, sessionId)
            LockinModule.emitEvent("onSessionComplete", mapOf("sessionId" to sessionId))
        }
    }
}
