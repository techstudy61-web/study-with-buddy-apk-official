package com.asmdynamic.studywithbuddy

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    companion object {
        private const val APP_URL = "https://study-with-buddy-6cj.pages.dev/"
        private const val PREFS_ONBOARD = "swb_apk_onboard"
    }

    private lateinit var webView: WebView
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        fileChooserCallback?.onReceiveValue(uris)
        fileChooserCallback = null
    }

    private val runtimePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        startNativeServiceSafe(SwbNativeService.ACTION_START_SERVICE)
        promptSpecialPermissionsOnce()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        setContentView(webView)

        setupWebView()
        setupBackNavigation()
        wireServiceCallbacks()

        requestRuntimePermissionsIfNeeded()
        startNativeServiceSafe(SwbNativeService.ACTION_START_SERVICE)

        webView.loadUrl(APP_URL)
    }

    override fun onResume() {
        super.onResume()
        startNativeServiceSafe(SwbNativeService.ACTION_START_SERVICE)
        pushStepsToWeb(SwbNativeService.currentTodaySteps)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.setGeolocationEnabled(true)
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.userAgentString = settings.userAgentString.replace("; wv", "") + " SWB_NATIVE_APK/1.0"

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.addJavascriptInterface(SwbJsBridge(), "__SWBAndroid")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                val host = uri.host?.lowercase() ?: ""
                val scheme = uri.scheme?.lowercase() ?: ""

                if (scheme != "http" && scheme != "https") {
                    openExternalUri(uri)
                    return true
                }

                val stayInApp = host.endsWith("pages.dev") ||
                    host.endsWith("firebaseapp.com") ||
                    host.endsWith("google.com") ||
                    host.endsWith("googleapis.com") ||
                    host.endsWith("gstatic.com")

                if (stayInApp) return false
                openExternalUri(uri)
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectNativeBridgeJs()
                pushStepsToWeb(SwbNativeService.currentTodaySteps)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, true, false)
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                runOnUiThread {
                    request?.grant(request.resources)
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                return try {
                    val intent = fileChooserParams?.createIntent()
                        ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                    filePickerLauncher.launch(intent)
                    true
                } catch (_: Exception) {
                    fileChooserCallback = null
                    false
                }
            }
        }

        webView.setDownloadListener { url, _, _, _, _ ->
            openExternalUri(Uri.parse(url))
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    moveTaskToBack(true)
                }
            }
        })
    }

    private fun pushStepsToWeb(steps: Int) {
        val js = """
            window.dispatchEvent(new CustomEvent('swb-native-steps-updated', {
                detail: { steps: $steps, timestamp: Date.now() }
            }));
        """.trimIndent()
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript(js, null)
            }
        }
    }

    private fun wireServiceCallbacks() {
        SwbNativeService.onStepsUpdated = { steps ->
            pushStepsToWeb(steps)
        }

        SwbNativeService.onBlockedAppDetected = { pkg, appName ->
            val safePkg = JSONObject.quote(pkg)
            val safeName = JSONObject.quote(appName)
            val js = """
                window.dispatchEvent(new CustomEvent('swb-native-blocked-app-detected', {
                    detail: { packageName: $safePkg, appName: $safeName, timestamp: Date.now() }
                }));
            """.trimIndent()
            runOnUiThread {
                if (::webView.isInitialized) {
                    webView.evaluateJavascript(js, null)
                }
            }
        }
    }

    private fun injectNativeBridgeJs() {
        val bridgeScript = """
            (function() {
                if (!window.__SWBAndroid) return;
                const native = window.__SWBAndroid;
                window.SWBNativeBridge = {
                    isNativeApk: true,
                    platform: 'android',
                    version: '1.0.1',
                    floatingOverlay: {
                        isSupported: true,
                        hasPermission: function() { return native.hasOverlayPermission(); },
                        requestPermission: function() { native.requestOverlayPermission(); },
                        show: function(a, b, c, d) {
                            if (typeof a === 'object' && a !== null) {
                                native.showFloatingTimer(
                                    String(a.timeText || a.time || '25:00'),
                                    String(a.label || a.subject || 'Focus'),
                                    String(a.accent || a.color || '#22D3EE'),
                                    a.isRunning !== false
                                );
                            } else {
                                native.showFloatingTimer(
                                    String(a || '25:00'),
                                    String(b || 'Focus'),
                                    String(c || '#22D3EE'),
                                    d !== false
                                );
                            }
                        },
                        update: function(a, b, c, d) {
                            this.show(a, b, c, d);
                        },
                        hide: function() { native.hideFloatingTimer(); }
                    },
                    strictBlocker: {
                        isSupported: true,
                        isActive: function() { return native.isBlockerActive(); },
                        hasPermission: function() { return native.hasUsagePermission() && native.hasOverlayPermission(); },
                        requestPermission: function() {
                            if (!native.hasOverlayPermission()) native.requestOverlayPermission();
                            else native.requestUsagePermission();
                        },
                        start: function(opts) {
                            var level = (opts && opts.roastLevel) ? String(opts.roastLevel) : 'strict';
                            var pkgs = (opts && Array.isArray(opts.blockedPackages)) ? JSON.stringify(opts.blockedPackages) : '[]';
                            native.enableStrictBlocker(level, pkgs);
                        },
                        enable: function(opts) { this.start(opts); },
                        stop: function() { native.disableStrictBlocker(); },
                        disable: function() { native.disableStrictBlocker(); },
                        testRoast: function(level) { native.testStrictRoast(String(level || 'strict')); },
                        triggerTestPopup: function(level) { native.testStrictRoast(String(level || 'strict')); }
                    },
                    stepTracker: {
                        isAvailable: true,
                        getTodaySteps: function() { return native.getTodaySteps(); },
                        refresh: function() { return native.refreshStepSensor(); }
                    },
                    permissions: {
                        status: function() {
                            return {
                                overlay: native.hasOverlayPermission(),
                                usageStats: native.hasUsagePermission()
                            };
                        },
                        requestOverlay: function() { native.requestOverlayPermission(); },
                        requestUsageStats: function() { native.requestUsagePermission(); },
                        requestRuntime: function() { native.requestRuntimePermissions(); }
                    }
                };
                window.dispatchEvent(new CustomEvent('swb-native-bridge-ready', { detail: { version: '1.0.1' } }));
            })();
        """.trimIndent()

        webView.evaluateJavascript(bridgeScript, null)
    }

    private fun startNativeServiceSafe(
        action: String = SwbNativeService.ACTION_START_SERVICE,
        extras: Intent.() -> Unit = {}
    ) {
        val intent = Intent(this, SwbNativeService::class.java).apply {
            this.action = action
            extras()
        }
        try {
            ContextCompat.startForegroundService(this, intent)
        } catch (_: Exception) {
        }
    }

    private fun requestRuntimePermissionsIfNeeded() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!hasPerm(Manifest.permission.POST_NOTIFICATIONS)) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (!hasPerm(Manifest.permission.ACTIVITY_RECOGNITION)) {
                needed.add(Manifest.permission.ACTIVITY_RECOGNITION)
            }
        }
        if (!hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (!hasPerm(Manifest.permission.RECORD_AUDIO)) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }

        if (needed.isNotEmpty()) {
            runtimePermLauncher.launch(needed.toTypedArray())
        } else {
            promptSpecialPermissionsOnce()
        }
    }

    private fun promptSpecialPermissionsOnce() {
        val prefs = getSharedPreferences(PREFS_ONBOARD, MODE_PRIVATE)
        if (prefs.getBoolean("special_prompted", false)) return
        prefs.edit().putBoolean("special_prompted", true).apply()

        if (!Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("Enable Floating Timer & Strict Shield")
                .setMessage("Study With Buddy ko Pin-Over-Apps timer aur YouTube Blocker ke liye 'Display over other apps' permission chahiye.")
                .setPositiveButton("Allow Now") { _, _ -> openOverlaySettings() }
                .setNegativeButton("Later", null)
                .show()
        } else if (!hasUsageStatsPermission()) {
            AlertDialog.Builder(this)
                .setTitle("Enable Strict App Blocker")
                .setMessage("Strict Focus Mode mein YouTube/Instagram detect karne ke liye 'Usage Access' allow karein.")
                .setPositiveButton("Allow Now") { _, _ -> openUsageStatsSettings() }
                .setNegativeButton("Later", null)
                .show()
        }
    }

    private fun hasPerm(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasUsageStatsPermission(): Boolean {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun openOverlaySettings() {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Settings > Special app access > Display over other apps", Toast.LENGTH_LONG).show()
        }
    }

    private fun openUsageStatsSettings() {
        try {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        } catch (_: Exception) {
            Toast.makeText(this, "Settings > Special app access > Usage access", Toast.LENGTH_LONG).show()
        }
    }

    private fun openExternalUri(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
        }
    }

    inner class SwbJsBridge {

        @JavascriptInterface
        fun showFloatingTimer(timeText: String, label: String, accent: String, isRunning: Boolean) {
            if (!Settings.canDrawOverlays(this@MainActivity)) {
                runOnUiThread { openOverlaySettings() }
                return
            }
            startNativeServiceSafe(SwbNativeService.ACTION_SHOW_TIMER) {
                putExtra(SwbNativeService.EXTRA_TIME_TEXT, timeText)
                putExtra(SwbNativeService.EXTRA_LABEL, label)
                putExtra(SwbNativeService.EXTRA_ACCENT, accent)
                putExtra(SwbNativeService.EXTRA_RUNNING, isRunning)
            }
        }

        @JavascriptInterface
        fun hideFloatingTimer() {
            startNativeServiceSafe(SwbNativeService.ACTION_HIDE_TIMER)
        }

        @JavascriptInterface
        fun enableStrictBlocker(roastLevel: String, blockedPackagesJson: String) {
            val pkgList = ArrayList<String>()
            try {
                val arr = JSONArray(blockedPackagesJson)
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i)
                    if (item.isNotBlank()) pkgList.add(item)
                }
            } catch (_: Exception) {
            }
            startNativeServiceSafe(SwbNativeService.ACTION_ENABLE_BLOCKER) {
                putExtra(SwbNativeService.EXTRA_ROAST_LEVEL, roastLevel)
                if (pkgList.isNotEmpty()) {
                    putStringArrayListExtra(SwbNativeService.EXTRA_BLOCKED_PACKAGES, pkgList)
                }
            }
        }

        @JavascriptInterface
        fun disableStrictBlocker() {
            startNativeServiceSafe(SwbNativeService.ACTION_DISABLE_BLOCKER)
        }

        @JavascriptInterface
        fun testStrictRoast(roastLevel: String) {
            if (!Settings.canDrawOverlays(this@MainActivity)) {
                runOnUiThread { openOverlaySettings() }
                return
            }
            startNativeServiceSafe(SwbNativeService.ACTION_TEST_ROAST) {
                putExtra(SwbNativeService.EXTRA_ROAST_LEVEL, roastLevel)
            }
        }

        @JavascriptInterface
        fun getTodaySteps(): Int = SwbNativeService.currentTodaySteps

        @JavascriptInterface
        fun refreshStepSensor(): Int {
            startNativeServiceSafe(SwbNativeService.ACTION_START_SERVICE)
            return SwbNativeService.currentTodaySteps
        }

        @JavascriptInterface
        fun isBlockerActive(): Boolean = SwbNativeService.isBlockerRunning

        @JavascriptInterface
        fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(this@MainActivity)

        @JavascriptInterface
        fun hasUsagePermission(): Boolean = hasUsageStatsPermission()

        @JavascriptInterface
        fun requestOverlayPermission() {
            runOnUiThread { openOverlaySettings() }
        }

        @JavascriptInterface
        fun requestUsagePermission() {
            runOnUiThread { openUsageStatsSettings() }
        }

        @JavascriptInterface
        fun requestRuntimePermissions() {
            runOnUiThread { requestRuntimePermissionsIfNeeded() }
        }
    }

    override fun onDestroy() {
        SwbNativeService.onStepsUpdated = null
        SwbNativeService.onBlockedAppDetected = null
        super.onDestroy()
    }
}
: function() { native.disableStrictBlocker(); },
                        testRoast: function(level) { native.testStrictRoast(String(level || 'strict')); },
                        triggerTestPopup: function(level) { native.testStrictRoast(String(level || 'strict')); }
                    },
                    stepTracker: {
                        isAvailable: true,
                        getTodaySteps: function() { return native.getTodaySteps(); }
                    },
                    permissions: {
                        status: function() {
                            return {
                                overlay: native.hasOverlayPermission(),
                                usageStats: native.hasUsagePermission()
                            };
                        },
                        requestOverlay: function() { native.requestOverlayPermission(); },
                        requestUsageStats: function() { native.requestUsagePermission(); },
                        requestRuntime: function() { native.requestRuntimePermissions(); }
                    }
                };
                window.dispatchEvent(new CustomEvent('swb-native-bridge-ready', { detail: { version: '1.0.0' } }));
            })();
        """.trimIndent()

        webView.evaluateJavascript(bridgeScript, null)
    }

    private fun startNativeServiceSafe(action: String = SwbNativeService.ACTION_START_SERVICE, extras: Intent.() -> Unit = {}) {
        val intent = Intent(this, SwbNativeService::class.java).apply {
            this.action = action
            extras()
        }
        try {
            ContextCompat.startForegroundService(this, intent)
        } catch (_: Exception) {
        }
    }

    private fun requestRuntimePermissionsIfNeeded() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!hasPerm(Manifest.permission.POST_NOTIFICATIONS)) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (!hasPerm(Manifest.permission.ACTIVITY_RECOGNITION)) {
                needed.add(Manifest.permission.ACTIVITY_RECOGNITION)
            }
        }
        if (!hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (!hasPerm(Manifest.permission.RECORD_AUDIO)) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }

        if (needed.isNotEmpty()) {
            runtimePermLauncher.launch(needed.toTypedArray())
        } else {
            promptSpecialPermissionsOnce()
        }
    }

    private fun promptSpecialPermissionsOnce() {
        val prefs = getSharedPreferences(PREFS_ONBOARD, MODE_PRIVATE)
        if (prefs.getBoolean("special_prompted", false)) return
        prefs.edit().putBoolean("special_prompted", true).apply()

        if (!Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("Enable Floating Timer & Strict Shield")
                .setMessage("Study With Buddy ko Pin-Over-Apps timer aur YouTube Blocker ke liye 'Display over other apps' permission chahiye.")
                .setPositiveButton("Allow Now") { _, _ -> openOverlaySettings() }
                .setNegativeButton("Later", null)
                .show()
        } else if (!hasUsageStatsPermission()) {
            AlertDialog.Builder(this)
                .setTitle("Enable Strict App Blocker")
                .setMessage("Strict Focus Mode mein YouTube/Instagram detect karne ke liye 'Usage Access' allow karein.")
                .setPositiveButton("Allow Now") { _, _ -> openUsageStatsSettings() }
                .setNegativeButton("Later", null)
                .show()
        }
    }

    private fun hasPerm(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasUsageStatsPermission(): Boolean {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun openOverlaySettings() {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Settings > Special app access > Display over other apps", Toast.LENGTH_LONG).show()
        }
    }

    private fun openUsageStatsSettings() {
        try {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        } catch (_: Exception) {
            Toast.makeText(this, "Settings > Special app access > Usage access", Toast.LENGTH_LONG).show()
        }
    }

    private fun openExternalUri(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
        }
    }

    inner class SwbJsBridge {

        @JavascriptInterface
        fun showFloatingTimer(timeText: String, label: String, accent: String, isRunning: Boolean) {
            if (!Settings.canDrawOverlays(this@MainActivity)) {
                runOnUiThread { openOverlaySettings() }
                return
            }
            startNativeServiceSafe(SwbNativeService.ACTION_SHOW_TIMER) {
                putExtra(SwbNativeService.EXTRA_TIME_TEXT, timeText)
                putExtra(SwbNativeService.EXTRA_LABEL, label)
                putExtra(SwbNativeService.EXTRA_ACCENT, accent)
                putExtra(SwbNativeService.EXTRA_RUNNING, isRunning)
            }
        }

        @JavascriptInterface
        fun hideFloatingTimer() {
            startNativeServiceSafe(SwbNativeService.ACTION_HIDE_TIMER)
        }

        @JavascriptInterface
        fun enableStrictBlocker(roastLevel: String, blockedPackagesJson: String) {
            val pkgList = ArrayList<String>()
            try {
                val arr = JSONArray(blockedPackagesJson)
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i)
                    if (item.isNotBlank()) pkgList.add(item)
                }
            } catch (_: Exception) {
            }
            startNativeServiceSafe(SwbNativeService.ACTION_ENABLE_BLOCKER) {
                putExtra(SwbNativeService.EXTRA_ROAST_LEVEL, roastLevel)
                if (pkgList.isNotEmpty()) {
                    putStringArrayListExtra(SwbNativeService.EXTRA_BLOCKED_PACKAGES, pkgList)
                }
            }
        }

        @JavascriptInterface
        fun disableStrictBlocker() {
            startNativeServiceSafe(SwbNativeService.ACTION_DISABLE_BLOCKER)
        }

        @JavascriptInterface
        fun testStrictRoast(roastLevel: String) {
            if (!Settings.canDrawOverlays(this@MainActivity)) {
                runOnUiThread { openOverlaySettings() }
                return
            }
            startNativeServiceSafe(SwbNativeService.ACTION_TEST_ROAST) {
                putExtra(SwbNativeService.EXTRA_ROAST_LEVEL, roastLevel)
            }
        }

        @JavascriptInterface
        fun getTodaySteps(): Int = SwbNativeService.currentTodaySteps

        @JavascriptInterface
        fun isBlockerActive(): Boolean = SwbNativeService.isBlockerRunning

        @JavascriptInterface
        fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(this@MainActivity)

        @JavascriptInterface
        fun hasUsagePermission(): Boolean = hasUsageStatsPermission()

        @JavascriptInterface
        fun requestOverlayPermission() {
            runOnUiThread { openOverlaySettings() }
        }

        @JavascriptInterface
        fun requestUsagePermission() {
            runOnUiThread { openUsageStatsSettings() }
        }

        @JavascriptInterface
        fun requestRuntimePermissions() {
            runOnUiThread { requestRuntimePermissionsIfNeeded() }
        }
    }

    override fun onDestroy() {
        SwbNativeService.onStepsUpdated = null
        SwbNativeService.onBlockedAppDetected = null
        super.onDestroy()
    }
}
