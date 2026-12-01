package com.devotional.phynex

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.devotional.phynex.views.SpeedStripesView

class SplashActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeLogoHelper.initTheme(this)
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            splashScreen.setOnExitAnimationListener { splashView ->
                splashView.remove()
            }
        }
        InsetsHelper.enableEdgeToEdge(this, lightStatusBar = false)
        setContentView(R.layout.activity_splash)

        val splashCenterGroup = findViewById<View>(R.id.splashCenterGroup)
        val speedStripesView = findViewById<SpeedStripesView>(R.id.speedStripesView)
        val creditsTextView = findViewById<TextView>(R.id.creditsTextView)

        // 1. Initial State: Center group starts below the screen with speed stripes
        splashCenterGroup.translationY = 950f
        splashCenterGroup.alpha = 0f
        creditsTextView.alpha = 0f

        // Start racing wind speed stripes
        speedStripesView.startSpeedAnimation()

        // 2. Animate icon and title from bottom to center (thrust push)
        splashCenterGroup.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(850)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .withEndAction {
                // Fade out speed lines once icon reaches center
                speedStripesView.fadeOut(400)
            }
            .start()

        creditsTextView.animate()
            .alpha(1f)
            .setDuration(600)
            .setStartDelay(500)
            .start()

        // 3. Wait in center for 3.0 seconds, then rocket upward to top
        handler.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed

            // Activate wind speed stripes pushing to top
            speedStripesView.visibility = View.VISIBLE
            speedStripesView.alpha = 1f
            speedStripesView.startSpeedAnimation()

            splashCenterGroup.animate()
                .translationY(-1300f)
                .alpha(0f)
                .setDuration(450)
                .setInterpolator(AccelerateInterpolator(1.8f))
                .start()

            creditsTextView.animate()
                .alpha(0f)
                .setDuration(300)
                .start()

            // 4. Move to Home / Onboarding screen
            handler.postDelayed({
                if (isFinishing || isDestroyed) return@postDelayed
                val onboardingDone = getSharedPreferences(OnboardingActivity.PREFS_NAME, MODE_PRIVATE)
                    .getBoolean(OnboardingActivity.KEY_COMPLETED, false)
                val targetActivity = if (onboardingDone) {
                    WifiDirectActivity::class.java
                } else {
                    OnboardingActivity::class.java
                }
                startActivity(Intent(this, targetActivity))
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
                finish()
            }, 420L)

        }, 3850L) // 850ms entrance + 3000ms wait in center
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
