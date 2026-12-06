package com.karyadex.lockin

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.CountDownTimer
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity

/**
 * Reality Check Overlay Activity - Shows a breathing countdown and intent prompt
 * before allowing temporary access to a restricted app.
 */
class RealityCheckActivity : AppCompatActivity() {

    private var countdownSeconds: Int = 10
    private var promptQuestion: String = "Why are you opening this app?"
    private var targetPackageName: String = ""
    private var intentReason: String = ""

    private lateinit var countdownText: TextView
    private lateinit var promptText: TextView
    private lateinit var intentInput: EditText
    private lateinit var continueButton: Button
    private lateinit var closeAppButton: Button
    private lateinit var progressRing: ProgressBar

    private var countdownTimer: CountDownTimer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reality_check)

        countdownSeconds = intent.getIntExtra("delay_seconds", 10).coerceAtLeast(1)
        promptQuestion = intent.getStringExtra("prompt_question") ?: "Why are you opening this app?"
        targetPackageName = intent.getStringExtra("package_name") ?: ""

        countdownText = findViewById(R.id.countdown_text)
        promptText = findViewById(R.id.prompt_text)
        intentInput = findViewById(R.id.intent_input)
        continueButton = findViewById(R.id.continue_button)
        closeAppButton = findViewById(R.id.close_app_button)
        progressRing = findViewById(R.id.progress_ring)

        promptText.text = promptQuestion
        continueButton.isEnabled = false
        continueButton.alpha = 0.5f

        continueButton.setOnClickListener {
            intentReason = intentInput.text.toString().trim()
            val graceMinutes = 5
            if (targetPackageName.isNotBlank()) {
                val expiry = System.currentTimeMillis() + (graceMinutes * 60_000L)
                LockinStorageHelper.saveGracePeriod(applicationContext, targetPackageName, expiry)
                val graceIntent = Intent(BlockingService.ACTION_REALITY_CHECK_CONTINUE).apply {
                    setPackage(applicationContext.packageName)
                    putExtra("package_name", targetPackageName)
                    putExtra("grace_minutes", graceMinutes)
                }
                applicationContext.sendBroadcast(graceIntent)
            }
            finishWithResult(Activity.RESULT_OK)
        }

        closeAppButton.setOnClickListener {
            returnToKaryaDex()
            finishWithResult(Activity.RESULT_CANCELED)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (continueButton.isEnabled) {
                    returnToKaryaDex()
                    finishWithResult(Activity.RESULT_CANCELED)
                }
            }
        })

        startCountdown()
    }

    private fun returnToKaryaDex() {
        val launchIntent = packageManager.getLaunchIntentForPackage(applicationContext.packageName)
            ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        try {
            startActivity(launchIntent)
        } catch (_: Exception) {
            // Best effort refocus
        }
    }

    private fun startCountdown() {
        val totalMs = countdownSeconds.toLong() * 1000L
        progressRing.max = countdownSeconds

        countdownTimer = object : CountDownTimer(totalMs, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val remaining = ((millisUntilFinished / 1000L).toInt() + 1).coerceAtLeast(1)
                countdownText.text = remaining.toString()
                progressRing.progress = (countdownSeconds - remaining + 1).coerceIn(0, countdownSeconds)
            }

            override fun onFinish() {
                countdownText.text = "0"
                progressRing.progress = countdownSeconds
                continueButton.isEnabled = true
                continueButton.alpha = 1f
                continueButton.text = "Continue to App (5 min pass)"
            }
        }.start()
    }

    private fun finishWithResult(resultCode: Int) {
        countdownTimer?.cancel()
        val resultIntent = Intent().apply {
            putExtra("package_name", targetPackageName)
            putExtra("intent_reason", intentReason)
            putExtra("result_code", resultCode)
        }
        setResult(resultCode, resultIntent)
        finish()
    }

    override fun onDestroy() {
        countdownTimer?.cancel()
        super.onDestroy()
    }
}
