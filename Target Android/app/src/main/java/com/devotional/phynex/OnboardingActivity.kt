package com.devotional.phynex

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2

class OnboardingActivity : AppCompatActivity() {

    companion object {
        const val PREFS_NAME = "target_onboarding"
        const val KEY_COMPLETED = "completed"
    }

    private data class OnboardingPage(
        @DrawableRes val illustrationRes: Int,
        val title: String,
        val subtitle: String
    )

    private val pages = listOf(
        OnboardingPage(
            illustrationRes = R.drawable.illu_onboarding_1_share,
            title = "Share Files Instantly",
            subtitle = "Transfer files between nearby devices without internet."
        ),
        OnboardingPage(
            illustrationRes = R.drawable.illu_onboarding_2_pc,
            title = "Transfer to PC",
            subtitle = "Access and manage your phone files on your computer."
        ),
        OnboardingPage(
            illustrationRes = R.drawable.illu_onboarding_3_secure,
            title = "Private & Secure",
            subtitle = "Direct device-to-device transfer with no cloud upload."
        )
    )

    private lateinit var viewPager: ViewPager2
    private lateinit var btnSkip: TextView
    private lateinit var btnNext: TextView
    private lateinit var dots: List<View>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_onboarding)
        supportActionBar?.hide()
        InsetsHelper.enableEdgeToEdge(this, lightStatusBar = true)
        InsetsHelper.applySystemBarsPadding(findViewById(R.id.onboardingRoot))

        viewPager = findViewById(R.id.vpOnboarding)
        btnSkip = findViewById(R.id.btnOnboardingSkip)
        btnNext = findViewById(R.id.btnOnboardingNext)
        dots = listOf(
            findViewById(R.id.dotOnboarding0),
            findViewById(R.id.dotOnboarding1),
            findViewById(R.id.dotOnboarding2)
        )

        viewPager.adapter = OnboardingAdapter(pages)
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updatePageChrome(position)
            }
        })

        btnSkip.setOnClickListener {
            completeAndOpenHome()
        }

        btnNext.setOnClickListener {
            val nextIdx = viewPager.currentItem + 1
            if (nextIdx < pages.size) {
                viewPager.setCurrentItem(nextIdx, true)
            } else {
                completeAndOpenHome()
            }
        }

        updatePageChrome(0)
    }

    private fun updatePageChrome(position: Int) {
        val density = resources.displayMetrics.density
        val activeW = (18 * density).toInt()
        val inactiveW = (7 * density).toInt()

        dots.forEachIndexed { idx, dot ->
            val active = idx == position
            val lp = dot.layoutParams
            lp.width = if (active) activeW else inactiveW
            dot.layoutParams = lp
            dot.setBackgroundResource(
                if (active) R.drawable.bg_onboarding_dot_active else R.drawable.bg_onboarding_dot_inactive
            )
        }

        btnNext.text = if (position == pages.lastIndex) "Get Started" else "Next →"
    }

    private fun completeAndOpenHome() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_COMPLETED, true)
            .apply()
        startActivity(Intent(this, WifiDirectActivity::class.java))
        finish()
    }

    private class OnboardingAdapter(
        private val items: List<OnboardingPage>
    ) : RecyclerView.Adapter<OnboardingAdapter.PageHolder>() {

        class PageHolder(view: View) : RecyclerView.ViewHolder(view) {
            val ivIllu: ImageView = view.findViewById(R.id.ivOnboardingIllustration)
            val tvTitle: TextView = view.findViewById(R.id.tvOnboardingTitle)
            val tvSubtitle: TextView = view.findViewById(R.id.tvOnboardingSubtitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_onboarding_page, parent, false)
            return PageHolder(view)
        }

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            val item = items[position]
            holder.ivIllu.setImageResource(item.illustrationRes)
            holder.tvTitle.text = item.title
            holder.tvSubtitle.text = item.subtitle
        }

        override fun getItemCount(): Int = items.size
    }
}

