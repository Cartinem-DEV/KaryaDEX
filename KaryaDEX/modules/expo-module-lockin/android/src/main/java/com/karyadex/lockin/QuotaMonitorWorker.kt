package com.karyadex.lockin

import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.Calendar

/**
 * Background worker that periodically checks app usage against persisted daily quotas.
 */
class QuotaMonitorWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    override fun doWork(): Result {
        return try {
            LockinStorageHelper.resetQuotasIfNewDay(applicationContext)
            val quotas = LockinStorageHelper.loadQuotas(applicationContext)
            if (quotas.isEmpty()) {
                return Result.success()
            }

            val statsManager = applicationContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return Result.success()

            val now = System.currentTimeMillis()
            val startOfDay = getStartOfDayMillis()

            val usageStats = statsManager.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                startOfDay,
                now
            ) ?: emptyList()

            for (usage in usageStats) {
                val quota = quotas[usage.packageName]
                if (quota != null && quota.isActive && quota.dailyLimitMinutes > 0) {
                    val usedMinutes = (usage.totalTimeInForeground / (1000 * 60)).toInt()
                    if (usedMinutes >= quota.dailyLimitMinutes &&
                        !LockinStorageHelper.isInGracePeriod(applicationContext, usage.packageName)
                    ) {
                        triggerQuotaBlock(usage.packageName, usedMinutes, quota.dailyLimitMinutes)
                    }
                }
            }

            Result.success()
        } catch (e: Exception) {
            Log.e("QuotaMonitorWorker", "Error checking quotas", e)
            Result.retry()
        }
    }

    private fun triggerQuotaBlock(packageName: String, usedMinutes: Int, limitMinutes: Int) {
        Log.d("QuotaMonitorWorker", "Quota exceeded for $packageName: $usedMinutes/$limitMinutes minutes")
        val intent = Intent("com.karyadex.lockin.QUOTA_EXCEEDED").apply {
            setPackage(applicationContext.packageName)
            putExtra("package_name", packageName)
            putExtra("used_minutes", usedMinutes)
            putExtra("limit_minutes", limitMinutes)
        }
        applicationContext.sendBroadcast(intent)
    }

    private fun getStartOfDayMillis(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
}
