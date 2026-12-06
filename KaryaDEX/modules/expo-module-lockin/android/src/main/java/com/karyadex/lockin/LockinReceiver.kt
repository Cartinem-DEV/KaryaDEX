package com.karyadex.lockin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class LockinReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                val persistedSchedules = LockinStorageHelper.loadSchedules(context)
                if (persistedSchedules.isNotEmpty()) {
                    LockinModule.scheduleNativeAlarms(context, persistedSchedules)
                }
            }
            LockinService.ACTION_PAUSE -> {
                LockinModule.onPauseAction(context)
            }
            LockinService.ACTION_ABANDON -> {
                LockinModule.onAbandonAction(context)
            }
        }
    }
}
