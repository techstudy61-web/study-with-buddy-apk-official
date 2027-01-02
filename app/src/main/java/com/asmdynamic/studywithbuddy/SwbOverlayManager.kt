package com.asmdynamic.studywithbuddy

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

class SwbOverlayManager(private val context: Context) {

    var onOverlayClosed: (() -> Unit)? = null
    var onOverlayCommand: ((String) -> Unit)? = null

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var timerRootView: LinearLayout? = null
    private var timerParams: WindowManager.LayoutParams? = null
    private var timerTitleView: TextView? = null
    private var timerBadgeView: TextView? = null
    private var timerClockView: TextView? = null
    private var timerSubView: TextView? = null
    private var timerDotView: View? = null
    private var progressFillView: View? = null
    private var progressTrackView: FrameLayout? = null
    private var controlsRowView: LinearLayout? = null
    private var pauseBtnView: TextView? = null

    // Cached drawables to prevent per-second object allocations during timer ticks
    private var rootBgDrawable: GradientDrawable? = null
    private var dotBgDrawable: GradientDrawable? = null
    private var badgeBgDrawable: GradientDrawable? = null
    private var fillBgDrawable: GradientDrawable? = null
    private var pauseBtnBgDrawable: GradientDrawable? = null
    private var lastAppliedAccent: Int = Int.MIN_VALUE
    private var lastAppliedDotColor: Int = Int.MIN_VALUE

    private var snapAnimator: ValueAnimator? = null
    private var controlsExpanded: Boolean = false

    // Live OS-level widget state (keeps ticking even when WebView is backgrounded)
    private var widgetKind: String = "timer"
    private var widgetSubject: String = "Deep Focus"
    private var widgetAccentHex: String = "#10B981"
    private var widgetIsRunning: Boolean = true
    private var widgetStrictMode: Boolean = false
    private var widgetXpMultiplier: Int = 1
    private var widgetMode: String = "focus"
    private var widgetEndsAtMs: Long? = null
    private var widgetRemainingSec: Long = 1500L
    private var widgetTotalSec: Long = 1500L
    private var widgetNoteText: String = ""
    private var widgetSecondaryText: String = ""
    private var widgetStreakDays: Int = 1
    private var staticTimeOverride: String? = null

    private var roastRootView: LinearLayout? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (timerRootView == null) return
            renderCurrentWidgetState()
            if (widgetIsRunning && widgetEndsAtMs != null && (widgetKind == "timer" || widgetKind == "countdown")) {
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    private fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt()
    }

    private fun safeTopInsetPx(): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusBarH = if (resId > 0) context.resources.getDimensionPixelSize(resId) else dp(32)
        return statusBarH + dp(8)
    }

    private fun parseColorSafe(hex: String, fallback: Int): Int {
        return try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun formatClock(seconds: Long): String {
        val safe = max(0L, seconds)
        val days = safe / 86400L
        val hrs = (safe % 86400L) / 3600L
        val mins = (safe % 3600L) / 60L
        val secs = safe % 60L
        return when {
            days > 0L -> String.format(Locale.US, "%dd %02dh %02dm", days, hrs, mins)
            hrs > 0L -> String.format(Locale.US, "%02d:%02d:%02d", hrs, mins, secs)
            else -> String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    private fun computeLiveRemainingSec(): Long {
        val endMs = widgetEndsAtMs
        return if (widgetIsRunning && endMs != null) {
            max(0L, ceil((endMs - System.currentTimeMillis()) / 1000.0).toLong())
        } else {
            max(0L, widgetRemainingSec)
        }
    }

    private fun triggerHapticAlert() {
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator?.hasVibrator() == true) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(95L, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            }
        } catch (_: Exception) {
            // Silent fallback if OEM restricts vibration
        }
    }

    fun showOrUpdateCustomWidget(payloadJson: String) {
        mainHandler.post {
            if (!Settings.canDrawOverlays(context)) return@post
            try {
                val obj = JSONObject(payloadJson)
                staticTimeOverride = null
                widgetKind = obj.optString("widgetKind", "timer").ifBlank { "timer" }
                widgetSubject = obj.optString("subject", obj.optString("label", "Deep Focus")).ifBlank { "Deep Focus" }
                widgetMode = obj.optString("mode", "focus").ifBlank { "focus" }
                widgetStrictMode = obj.optBoolean("strictMode", false)
                widgetXpMultiplier = obj.optInt("xpMultiplier", if (widgetStrictMode) 2 else 1)
                widgetIsRunning = obj.optBoolean("isRunning", true)
                widgetRemainingSec = max(0L, obj.optLong("remainingSec", 1500L))
                widgetTotalSec = max(1L, obj.optLong("totalSec", max(1L, widgetRemainingSec)))
                widgetEndsAtMs = if (!obj.isNull("endsAtMs")) {
                    val raw = obj.optLong("endsAtMs", -1L)
                    if (raw > 0L) raw else null
                } else {
                    null
                }
                widgetNoteText = obj.optString("noteText", "")
                widgetSecondaryText = obj.optString("secondaryText", "")
                widgetStreakDays = max(0, obj.optInt("streakDays", 1))

                val fallbackAccent = when {
                    widgetMode == "break" -> "#F59E0B"
                    widgetMode == "gym_rest" -> "#A3E635"
                    widgetStrictMode -> "#D4AF37"
                    widgetKind == "countdown" -> "#22D3EE"
                    widgetKind == "note" -> "#A78BFA"
                    else -> "#10B981"
                }
                widgetAccentHex = obj.optString("accentHex", obj.optString("accent", fallbackAccent))
                    .ifBlank { fallbackAccent }
            } catch (_: Exception) {
                // Keep previous safe defaults on malformed JSON
            }

            ensureFloatingWidgetView()
            renderCurrentWidgetState()
            restartTickerIfNeeded()
        }
    }

    fun showOrUpdateFloatingTimer(
        timeText: String,
        label: String,
        accentHex: String,
        isRunning: Boolean
    ) {
        mainHandler.post {
            if (!Settings.canDrawOverlays(context)) return@post
            widgetKind = "timer"
            widgetSubject = label.ifBlank { "Deep Focus" }
            widgetAccentHex = accentHex.ifBlank { "#10B981" }
            widgetIsRunning = isRunning
            widgetEndsAtMs = null
            staticTimeOverride = timeText.ifBlank { "25:00" }

            ensureFloatingWidgetView()
            renderCurrentWidgetState()
            mainHandler.removeCallbacks(tickRunnable)
        }
    }

    private fun restartTickerIfNeeded() {
        mainHandler.removeCallbacks(tickRunnable)
        if (timerRootView != null && widgetIsRunning && widgetEndsAtMs != null && (widgetKind == "timer" || widgetKind == "countdown")) {
            mainHandler.postDelayed(tickRunnable, 1000L)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureFloatingWidgetView() {
        if (timerRootView != null) return

        val accentColor = parseColorSafe(widgetAccentHex, Color.parseColor("#10B981"))
        lastAppliedAccent = accentColor
        lastAppliedDotColor = accentColor

        val rootBg = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(Color.parseColor("#F006110E"))
            setStroke(dp(2), accentColor)
        }
        val dotBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(accentColor)
        }
        val badgeBg = GradientDrawable().apply {
            cornerRadius = dp(99).toFloat()
            setColor(Color.argb(46, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
        }
        val fillBg = GradientDrawable().apply {
            cornerRadius = dp(99).toFloat()
            setColor(accentColor)
        }
        val pauseBg = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(accentColor)
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = rootBg
            elevation = dp(12).toFloat()
            alpha = 0f
            scaleX = 0.88f
            scaleY = 0.88f
        }

        // Top Header Row: Glowing dot + Title + Mode/XP Badge + Quick Close
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginEnd = dp(7)
            }
            background = dotBg
        }

        val titleTv = TextView(context).apply {
            text = widgetSubject
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#CBD5E1"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        }

        val badgeTv = TextView(context).apply {
            text = "LIVE"
            textSize = 8.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FEF08A"))
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = badgeBg
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6)
            }
        }

        val closeTv = TextView(context).apply {
            text = "✕"
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(5), dp(2), dp(2), dp(2))
            setOnClickListener { hideFloatingTimer(notifyClosed = true) }
        }

        headerRow.addView(dot)
        headerRow.addView(titleTv)
        headerRow.addView(badgeTv)
        headerRow.addView(closeTv)

        // Main Display (Clock / Streak / Note)
        val clockTv = TextView(context).apply {
            text = "25:00"
            textSize = 20f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(3), 0, dp(2))
        }

        val subTv = TextView(context).apply {
            text = ""
            textSize = 9.5f
            setTextColor(Color.parseColor("#94A3B8"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }

        // Sleek Progress Bar
        val track = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(172), dp(4)).apply {
                topMargin = dp(5)
            }
            background = GradientDrawable().apply {
                cornerRadius = dp(99).toFloat()
                setColor(Color.parseColor("#24FFFFFF"))
            }
        }

        val fill = View(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(12), FrameLayout.LayoutParams.MATCH_PARENT)
            background = fillBg
        }
        track.addView(fill)

        // Tap-to-Expand Controls Row
        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(7)
            }
        }

        val pauseBtn = TextView(context).apply {
            text = "Pause"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#041E16"))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = pauseBg
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener {
                if (widgetStrictMode && widgetIsRunning) {
                    openStudyWithBuddy()
                } else {
                    onOverlayCommand?.invoke("toggle_pause")
                }
            }
        }

        val openBtn = TextView(context).apply {
            text = "Open App ↗"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#1E293B"))
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                openStudyWithBuddy()
            }
        }

        controlsRow.addView(pauseBtn)
        controlsRow.addView(openBtn)

        root.addView(headerRow)
        root.addView(clockTv)
        root.addView(subTv)
        root.addView(track)
        root.addView(controlsRow)

        val initialTopY = max(safeTopInsetPx() + dp(12), dp(128))
        val params = WindowManager.LayoutParams(
            dp(198),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(10)
            y = initialTopY
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f

        root.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val metrics = context.resources.displayMetrics
                    val minY = safeTopInsetPx()
                    val viewH = if (root.height > 0) root.height else dp(96)
                    val maxY = max(minY + dp(40), metrics.heightPixels - viewH - dp(56))
                    params.x = startX + (event.rawX - touchX).toInt()
                    params.y = (startY + (event.rawY - touchY).toInt()).coerceIn(minY, maxY)
                    try {
                        if (root.isAttachedToWindow) {
                            windowManager.updateViewLayout(root, params)
                        }
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = abs(event.rawX - touchX) + abs(event.rawY - touchY)
                    if (moved < dp(10)) {
                        toggleExpandedControls()
                    } else {
                        snapToNearestEdge(root, params)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    snapToNearestEdge(root, params)
                    true
                }
                else -> false
            }
        }

        try {
            windowManager.addView(root, params)
            timerRootView = root
            timerParams = params
            timerTitleView = titleTv
            timerBadgeView = badgeTv
            timerClockView = clockTv
            timerSubView = subTv
            timerDotView = dot
            progressTrackView = track
            progressFillView = fill
            controlsRowView = controlsRow
            pauseBtnView = pauseBtn
            rootBgDrawable = rootBg
            dotBgDrawable = dotBg
            badgeBgDrawable = badgeBg
            fillBgDrawable = fillBg
            pauseBtnBgDrawable = pauseBg
            controlsExpanded = false

            root.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220L)
                .setInterpolator(OvershootInterpolator(1.08f))
                .start()
        } catch (_: Exception) {
        }
    }

    private fun toggleExpandedControls() {
        controlsExpanded = !controlsExpanded
        controlsRowView?.visibility = if (controlsExpanded) View.VISIBLE else View.GONE
        timerRootView?.let { view ->
            timerParams?.let { params ->
                try {
                    if (view.isAttachedToWindow) {
                        windowManager.updateViewLayout(view, params)
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun snapToNearestEdge(view: View, params: WindowManager.LayoutParams) {
        val metrics = context.resources.displayMetrics
        val margin = dp(10)
        val viewWidth = if (view.width > 0) view.width else dp(198)
        val centerX = params.x + viewWidth / 2
        val targetX = if (centerX < metrics.widthPixels / 2) {
            margin
        } else {
            max(margin, metrics.widthPixels - viewWidth - margin)
        }

        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 210L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                try {
                    if (timerRootView === view && view.isAttachedToWindow) {
                        windowManager.updateViewLayout(view, params)
                    }
                } catch (_: Exception) {
                }
            }
            start()
        }
    }

    private fun renderCurrentWidgetState() {
        if (timerRootView == null) return
        val accentColor = parseColorSafe(widgetAccentHex, Color.parseColor("#10B981"))
        val dotColor = when {
            widgetKind == "note" -> accentColor
            widgetIsRunning -> accentColor
            else -> Color.parseColor("#F59E0B")
        }

        // Mutate cached drawables only when colors actually change (zero GC churn)
        if (accentColor != lastAppliedAccent) {
            lastAppliedAccent = accentColor
            rootBgDrawable?.setStroke(dp(2), accentColor)
            badgeBgDrawable?.setColor(
                Color.argb(46, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            )
            fillBgDrawable?.setColor(accentColor)
            pauseBtnBgDrawable?.setColor(accentColor)
        }

        if (dotColor != lastAppliedDotColor) {
            lastAppliedDotColor = dotColor
            dotBgDrawable?.setColor(dotColor)
        }

        timerTitleView?.text = widgetSubject.ifBlank { "Study With Buddy" }

        val badgeLabel = when {
            widgetKind == "note" -> "NOTE"
            widgetKind == "streak" -> "STREAK"
            widgetKind == "countdown" -> "EXAM"
            widgetStrictMode && widgetMode == "focus" && widgetXpMultiplier >= 2 -> "2× XP"
            widgetMode == "break" -> "BREAK"
            widgetMode == "gym_rest" -> "REST"
            widgetIsRunning -> "LIVE"
            else -> "PAUSED"
        }
        timerBadgeView?.text = badgeLabel

        val remSec = computeLiveRemainingSec()
        val pct = if (widgetTotalSec > 0L) {
            ((widgetTotalSec - remSec).toFloat() / widgetTotalSec.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

        when (widgetKind) {
            "note" -> {
                timerClockView?.textSize = 13f
                timerClockView?.typeface = Typeface.DEFAULT_BOLD
                timerClockView?.setTextColor(Color.parseColor("#F8FAFC"))
                timerClockView?.text = widgetNoteText.ifBlank { "Stay focused!" }
                timerSubView?.visibility = View.GONE
                progressTrackView?.visibility = View.GONE
                pauseBtnView?.visibility = View.GONE
            }
            "streak" -> {
                timerClockView?.textSize = 18f
                timerClockView?.typeface = Typeface.MONOSPACE
                timerClockView?.setTypeface(timerClockView?.typeface, Typeface.BOLD)
                timerClockView?.setTextColor(accentColor)
                timerClockView?.text = "${widgetStreakDays}d Streak 🔥"
                if (widgetSecondaryText.isNotBlank()) {
                    timerSubView?.text = widgetSecondaryText
                    timerSubView?.visibility = View.VISIBLE
                } else {
                    timerSubView?.visibility = View.GONE
                }
                progressTrackView?.visibility = View.VISIBLE
                pauseBtnView?.visibility = View.GONE
            }
            "countdown" -> {
                timerClockView?.textSize = 17f
                timerClockView?.typeface = Typeface.MONOSPACE
                timerClockView?.setTypeface(timerClockView?.typeface, Typeface.BOLD)
                timerClockView?.setTextColor(accentColor)
                timerClockView?.text = formatClock(remSec)
                if (widgetSecondaryText.isNotBlank()) {
                    timerSubView?.text = widgetSecondaryText
                    timerSubView?.visibility = View.VISIBLE
                } else {
                    timerSubView?.visibility = View.GONE
                }
                progressTrackView?.visibility = View.VISIBLE
                pauseBtnView?.visibility = View.GONE
            }
            else -> {
                timerClockView?.textSize = 21f
                timerClockView?.typeface = Typeface.MONOSPACE
                timerClockView?.setTypeface(timerClockView?.typeface, Typeface.BOLD)
                timerClockView?.setTextColor(Color.WHITE)
                timerClockView?.text = staticTimeOverride ?: formatClock(remSec)
                timerSubView?.visibility = View.GONE
                progressTrackView?.visibility = View.VISIBLE
                pauseBtnView?.visibility = View.VISIBLE
                pauseBtnView?.text = when {
                    widgetStrictMode && widgetIsRunning -> "Locked"
                    widgetIsRunning -> "Pause"
                    else -> "Resume"
                }
            }
        }

        // Reuse existing progress bar LayoutParams cleanly
        val trackW = dp(172)
        val fillW = max(dp(8), (trackW * pct).toInt())
        progressFillView?.let { fill ->
            val lp = fill.layoutParams
            if (lp != null && lp.width != fillW) {
                lp.width = fillW
                fill.layoutParams = lp
            }
        }
    }

    fun hideFloatingTimer(notifyClosed: Boolean = true) {
        mainHandler.post {
            mainHandler.removeCallbacks(tickRunnable)
            snapAnimator?.cancel()
            snapAnimator = null
            val wasVisible = timerRootView != null
            timerRootView?.let { view ->
                try {
                    if (view.isAttachedToWindow) {
                        windowManager.removeView(view)
                    }
                } catch (_: Exception) {
                }
            }
            timerRootView = null
            timerParams = null
            timerTitleView = null
            timerBadgeView = null
            timerClockView = null
            timerSubView = null
            timerDotView = null
            progressTrackView = null
            progressFillView = null
            controlsRowView = null
            pauseBtnView = null
            rootBgDrawable = null
            dotBgDrawable = null
            badgeBgDrawable = null
            fillBgDrawable = null
            pauseBtnBgDrawable = null
            lastAppliedAccent = Int.MIN_VALUE
            lastAppliedDotColor = Int.MIN_VALUE
            controlsExpanded = false
            if (notifyClosed && wasVisible) {
                onOverlayClosed?.invoke()
            }
        }
    }

    fun showStrictRoastOverlay(appName: String, roastLevel: String) {
        mainHandler.post {
            if (!Settings.canDrawOverlays(context)) return@post
            if (roastRootView != null) return@post

            triggerHapticAlert()

            val roastText = when (roastLevel.lowercase(Locale.US)) {
                "chill" -> "Arre dost, $appName baad mein chalana! Abhi focus session chal raha hai — wapas aaja aur 2x XP pakka kar!"
                "savage" -> "Oye champion! $appName khol ke topper nahi banega bhai! Strict Shield ON hai — turant padhai pe wapas bhaag warna XP aur streak dono gaye!"
                else -> "Pakda gaya! Strict Mode mein $appName allowed nahi hai. Focus mat tod — wapas Study With Buddy mein chal!"
            }

            val overlay = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.parseColor("#F2020617"))
                setPadding(dp(24), dp(24), dp(24), dp(24))
                alpha = 0f
            }

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(24), dp(26), dp(24), dp(24))
                scaleX = 0.9f
                scaleY = 0.9f
                background = GradientDrawable().apply {
                    cornerRadius = dp(24).toFloat()
                    setColor(Color.parseColor("#0B1324"))
                    setStroke(dp(2), Color.parseColor("#FB7185"))
                }
                elevation = dp(18).toFloat()
            }

            val badge = TextView(context).apply {
                text = "STRICT FOCUS SHIELD · 2× XP ACTIVE"
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#FDA4AF"))
                setPadding(dp(12), dp(5), dp(12), dp(5))
                background = GradientDrawable().apply {
                    cornerRadius = dp(99).toFloat()
                    setColor(Color.parseColor("#33FB7185"))
                }
            }

            val heading = TextView(context).apply {
                text = "$appName Blocked!"
                textSize = 23f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, dp(10))
            }

            val body = TextView(context).apply {
                text = roastText
                textSize = 15f
                setTextColor(Color.parseColor("#E2E8F0"))
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(22))
            }

            val backBtn = Button(context).apply {
                text = "Wapas Padhai Pe Chalo"
                textSize = 14f
                isAllCaps = false
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#020617"))
                setPadding(dp(24), dp(13), dp(24), dp(13))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.parseColor("#22D3EE"))
                }
                setOnClickListener {
                    hideStrictRoastOverlay()
                    openStudyWithBuddy()
                }
            }

            card.addView(badge)
            card.addView(heading)
            card.addView(body)
            card.addView(backBtn)
            overlay.addView(card)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )

            try {
                windowManager.addView(overlay, params)
                roastRootView = overlay
                overlay.animate().alpha(1f).setDuration(180L).start()
                card.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(240L)
                    .setInterpolator(OvershootInterpolator(1.1f))
                    .start()
            } catch (_: Exception) {
            }
        }
    }

    fun hideStrictRoastOverlay() {
        mainHandler.post {
            roastRootView?.let { view ->
                try {
                    if (view.isAttachedToWindow) {
                        windowManager.removeView(view)
                    }
                } catch (_: Exception) {
                }
            }
            roastRootView = null
        }
    }

    private fun openStudyWithBuddy() {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    fun cleanup() {
        hideFloatingTimer(notifyClosed = false)
        hideStrictRoastOverlay()
    }
}
