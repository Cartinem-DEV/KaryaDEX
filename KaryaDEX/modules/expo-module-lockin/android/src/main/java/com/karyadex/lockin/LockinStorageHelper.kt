package com.karyadex.lockin

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

data class StoredQuota(
    val packageName: String,
    val dailyLimitMinutes: Int,
    val usedMinutesToday: Int,
    val isActive: Boolean
)

data class StoredRealityCheck(
    val enabled: Boolean,
    val delaySeconds: Int,
    val prompt: String
)

data class StoredSessionState(
    val sessionId: String?,
    val remainingSeconds: Int,
    val totalDuration: Int,
    val isActive: Boolean
)

data class StoredSchedule(
    val scheduleId: String,
    val startTime: String,
    val endTime: String,
    val daysOfWeek: List<Int>,
    val strictMode: String
)

object LockinStorageHelper {
    private const val PREFS_NAME = "karyadex_lockin_prefs"
    private const val KEY_QUOTAS = "quotas_json"
    private const val KEY_LAST_QUOTA_RESET_DATE = "last_quota_reset_date"
    private const val KEY_BLOCKED_PACKAGES = "blocked_packages"
    private const val KEY_WHITELISTED_CHANNELS = "whitelisted_yt_channels"
    private const val KEY_STRICT_MODE = "strict_mode"
    private const val KEY_RC_ENABLED = "rc_enabled"
    private const val KEY_RC_DELAY = "rc_delay_seconds"
    private const val KEY_RC_PROMPT = "rc_prompt"
    private const val KEY_SESSION_ID = "session_id"
    private const val KEY_SESSION_REMAINING = "session_remaining_seconds"
    private const val KEY_SESSION_TOTAL = "session_total_duration"
    private const val KEY_SESSION_ACTIVE = "session_is_active"
    private const val KEY_SCHEDULES = "schedules_json"
    private const val KEY_GRACE_PREFIX = "grace_expiry_"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveBlockedPackages(context: Context, packages: Set<String>) {
        prefs(context).edit().putStringSet(KEY_BLOCKED_PACKAGES, packages.toSet()).apply()
    }

    fun loadBlockedPackages(context: Context): MutableSet<String> {
        return (prefs(context).getStringSet(KEY_BLOCKED_PACKAGES, emptySet()) ?: emptySet()).toMutableSet()
    }

    fun saveWhitelistedChannels(context: Context, channels: Set<String>) {
        prefs(context).edit().putStringSet(KEY_WHITELISTED_CHANNELS, channels.toSet()).apply()
    }

    fun loadWhitelistedChannels(context: Context): MutableSet<String> {
        return (prefs(context).getStringSet(KEY_WHITELISTED_CHANNELS, emptySet()) ?: emptySet()).toMutableSet()
    }

    fun saveStrictMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_STRICT_MODE, mode).apply()
    }

    fun loadStrictMode(context: Context): String {
        return prefs(context).getString(KEY_STRICT_MODE, "none") ?: "none"
    }

    fun saveRealityCheckConfig(context: Context, enabled: Boolean, delaySeconds: Int, prompt: String) {
        prefs(context).edit()
            .putBoolean(KEY_RC_ENABLED, enabled)
            .putInt(KEY_RC_DELAY, delaySeconds.coerceAtLeast(1))
            .putString(KEY_RC_PROMPT, prompt)
            .apply()
    }

    fun loadRealityCheckConfig(context: Context): StoredRealityCheck {
        val p = prefs(context)
        return StoredRealityCheck(
            enabled = p.getBoolean(KEY_RC_ENABLED, false),
            delaySeconds = p.getInt(KEY_RC_DELAY, 10),
            prompt = p.getString(KEY_RC_PROMPT, "Why are you opening this app?") ?: "Why are you opening this app?"
        )
    }

    fun saveActiveSession(
        context: Context,
        sessionId: String?,
        remainingSeconds: Int,
        totalDuration: Int,
        isActive: Boolean
    ) {
        prefs(context).edit()
            .putString(KEY_SESSION_ID, sessionId)
            .putInt(KEY_SESSION_REMAINING, remainingSeconds.coerceAtLeast(0))
            .putInt(KEY_SESSION_TOTAL, totalDuration.coerceAtLeast(0))
            .putBoolean(KEY_SESSION_ACTIVE, isActive)
            .apply()
    }

    fun loadActiveSession(context: Context): StoredSessionState {
        val p = prefs(context)
        return StoredSessionState(
            sessionId = p.getString(KEY_SESSION_ID, null),
            remainingSeconds = p.getInt(KEY_SESSION_REMAINING, 0),
            totalDuration = p.getInt(KEY_SESSION_TOTAL, 0),
            isActive = p.getBoolean(KEY_SESSION_ACTIVE, false)
        )
    }

    fun saveQuotas(context: Context, quotas: List<StoredQuota>) {
        val arr = JSONArray()
        for (q in quotas) {
            val obj = JSONObject()
            obj.put("packageName", q.packageName)
            obj.put("dailyLimitMinutes", q.dailyLimitMinutes)
            obj.put("usedMinutesToday", q.usedMinutesToday)
            obj.put("isActive", q.isActive)
            arr.put(obj)
        }
        prefs(context).edit().putString(KEY_QUOTAS, arr.toString()).apply()
    }

    fun loadQuotas(context: Context): Map<String, StoredQuota> {
        resetQuotasIfNewDay(context)
        val raw = prefs(context).getString(KEY_QUOTAS, null) ?: return emptyMap()
        return try {
            val arr = JSONArray(raw)
            val result = mutableMapOf<String, StoredQuota>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val pkg = obj.optString("packageName", "")
                if (pkg.isBlank()) continue
                result[pkg] = StoredQuota(
                    packageName = pkg,
                    dailyLimitMinutes = obj.optInt("dailyLimitMinutes", 0),
                    usedMinutesToday = obj.optInt("usedMinutesToday", 0),
                    isActive = obj.optBoolean("isActive", false)
                )
            }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun resetQuotasIfNewDay(context: Context) {
        val cal = Calendar.getInstance()
        val today = String.format(
            java.util.Locale.US,
            "%04d-%02d-%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )
        val p = prefs(context)
        val lastReset = p.getString(KEY_LAST_QUOTA_RESET_DATE, "")
        if (lastReset != today) {
            val raw = p.getString(KEY_QUOTAS, null)
            val editor = p.edit().putString(KEY_LAST_QUOTA_RESET_DATE, today)
            if (!raw.isNullOrBlank()) {
                try {
                    val arr = JSONArray(raw)
                    for (i in 0 until arr.length()) {
                        arr.getJSONObject(i).put("usedMinutesToday", 0)
                    }
                    editor.putString(KEY_QUOTAS, arr.toString())
                } catch (_: Exception) {
                    // Ignore malformed cached quota JSON
                }
            }
            editor.apply()
        }
    }

    fun saveSchedules(context: Context, schedules: List<StoredSchedule>) {
        val arr = JSONArray()
        for (s in schedules) {
            val obj = JSONObject()
            obj.put("scheduleId", s.scheduleId)
            obj.put("startTime", s.startTime)
            obj.put("endTime", s.endTime)
            obj.put("strictMode", s.strictMode)
            val daysArr = JSONArray()
            for (d in s.daysOfWeek) daysArr.put(d)
            obj.put("daysOfWeek", daysArr)
            arr.put(obj)
        }
        prefs(context).edit().putString(KEY_SCHEDULES, arr.toString()).apply()
    }

    fun loadSchedules(context: Context): List<StoredSchedule> {
        val raw = prefs(context).getString(KEY_SCHEDULES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<StoredSchedule>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optString("scheduleId", "")
                if (id.isBlank()) continue
                val daysArr = obj.optJSONArray("daysOfWeek") ?: JSONArray()
                val days = mutableListOf<Int>()
                for (j in 0 until daysArr.length()) {
                    days.add(daysArr.optInt(j))
                }
                out.add(
                    StoredSchedule(
                        scheduleId = id,
                        startTime = obj.optString("startTime", ""),
                        endTime = obj.optString("endTime", ""),
                        daysOfWeek = days,
                        strictMode = obj.optString("strictMode", "none")
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun removeScheduleById(context: Context, scheduleId: String) {
        val remaining = loadSchedules(context).filterNot { it.scheduleId == scheduleId }
        saveSchedules(context, remaining)
    }

    fun saveGracePeriod(context: Context, packageName: String, expiryMillis: Long) {
        prefs(context).edit().putLong(KEY_GRACE_PREFIX + packageName, expiryMillis).apply()
    }

    fun clearGracePeriod(context: Context, packageName: String) {
        prefs(context).edit().remove(KEY_GRACE_PREFIX + packageName).apply()
    }

    fun isInGracePeriod(context: Context, packageName: String): Boolean {
        val expiry = prefs(context).getLong(KEY_GRACE_PREFIX + packageName, 0L)
        if (expiry <= 0L) return false
        if (expiry <= System.currentTimeMillis()) {
            clearGracePeriod(context, packageName)
            return false
        }
        return true
    }
}
