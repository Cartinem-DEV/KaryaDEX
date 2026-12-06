package com.karyadex.lockin

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class OverlayManager(context: Context, windowManager: WindowManager) {
    private val appContext: Context = context.applicationContext
    private val windowManager: WindowManager = windowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlayView: View? = null
    private var isShowing = false

    private fun buildOverlayView(blockedPackage: String?, message: String?): LinearLayout {
        val container = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#F205070B"))
            val pad = (32 * appContext.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        val badge = TextView(appContext).apply {
            text = "KARYADEX LOCKIN SHIELD"
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
        }

        val title = TextView(appContext).apply {
            text = "Stay Locked In"
            setTextColor(Color.WHITE)
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 12)
        }

        val subtitle = TextView(appContext).apply {
            val pkgLabel = blockedPackage?.substringAfterLast('.') ?: "This app"
            text = message ?: "$pkgLabel is blocked during your active study session."
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 40)
        }

        val returnBtn = Button(appContext).apply {
            text = "Return to KaryaDEX"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#7C3AED"))
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            isAllCaps = false
            setPadding(48, 24, 48, 24)
            setOnClickListener {
                hideOverlay()
                val launchIntent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)
                    ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                try {
                    appContext.startActivity(launchIntent)
                } catch (e: Exception) {
                    Log.w("OverlayManager", "Unable to launch app from shield", e)
                }
            }
        }

        container.addView(badge)
        container.addView(title)
        container.addView(subtitle)
        container.addView(returnBtn)
        return container
    }

    fun showOverlay(blockedPackage: String? = null, message: String? = null) {
        mainHandler.post {
            if (isShowing) return@post
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(appContext)) {
                Log.w("OverlayManager", "Overlay permission missing, skipping shield")
                return@post
            }

            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }

            try {
                val view = buildOverlayView(blockedPackage, message)
                windowManager.addView(view, params)
                overlayView = view
                isShowing = true
            } catch (e: Exception) {
                Log.e("OverlayManager", "Failed to show overlay", e)
                isShowing = false
                overlayView = null
            }
        }
    }

    fun hideOverlay() {
        mainHandler.post {
            val view = overlayView
            if (isShowing && view != null) {
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {
                    // View already detached
                }
            }
            overlayView = null
            isShowing = false
        }
    }

    fun isShowing(): Boolean = isShowing
}
