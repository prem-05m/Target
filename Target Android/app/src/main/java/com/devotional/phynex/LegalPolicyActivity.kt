package com.devotional.phynex

import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.devotional.phynex.views.FloatingParticlesView

class LegalPolicyActivity : AppCompatActivity() {

    private lateinit var particlesView: FloatingParticlesView

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (ev != null && ::particlesView.isInitialized) {
            particlesView.updateTouchPoint(
                ev.rawX,
                ev.rawY,
                ev.actionMasked == MotionEvent.ACTION_DOWN || ev.actionMasked == MotionEvent.ACTION_MOVE
            )
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isDark = ThemeLogoHelper.isDarkModeEnabled(this)
        InsetsHelper.enableEdgeToEdge(this, lightStatusBar = !isDark)
        supportActionBar?.hide()

        val rootBg = ContextCompat.getColor(this, R.color.home_clean_bg)
        val textPrimary = ContextCompat.getColor(this, R.color.screen_text)
        val textSecondary = ContextCompat.getColor(this, R.color.screen_secondary_text)
        val accentBlue = if (isDark) 0xFF38BDF8.toInt() else 0xFF0070F3.toInt()
        val accentRed = 0xFFEF4444.toInt()
        val emerald = if (isDark) 0xFF34D399.toInt() else 0xFF059669.toInt()
        val amber = if (isDark) 0xFFFBBF24.toInt() else 0xFFD97706.toInt()
        val violet = if (isDark) 0xFFA78BFA.toInt() else 0xFF7C3AED.toInt()
        val dp = resources.displayMetrics.density

        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
        val versionCode = try {
            val info = packageManager.getPackageInfo(packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        } catch (_: Exception) {
            1L
        }

        val rootFrame = FrameLayout(this).apply {
            setBackgroundColor(rootBg)
        }

        particlesView = FloatingParticlesView(this).apply {
            configure(
                mode = FloatingParticlesView.MotionMode.HOME,
                showWatermark = true,
                theme = FloatingParticlesView.ThemeType.SHARE
            )
            setWatermarkDrawable(R.mipmap.ic_launcher_foreground)
        }
        rootFrame.addView(
            particlesView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setPadding((18 * dp).toInt(), (12 * dp).toInt(), (18 * dp).toInt(), (18 * dp).toInt())
        }
        InsetsHelper.applySystemBarsPadding(container, applyTop = true, applyBottom = true)

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (4 * dp).toInt(), 0, (14 * dp).toInt())
        }
        val backBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_m3_arrow_back)
            setColorFilter(textPrimary)
            setBackgroundResource(R.drawable.bg_drawer_button_glass)
            layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt()).apply {
                marginEnd = (12 * dp).toInt()
            }
            setOnClickListener { finish() }
        }
        val titleTxt = TextView(this).apply {
            text = "🛡️  Privacy Policy & Terms"
            textSize = 20f
            setTextColor(textPrimary)
            setTypeface(null, Typeface.BOLD)
        }
        headerRow.addView(backBtn)
        headerRow.addView(titleTxt)
        container.addView(headerRow)

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = ScrollView.OVER_SCROLL_IF_CONTENT_SCROLLS
        }

        val ssb = SpannableStringBuilder()

        fun appendStyled(text: String, color: Int, bold: Boolean = false, relSize: Float = 1f) {
            val start = ssb.length
            ssb.append(text)
            val end = ssb.length
            ssb.setSpan(ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold) {
                ssb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (relSize != 1f) {
                ssb.setSpan(RelativeSizeSpan(relSize), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

        // App Identity Banner
        appendStyled("⚡ TARGET — High-Speed Offline Transfer\n", accentBlue, bold = true, relSize = 1.24f)
        appendStyled("Built by ", textSecondary)
        appendStyled("PhyneX.in", textPrimary, bold = true)
        appendStyled("  •  App v$versionName (Code $versionCode)\n\n", emerald, bold = true)

        // PRIVACY POLICY
        appendStyled("🔐 PRIVACY POLICY\n", accentRed, bold = true, relSize = 1.18f)
        appendStyled("Your files, chats, and voice notes stay 100% inside your room — zero servers, zero cloud uploads.\n\n", textSecondary)

        appendStyled("1. 📡 100% Offline Peer-to-Peer Transfer\n", accentBlue, bold = true, relSize = 1.07f)
        appendStyled("• Transfers happen directly between your nearby devices over ", textSecondary)
        appendStyled("Wi-Fi Direct, Mobile Hotspot, or Local LAN", textPrimary, bold = true)
        appendStyled(" using local TCP sockets (", textSecondary)
        appendStyled("ports 8778 & 8779", emerald, bold = true)
        appendStyled(").\n• No data ever touches external internet or cloud servers.\n\n", textSecondary)

        appendStyled("2. 🚫 Zero Tracking & Zero Accounts\n", emerald, bold = true, relSize = 1.07f)
        appendStyled("• No login, phone number, email, or account registration required.\n", textSecondary)
        appendStyled("• Zero analytics SDKs, ad identifiers, telemetry beacons, or background GPS history collection.\n\n", textSecondary)

        appendStyled("3. 📁 Real-Time App Permissions Explained\n", amber, bold = true, relSize = 1.07f)
        appendStyled("• Photos, Videos, Music & Files: ", textPrimary, bold = true)
        appendStyled("Accessed strictly when you select items to share or save incoming files to ", textSecondary)
        appendStyled("Downloads/Target", accentBlue, bold = true)
        appendStyled(".\n• Nearby Wi-Fi Devices / Location: ", textPrimary, bold = true)
        appendStyled("Required solely by Android OS Wi-Fi Direct (P2P) & NSD/UDP discovery to detect phones and Windows PCs near you.\n", textSecondary)
        appendStyled("• Microphone: ", textPrimary, bold = true)
        appendStyled("Activated only while you record a voice note inside Chats.\n\n", textSecondary)

        appendStyled("4. 💾 Local Chat & History Storage\n", violet, bold = true, relSize = 1.07f)
        appendStyled("• Transfer logs, queued offline messages, and shared media remain stored privately on your own device unless deleted by you.\n\n", textSecondary)

        // TERMS & CONDITIONS
        appendStyled("📜 TERMS & CONDITIONS\n", accentRed, bold = true, relSize = 1.18f)

        appendStyled("✅ 1. Authorized Sharing\n", emerald, bold = true, relSize = 1.07f)
        appendStyled("• Please verify the recipient device name before approving or starting a high-speed transfer.\n", textSecondary)
        appendStyled("• You are responsible for ensuring permission to distribute any content shared via TARGET.\n\n", textSecondary)

        appendStyled("⚠️ 2. Software Warranty & Backups\n", amber, bold = true, relSize = 1.07f)
        appendStyled("• TARGET is provided \"AS IS\" without express or implied warranties. Always retain backups of irreplaceable files before deleting originals.\n\n", textSecondary)

        appendStyled("📩 Support & Contact\n", accentBlue, bold = true, relSize = 1.07f)
        appendStyled("Official Support: ", textSecondary)
        appendStyled("support@phynex.in\n", textPrimary, bold = true)
        appendStyled("© PhyneX.in — Crafted for Fast Offline Sharing.", textSecondary)

        val contentCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_drawer_button_glass)
            setPadding((18 * dp).toInt(), (18 * dp).toInt(), (18 * dp).toInt(), (18 * dp).toInt())
        }
        val bodyTxt = TextView(this).apply {
            textSize = 14f
            setLineSpacing(5 * dp, 1.04f)
            text = ssb
        }
        contentCard.addView(bodyTxt)
        scroll.addView(contentCard)
        container.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        rootFrame.addView(
            container,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        setContentView(rootFrame)
    }
}
