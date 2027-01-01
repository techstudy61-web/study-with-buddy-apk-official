package com.asmdynamic.studywithbuddy

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

class SwbNativeService : Service(), SensorEventListener {

    companion object {
        const val ACTION_START_SERVICE = "SWB_START_SERVICE"
        const val ACTION_SHOW_TIMER = "SWB_SHOW_TIMER"
        const val ACTION_HIDE_TIMER = "SWB_HIDE_TIMER"
        const val ACTION_ENABLE_BLOCKER = "SWB_ENABLE_BLOCKER"
        const val ACTION_DISABLE_BLOCKER = "SWB_DISABLE_BLOCKER"
        const val ACTION_TEST_ROAST = "SWB_TEST_ROAST"

        const val EXTRA_TIME_TEXT = "time_text"
        const val EXTRA_LABEL = "label"
        const val EXTRA_ACCENT = "accent"
        const val EXTRA_RUNNING = "running"
        const val EXTRA_ROAST_LEVEL = "roast_level"
        const val EXTRA_BLOCKED_PACKAGES = "blocked_packages"

        private const val CHANNEL_ID = "swb_native_channel"
        private const val NOTIF_ID = 707
        private const val PREFS_NAME = "swb_native_prefs"

        @Volatile
        var currentTodaySteps: Int = 0

        @Volatile
        var isBlockerRunning: Boolean = false

        var onStepsUpdated: ((Int) -> Unit)? = null
        var onBlockedAppDetected: ((String, String) -> Unit)? = null

        val DEFAULT_BLOCKED_APPS = mapOf(
            "com.google.android.youtube" to "YouTube",
            "com.instagram.android" to "Instagram",
            "com.facebook.katana" to "Facebook",
            "com.snapchat.android" to "Snapchat",
            "com.zhiliaoapp.musically" to "TikTok",
            "com.twitter.android" to "X (Twitter)",
            "com.reddit.frontpage" to "Reddit",
            "in.mohalla.sharechat" to "ShareChat"
        )
    }

    private lateinit var overlayManager: SwbOverlayManager
    private lateinit var sensorManager: SensorManager
    private var stepSensor: Sensor? = null
    private var isStepRegistered = false
    private var gravityFiltered = 9.81f
    private var lastAccelStepMs = 0L

    private val handler = Handler(Looper.getMainLooper())
    private var blockedPackages = DEFAULT_BLOCKED_APPS.keys.toMutableSet()
    private var roastLevel = "strict"
    private var lastTriggerMs = 0L

    private val monitorRunnable = object : Runnable {
        override fun run() {
            if (isBlockerRunning) {
                checkForegroundDistraction()
                handler.postDelayed(this, 1400L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        overlayManager = SwbOverlayManager(this)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager

        loadStoredSteps()
        registerStepCounter()
        createNotificationChannel()
        startForegroundSafe("Study With Buddy Active · Native Shield Ready")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always ensure step sensor is registered once permission is granted
        registerStepCounter()

        when (intent?.action) {
            ACTION_START_SERVICE -> {
                onStepsUpdated?.invoke(currentTodaySteps)
            }
            ACTION_SHOW_TIMER -> {
                val time = intent.getStringExtra(EXTRA_TIME_TEXT) ?: "25:00"
                val label = intent.getStringExtra(EXTRA_LABEL) ?: "Focus"
                val accent = intent.getStringExtra(EXTRA_ACCENT) ?: "#22D3EE"
                val running = intent.getBooleanExtra(EXTRA_RUNNING, true)
                overlayManager.showOrUpdateFloatingTimer(time, label, accent, running)
            }
            ACTION_HIDE_TIMER -> {
                overlayManager.hideFloatingTimer()
            }
            ACTION_ENABLE_BLOCKER -> {
                roastLevel = intent.getStringExtra(EXTRA_ROAST_LEVEL) ?: "strict"
                val customList = intent.getStringArrayListExtra(EXTRA_BLOCKED_PACKAGES)
                blockedPackages = if (!customList.isNullOrEmpty()) {
                    customList.toMutableSet()
                } else {
                    DEFAULT_BLOCKED_APPS.keys.toMutableSet()
                }
                isBlockerRunning = true
                handler.removeCallbacks(monitorRunnable)
                handler.post(monitorRunnable)
                updateNotification("Strict Focus Shield ON · 2x XP Protected")
            }
            ACTION_DISABLE_BLOCKER -> {
                isBlockerRunning = false
                handler.removeCallbacks(monitorRunnable)
                overlayManager.hideStrictRoastOverlay()
                updateNotification("Study With Buddy Active · Step Tracker ON")
            }
            ACTION_TEST_ROAST -> {
                val lvl = intent.getStringExtra(EXTRA_ROAST_LEVEL) ?: roastLevel
                overlayManager.showStrictRoastOverlay("YouTube", lvl)
                onBlockedAppDetected?.invoke("com.google.android.youtube", "YouTube")
            }
        }
        return START_STICKY
    }

    private fun checkForegroundDistraction() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!powerManager.isInteractive || keyguardManager.isKeyguardLocked) {
            return
        }

        val foregroundPkg = detectForegroundPackage() ?: return
        if (foregroundPkg == packageName || foregroundPkg == "com.android.systemui") return
        if (isHomeLauncher(foregroundPkg)) return

        if (blockedPackages.contains(foregroundPkg)) {
            val now = System.currentTimeMillis()
            if (now - lastTriggerMs < 4000L) return
            lastTriggerMs = now

            val appName = DEFAULT_BLOCKED_APPS[foregroundPkg] ?: resolveAppLabel(foregroundPkg)
            overlayManager.showStrictRoastOverlay(appName, roastLevel)
            onBlockedAppDetected?.invoke(foregroundPkg, appName)
        }
    }

    private fun detectForegroundPackage(): String? {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val end = System.currentTimeMillis()
        val start = end - 15_000L

        return try {
            val events = usm.queryEvents(start, end)
            val event = UsageEvents.Event()
            var latestPkg: String? = null
            val resumedType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                UsageEvents.Event.ACTIVITY_RESUMED
            } else {
                @Suppress("DEPRECATION")
                UsageEvents.Event.MOVE_TO_FOREGROUND
            }

            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == resumedType && !event.packageName.isNullOrBlank()) {
                    latestPkg = event.packageName
                }
            }
            latestPkg
        } catch (_: Exception) {
            null
        }
    }

    private fun isHomeLauncher(pkg: String): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = packageManager.resolveActivity(intent, 0)
            resolved?.activityInfo?.packageName == pkg
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveAppLabel(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            "Blocked App"
        }
    }

    private fun hasActivityRecognitionPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACTIVITY_RECOGNITION
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun registerStepCounter() {
        if (isStepRegistered) return

        val hwCounter = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        val hwDetector = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)

        if (hwCounter != null || hwDetector != null) {
            if (!hasActivityRecognitionPermission()) return
            val chosen = hwCounter ?: hwDetector
            if (chosen != null) {
                try {
                    val registered = sensorManager.registerListener(
                        this,
                        chosen,
                        SensorManager.SENSOR_DELAY_UI,
                        0
                    )
                    if (registered) {
                        stepSensor = chosen
                        isStepRegistered = true
                    }
                } catch (_: Exception) {
                }
            }
            return
        }

        // Fallback for phones without hardware step chip: real-time accelerometer step detector
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (accel != null) {
            try {
                val registered = sensorManager.registerListener(
                    this,
                    accel,
                    SensorManager.SENSOR_DELAY_GAME,
                    0
                )
                if (registered) {
                    stepSensor = accel
                    isStepRegistered = true
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun todayDateKey(): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    }

    private fun loadStoredSteps() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val savedDate = prefs.getString("step_date", "")
        currentTodaySteps = if (savedDate == todayDateKey()) {
            prefs.getInt("today_steps", 0)
        } else {
            0
        }
    }

    private fun incrementStepCount(delta: Int) {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val today = todayDateKey()
        val savedDate = prefs.getString("step_date", "")
        if (savedDate != today) {
            currentTodaySteps = 0
            prefs.edit()
                .putString("step_date", today)
                .putInt("today_steps", 0)
                .putInt("step_offset", 0)
                .putFloat("step_baseline", -1f)
                .apply()
        }
        currentTodaySteps += delta.coerceAtLeast(1)
        prefs.edit().putInt("today_steps", currentTodaySteps).apply()
        onStepsUpdated?.invoke(currentTodaySteps)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return

        when (event.sensor.type) {
            Sensor.TYPE_STEP_DETECTOR -> {
                val delta = event.values.firstOrNull()?.toInt() ?: 1
                incrementStepCount(delta)
            }

            Sensor.TYPE_ACCELEROMETER -> {
                if (event.values.size < 3) return
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]
                val mag = sqrt(x * x + y * y + z * z)
                gravityFiltered = 0.9f * gravityFiltered + 0.1f * mag
                val linearPeak = mag - gravityFiltered
                val now = System.currentTimeMillis()
                if (linearPeak > 2.3f && (now - lastAccelStepMs) > 350L) {
                    lastAccelStepMs = now
                    incrementStepCount(1)
                }
            }

            Sensor.TYPE_STEP_COUNTER -> {
                val totalSinceBoot = event.values.firstOrNull() ?: return
                val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                val today = todayDateKey()
                val savedDate = prefs.getString("step_date", "")
                var baseline = prefs.getFloat("step_baseline", -1f)
                var offset = prefs.getInt("step_offset", 0)

                if (savedDate != today) {
                    baseline = totalSinceBoot
                    offset = 0
                    currentTodaySteps = 0
                    prefs.edit()
                        .putString("step_date", today)
                        .putFloat("step_baseline", baseline)
                        .putInt("step_offset", 0)
                        .putInt("today_steps", 0)
                        .apply()
                } else if (baseline < 0f || totalSinceBoot < baseline) {
                    // Keep today's existing steps safe even if phone reboots mid-day
                    offset = currentTodaySteps
                    baseline = totalSinceBoot
                    prefs.edit()
                        .putFloat("step_baseline", baseline)
                        .putInt("step_offset", offset)
                        .apply()
                } else {
                    val steps = (offset + (totalSinceBoot - baseline).toInt()).coerceAtLeast(0)
                    if (steps != currentTodaySteps) {
                        currentTodaySteps = steps
                        prefs.edit().putInt("today_steps", steps).apply()
                    }
                }
                onStepsUpdated?.invoke(currentTodaySteps)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No-op
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Study With Buddy Native Engine",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps Floating Timer, Strict Blocker & Step Counter running smoothly"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_swb)
            .setContentTitle("Study With Buddy")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun startForegroundSafe(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        isBlockerRunning = false
        isStepRegistered = false
        handler.removeCallbacks(monitorRunnable)
        sensorManager.unregisterListener(this)
        overlayManager.cleanup()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
/ No-op
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Study With Buddy Native Engine",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps Floating Timer, Strict Blocker & Step Counter running smoothly"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_swb)
            .setContentTitle("Study With Buddy")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun startForegroundSafe(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        isBlockerRunning = false
        handler.removeCallbacks(monitorRunnable)
        sensorManager.unregisterListener(this)
        overlayManager.cleanup()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
