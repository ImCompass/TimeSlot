package com.timeslot.planner

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.timeslot.planner.calendar.SystemCalendarSync
import com.timeslot.planner.db.TimeSlotDbHelper
import com.timeslot.planner.focus.FocusGuardService
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var dbHelper: TimeSlotDbHelper
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var safeTopPx = 0
    private var safeBottomPx = 0

    private val fileChooserLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        fileChooserCallback?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
        fileChooserCallback = null
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { perms ->
        if (perms[Manifest.permission.READ_CALENDAR] == true) {
            webView.post {
                webView.evaluateJavascript("window.onNativeCalendarReady && window.onNativeCalendarReady()", null)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val sysDark = isSystemNightMode()
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !sysDark
            isAppearanceLightNavigationBars = !sysDark
        }

        createNotificationChannel()
        dbHelper = TimeSlotDbHelper(this)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                settings.isAlgorithmicDarkeningAllowed = false
            }
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    injectSafeInsets()
                    notifyWebThemeChanged()
                    requestAppPermissions()
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    fileChooserCallback = filePathCallback
                    fileChooserLauncher.launch("*/*")
                    return true
                }
            }
        }
        setContentView(webView)

        ViewCompat.setOnApplyWindowInsetsListener(webView) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val density = resources.displayMetrics.density
            safeTopPx = (bars.top / density).toInt()
            safeBottomPx = (bars.bottom / density).toInt()
            injectSafeInsets()
            insets
        }

        FocusGuardService.onPauseStateChanged = { paused ->
            runOnUiThread {
                if (::webView.isInitialized) {
                    val fn = if (paused) "window.onNativeFocusPaused" else "window.onNativeFocusResumed"
                    webView.evaluateJavascript("$fn && $fn()", null)
                }
            }
        }

        webView.loadUrl("file:///android_asset/timeslot_planner.html")
    }

    override fun onDestroy() {
        FocusGuardService.onPauseStateChanged = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        notifyWebThemeChanged()
    }

    override fun onResume() {
        super.onResume()
        notifyWebThemeChanged()
        if (::webView.isInitialized) {
            webView.post {
                webView.evaluateJavascript("window.onNativePermissionsUpdated && window.onNativePermissionsUpdated()", null)
            }
        }
    }

    private fun isSystemNightMode(): Boolean {
        val uiMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

    private fun notifyWebThemeChanged() {
        if (!::webView.isInitialized) return
        val dark = isSystemNightMode()
        webView.post {
            webView.evaluateJavascript("window.onNativeThemeChanged && window.onNativeThemeChanged($dark)", null)
        }
    }

    private fun injectSafeInsets() {
        webView.post {
            webView.evaluateJavascript(
                "document.documentElement.style.setProperty('--safe-top', '${safeTopPx}px');document.documentElement.style.setProperty('--safe-bottom', '${safeBottomPx}px');",
                null
            )
        }
    }

    private fun requestAppPermissions() {
        val needed = mutableListOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permLauncher.launch(missing.toTypedArray())
        } else {
            webView.evaluateJavascript("window.onNativeCalendarReady && window.onNativeCalendarReady()", null)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel("timeslot_alerts", "临期与日程提醒", NotificationManager.IMPORTANCE_HIGH)
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun isSystemDarkMode(): Boolean = isSystemNightMode()

        @JavascriptInterface
        fun setStatusBarDark(isDark: Boolean) {
            runOnUiThread {
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !isDark
                    isAppearanceLightNavigationBars = !isDark
                }
            }
        }

        @JavascriptInterface
        fun hasDbData(): Boolean = dbHelper.hasAnyData()

        @JavascriptInterface
        fun loadDbState(): String = dbHelper.loadFullStateJson()

        @JavascriptInterface
        fun saveDbState(jsonStr: String) {
            try {
                dbHelper.saveFullStateJson(jsonStr)
            } catch (e: Exception) {
                android.util.Log.e("TimeSlot", "saveDbState failed", e)
            }
        }

        @JavascriptInterface
        fun queryCalendarEvents(dateStr: String): String {
            return SystemCalendarSync.queryEventsJson(this@MainActivity, dateStr)
        }

        @JavascriptInterface
        fun insertCalendarEvent(dateStr: String, startMin: Int, endMin: Int, title: String, desc: String, loc: String): Boolean {
            return SystemCalendarSync.insertEvent(this@MainActivity, dateStr, startMin, endMin, title, desc, loc)
        }

        @JavascriptInterface
        fun showNotification(title: String, body: String) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val notif = NotificationCompat.Builder(this@MainActivity, "timeslot_alerts")
                .setSmallIcon(R.drawable.ic_stat_notify)
                .setColor(0xFF4F46E5.toInt())
                .setContentTitle(title)
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build()
            nm.notify((System.currentTimeMillis() % 10000).toInt(), notif)
        }

        @JavascriptInterface
        fun hasUsageStatsPermission(): Boolean {
            val appOps = getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
            }
            return mode == AppOpsManager.MODE_ALLOWED
        }

        @JavascriptInterface
        fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(this@MainActivity)

        @JavascriptInterface
        fun openUsageStatsSettings() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun openOverlaySettings() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                    } catch (_: Exception) {}
                }
            }
        }

        @JavascriptInterface
        fun getInstalledAppsJson(): String {
            val pm = packageManager
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val launcherPkg = pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            val queryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(queryIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(queryIntent, 0)
            }
            val seen = HashSet<String>()
            val list = mutableListOf<Pair<String, String>>()
            for (ri in resolveInfos) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == packageName || pkg == launcherPkg || seen.contains(pkg)) continue
                seen.add(pkg)
                val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                list.add(pkg to label)
            }
            list.sortBy { it.second.lowercase() }
            val arr = JSONArray()
            for ((pkg, label) in list) {
                arr.put(JSONObject().apply {
                    put("packageName", pkg)
                    put("label", label)
                })
            }
            return arr.toString()
        }

        @JavascriptInterface
        fun startFocusGuard(title: String, whitelistJson: String) {
            val i = Intent(this@MainActivity, FocusGuardService::class.java).apply {
                action = FocusGuardService.ACTION_START
                putExtra(FocusGuardService.EXTRA_TITLE, title)
                putExtra(FocusGuardService.EXTRA_WHITELIST, whitelistJson)
            }
            ContextCompat.startForegroundService(this@MainActivity, i)
        }

        @JavascriptInterface
        fun pauseFocusGuard() {
            if (!FocusGuardService.isRunning) return
            val i = Intent(this@MainActivity, FocusGuardService::class.java).apply {
                action = FocusGuardService.ACTION_PAUSE
            }
            startService(i)
        }

        @JavascriptInterface
        fun resumeFocusGuard(whitelistJson: String) {
            if (!FocusGuardService.isRunning) return
            val i = Intent(this@MainActivity, FocusGuardService::class.java).apply {
                action = FocusGuardService.ACTION_RESUME
                putExtra(FocusGuardService.EXTRA_WHITELIST, whitelistJson)
            }
            startService(i)
        }

        @JavascriptInterface
        fun stopFocusGuard() {
            val i = Intent(this@MainActivity, FocusGuardService::class.java).apply {
                action = FocusGuardService.ACTION_STOP
            }
            startService(i)
        }
    }
}
