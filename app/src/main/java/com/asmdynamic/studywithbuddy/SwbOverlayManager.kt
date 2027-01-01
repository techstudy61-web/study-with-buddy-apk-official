package com.asmdynamic.studywithbuddy

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class SwbOverlayManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var timerRootView: LinearLayout? = null
    private var timerParams: WindowManager.LayoutParams? = null
    private var timerTitleView: TextView? = null
    private var timerClockView: TextView? = null
    private var timerDotView: View? = null

    private var roastRootView: LinearLayout? = null

    private fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt()
    }

    private fun parseColorSafe(hex: String, fallback: Int): Int {
        return try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            fallback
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
            val accentColor = parseColorSafe(accentHex, Color.parseColor("#22D3EE"))

            if (timerRootView == null) {
                createFloatingTimerView(timeText, label, accentColor, isRunning)
            } else {
                timerTitleView?.text = label.ifBlank { "Focus" }
                timerClockView?.text = timeText
                timerClockView?.setTextColor(accentColor)
                val dotBg = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (isRunning) Color.parseColor("#10B981") else Color.parseColor("#F59E0B"))
                }
                timerDotView?.background = dotBg
                val pillBg = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(Color.parseColor("#E6020617"))
                    setStroke(dp(2), accentColor)
                }
                timerRootView?.background = pillBg
            }
        }
    }

    private fun createFloatingTimerView(
        timeText: String,
        label: String,
        accentColor: Int,
        isRunning: Boolean
    ) {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#E6020617"))
                setStroke(dp(2), accentColor)
            }
            elevation = dp(10).toFloat()
        }

        val dot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                marginEnd = dp(8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (isRunning) Color.parseColor("#10B981") else Color.parseColor("#F59E0B"))
            }
        }

        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(10)
            }
        }

        val titleTv = TextView(context).apply {
            text = label.ifBlank { "Focus" }
            textSize = 10f
            setTextColor(Color.parseColor("#94A3B8"))
            maxLines = 1
        }

        val clockTv = TextView(context).apply {
            text = timeText
            textSize = 16f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(accentColor)
        }

        textColumn.addView(titleTv)
        textColumn.addView(clockTv)

        val closeTv = TextView(context).apply {
            text = "✕"
            textSize = 13f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(dp(6), dp(2), dp(4), dp(2))
            setOnClickListener { hideFloatingTimer() }
        }

        root.addView(dot)
        root.addView(textColumn)
        root.addView(closeTv)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(20)
            y = dp(140)
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f

        root.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - touchX).toInt()
                    params.y = startY + (event.rawY - touchY).toInt()
                    try {
                        windowManager.updateViewLayout(root, params)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = abs(event.rawX - touchX) + abs(event.rawY - touchY)
                    if (moved < dp(10)) {
                        openStudyWithBuddy()
                    }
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
            timerClockView = clockTv
            timerDotView = dot
        } catch (_: Exception) {
        }
    }

    fun hideFloatingTimer() {
        mainHandler.post {
            timerRootView?.let { view ->
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {
                }
            }
            timerRootView = null
            timerParams = null
            timerTitleView = null
            timerClockView = null
            timerDotView = null
        }
    }

    fun showStrictRoastOverlay(appName: String, roastLevel: String) {
        mainHandler.post {
            if (!Settings.canDrawOverlays(context)) return@post
            if (roastRootView != null) return@post

            val roastText = when (roastLevel.lowercase()) {
                "chill" -> "Arre dost, $appName baad mein chalana! Abhi focus session chal raha hai — wapas aaja aur 2x XP pakka kar!"
                "savage" -> "Oye champion! $appName khol ke topper nahi banega bhai! Strict Shield ON hai — turant padhai pe wapas bhaag warna XP aur streak dono gaye!"
                else -> "Pakda gaya! Strict Mode mein $appName allowed nahi hai. Focus mat tod — wapas Study With Buddy mein chal!"
            }

            val overlay = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(Color.parseColor("#F0020617"))
                setPadding(dp(24), dp(24), dp(24), dp(24))
            }

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(22), dp(26), dp(22), dp(24))
                background = GradientDrawable().apply {
                    cornerRadius = dp(24).toFloat()
                    setColor(Color.parseColor("#0F172A"))
                    setStroke(dp(2), Color.parseColor("#FB7185"))
                }
            }

            val badge = TextView(context).apply {
                text = "STRICT FOCUS SHIELD · 2X XP ACTIVE"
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
                textSize = 22f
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
                setPadding(dp(22), dp(12), dp(22), dp(12))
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
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )

            try {
                windowManager.addView(overlay, params)
                roastRootView = overlay
            } catch (_: Exception) {
            }
        }
    }

    fun hideStrictRoastOverlay() {
        mainHandler.post {
            roastRootView?.let { view ->
                try {
                    windowManager.removeView(view)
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
        hideFloatingTimer()
        hideStrictRoastOverlay()
    }
}
