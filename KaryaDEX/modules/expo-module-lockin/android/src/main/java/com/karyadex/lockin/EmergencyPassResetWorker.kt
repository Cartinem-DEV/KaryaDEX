package com.karyadex.lockin

import android.content.Context
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Periodic worker that resets emergency pass weekly allowance.
 */
class EmergencyPassResetWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    override fun doWork(): Result {
        return try {
            resetWeeklyPassAllowance()
            Result.success()
        } catch (e: Exception) {
            Log.e("EmergencyPassResetWorker", "Error resetting weekly passes", e)
            Result.retry()
        }
    }

    private fun resetWeeklyPassAllowance() {
        val prefs = applicationContext.getSharedPreferences("lockin_emergency_passes", Context.MODE_PRIVATE)
        val cal = Calendar.getInstance()
        val weekOfYear = cal.get(Calendar.WEEK_OF_YEAR)
        val year = cal.get(Calendar.YEAR)
        val currentWeek = String.format(Locale.US, "%04d-%02d", year, weekOfYear)

        val lastResetWeek = prefs.getString("last_reset_week", "")
        if (lastResetWeek != currentWeek) {
            prefs.edit()
                .putString("last_reset_week", currentWeek)
                .putInt("used_this_week", 0)
                .apply()
            Log.d("EmergencyPassResetWorker", "Weekly pass allowance reset for week: $currentWeek")
        }
    }

    companion object {
        private const val WORK_NAME = "emergency_pass_reset"

        fun enqueue(context: Context) {
            val workRequest = PeriodicWorkRequestBuilder<EmergencyPassResetWorker>(
                7, TimeUnit.DAYS,
                6, TimeUnit.DAYS
            )
                .setInitialDelay(1, TimeUnit.MINUTES)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                workRequest
            )
        }
    }
}
