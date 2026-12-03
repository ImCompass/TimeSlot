package com.timeslot.planner.focus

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
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.timeslot.planner.MainActivity
import com.timeslot.planner.R
import org.json.JSONArray

class FocusGuardService : Service() {

    companion object {
        const val CHANNEL_ID = "timeslot_focus_guard"
        const val NOTIF_ID = 2026
        const val ACTION_START = "com.timeslot.planner.focus.START"
        const val ACTION_PAUSE = "com.timeslot.planner.focus.PAUSE"
        const val ACTION_RESUME = "com.timeslot.planner.focus.RESUME"
        const val ACTION_STOP = "com.timeslot.planner.focus.STOP"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_WHITELIST = "extra_whitelist"

        @Volatile
        var isRunning = false
        @Volatile
        var isPaused = false

        var onPauseStateChanged: ((paused: Boolean) -> Unit)? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var focusTitle = "专注学习"
    private val whitelist = HashSet<String>()
    private var launcherPkg: String? = null
    private var overlayView: View? = null
    private var overlayBlockedPkg: String? = null
    private var lastKnownForegroundPkg: String? = null

    private val systemAlwaysAllowed = setOf(
        "com.android.systemui",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.vivo.permissionmanager"
    )

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return
            if (!isPaused) {
                checkForegroundApp()
            }
            handler.postDelayed(this, 500L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        launcherPkg = resolveLauncherPackage()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                focusTitle = intent.getStringExtra(EXTRA_TITLE)?.ifBlank { "专注学习" } ?: "专注学习"
                updateWhitelist(intent.getStringExtra(EXTRA_WHITELIST))
                isRunning = true
                isPaused = false
                startForegroundCompat(buildNotification())
                handler.removeCallbacks(pollRunnable)
                handler.post(pollRunnable)
            }
            ACTION_PAUSE -> {
                if (isRunning) {
                    isPaused = true
                    removeOverlay()
                    updateNotification()
                    onPauseStateChanged?.invoke(true)
                }
            }
            ACTION_RESUME -> {
                if (isRunning) {
                    val wl = intent.getStringExtra(EXTRA_WHITELIST)
                    if (wl != null) updateWhitelist(wl)
                    isPaused = false
                    updateNotification()
                    onPauseStateChanged?.invoke(false)
                }
            }
            ACTION_STOP -> {
                stopGuarding()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(pollRunnable)
        removeOverlay()
        isRunning = false
        isPaused = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun stopGuarding() {
        handler.removeCallbacks(pollRunnable)
        removeOverlay()
        isRunning = false
        isPaused = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun updateWhitelist(jsonStr: String?) {
        whitelist.clear()
        if (jsonStr.isNullOrBlank()) return
        try {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val pkg = arr.optString(i, "").trim()
                if (pkg.isNotEmpty()) whitelist.add(pkg)
            }
        } catch (_: Exception) {}
    }

    private fun resolveLauncherPackage(): String? {
        return try {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        } catch (_: Exception) {
            null
        }
    }

    private fun checkForegroundApp() {
        val fgPkg = queryCurrentForegroundPackage() ?: return
        if (fgPkg == packageName || fgPkg == launcherPkg || systemAlwaysAllowed.contains(fgPkg) || whitelist.contains(fgPkg)) {
            if (overlayView != null) {
                removeOverlay()
            }
            return
        }

        val appLabel = resolveAppLabel(fgPkg)
        if (Settings.canDrawOverlays(this)) {
            if (overlayView == null || overlayBlockedPkg != fgPkg) {
                showOverlay(fgPkg, appLabel)
            }
        } else {
            bringAppToFront()
        }
    }

    private fun queryCurrentForegroundPackage(): String? {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val end = System.currentTimeMillis()
        val start = end - 8000L
        var latestTime = 0L
        var latestPkg: String? = null
        try {
            val events = usm.queryEvents(start, end)
            val ev = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(ev)
                val isResume = ev.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                    ev.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
                if (isResume && ev.timeStamp >= latestTime && !ev.packageName.isNullOrEmpty()) {
                    latestTime = ev.timeStamp
                    latestPkg = ev.packageName
                }
            }
        } catch (_: Exception) {
            return null
        }
        if (latestPkg != null) {
            lastKnownForegroundPkg = latestPkg
        }
        return lastKnownForegroundPkg
    }

    private fun resolveAppLabel(pkg: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg
        }
    }

    private fun bringAppToFront() {
        val i = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        try {
            startActivity(i)
        } catch (_: Exception) {}
    }

    private fun showOverlay(pkg: String, appLabel: String) {
        removeOverlay()
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val dp = resources.displayMetrics.density
        fun dpPx(v: Int) = (v * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#F5000000"))
            setPadding(dpPx(28), dpPx(40), dpPx(28), dpPx(40))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#111113"))
                cornerRadius = dpPx(24).toFloat()
                setStroke(dpPx(1), Color.parseColor("#27272A"))
            }
            setPadding(dpPx(24), dpPx(28), dpPx(24), dpPx(24))
        }

        val badge = TextView(this).apply {
            text = "🔒 专注防分心保护中"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#A5B4FC"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2A4F46E5"))
                cornerRadius = dpPx(99).toFloat()
            }
            setPadding(dpPx(14), dpPx(6), dpPx(14), dpPx(6))
        }

        val title = TextView(this).apply {
            text = "「$appLabel」不在白名单中"
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dpPx(18), 0, dpPx(8))
        }

        val desc = TextView(this).apply {
            text = "当前正在进行「$focusTitle」，已暂时屏蔽非白名单应用。如需使用，请先暂停专注。"
            textSize = 13f
            setTextColor(Color.parseColor("#A1A1AA"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dpPx(24))
        }

        val btnBack = Button(this).apply {
            text = "返回专注计时"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#4F46E5"))
                cornerRadius = dpPx(14).toFloat()
            }
            setPadding(dpPx(16), dpPx(12), dpPx(16), dpPx(12))
            setOnClickListener {
                removeOverlay()
                bringAppToFront()
            }
        }

        val btnPause = Button(this).apply {
            text = "暂停专注（解除限制使用）"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FCD34D"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#18181B"))
                cornerRadius = dpPx(14).toFloat()
                setStroke(dpPx(1), Color.parseColor("#3F3F46"))
            }
            setPadding(dpPx(16), dpPx(12), dpPx(16), dpPx(12))
            setOnClickListener {
                isPaused = true
                removeOverlay()
                updateNotification()
                onPauseStateChanged?.invoke(true)
            }
        }

        val btnLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpPx(10) }

        card.addView(badge, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(title, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(desc, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(btnBack, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(btnPause, btnLp)

        root.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }
        try {
            wm.addView(root, params)
            overlayView = root
            overlayBlockedPkg = pkg
        } catch (_: Exception) {
            overlayView = null
            overlayBlockedPkg = null
            bringAppToFront()
        }
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        overlayView = null
        overlayBlockedPkg = null
        try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            wm?.removeViewImmediate(view)
        } catch (_: Exception) {}
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "专注应用锁定服务", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }
    }

    private fun startForegroundCompat(notif: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleActionIntent = Intent(this, FocusGuardService::class.java).apply {
            action = if (isPaused) ACTION_RESUME else ACTION_PAUSE
        }
        val togglePi = PendingIntent.getService(
            this,
            2,
            toggleActionIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setColor(0xFF4F46E5.toInt())
            .setContentTitle(if (isPaused) "专注已暂停 · $focusTitle" else "专注锁定中 · $focusTitle")
            .setContentText(if (isPaused) "已临时解除其他应用访问限制" else "非白名单应用已受限，点击可返回专注")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, if (isPaused) "恢复专注限制" else "暂停限制", togglePi)
            .build()
    }
}
