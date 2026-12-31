package com.discpool.aimhelper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.Mat
import kotlin.math.abs

/**
 * Foreground service that manages:
 * 1) MediaProjection screen capture (visual-only)
 * 2) Click-through transparent [OverlayView] drawing aim guidelines
 * 3) Small draggable floating "Auto Aim ON/OFF" toggle button
 */
class OverlayService : Service() {

    companion object {
        const val ACTION_START = "com.discpool.aimhelper.ACTION_START"
        const val ACTION_STOP = "com.discpool.aimhelper.ACTION_STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        private const val CHANNEL_ID = "discpool_aim_helper_channel"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private var overlayView: OverlayView? = null
    private var toggleButton: TextView? = null
    private var screenCapturer: ScreenCapturer? = null

    private val detector = Detector()
    private val physics = Physics()
    private val bestShot = BestShot(physics)

    @Volatile
    private var autoAimEnabled: Boolean = true

    private var screenWidth: Int = 1080
    private var screenHeight: Int = 2400
    private var densityDpi: Int = DisplayMetrics.DENSITY_DEFAULT

    private var frameCount = 0
    private var fpsStartMs = System.currentTimeMillis()
    private var currentFps = 0.0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        OpenCVLoader.initLocal()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        readScreenMetrics()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                // Android 14+ requires startForeground with MEDIA_PROJECTION type
                // BEFORE invoking MediaProjectionManager.getMediaProjection().
                val notification = buildNotification()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }

                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, -1)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (resultData == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }

                setupOverlayViews()
                startCapture(resultCode, resultData)
                isRunning = true
            }
        }
        return START_NOT_STICKY
    }

    /** Retrieve full physical display resolution including system bars. */
    private fun readScreenMetrics() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
            densityDpi = resources.configuration.densityDpi
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            screenWidth = dm.widthPixels
            screenHeight = dm.heightPixels
            densityDpi = dm.densityDpi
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

    /** Add the full-screen click-through canvas overlay and the draggable toggle pill. */
    private fun setupOverlayViews() {
        if (overlayView == null) {
            val view = OverlayView(this).apply {
                isClickable = false
                isFocusable = false
            }
            val params = WindowManager.LayoutParams(
                screenWidth,
                screenHeight,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }
            windowManager.addView(view, params)
            overlayView = view
        }

        if (toggleButton == null) {
            val button = TextView(this).apply {
                text = "Auto Aim ON"
                setTextColor(Color.WHITE)
                textSize = 13f
                setPadding(36, 20, 36, 20)
                setBackgroundResource(R.drawable.bg_floating_toggle_on)
            }

            val btnParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 32
                y = (screenHeight * 0.16).toInt()
            }

            val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
            var startX = 0
            var startY = 0
            var downRawX = 0f
            var downRawY = 0f
            var dragging = false

            button.setOnTouchListener(View.OnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = btnParams.x
                        startY = btnParams.y
                        downRawX = event.rawX
                        downRawY = event.rawY
                        dragging = false
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - downRawX).toInt()
                        val dy = (event.rawY - downRawY).toInt()
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                            dragging = true
                        }
                        if (dragging) {
                            btnParams.x = (startX + dx).coerceIn(0, screenWidth - 100)
                            btnParams.y = (startY + dy).coerceIn(0, screenHeight - 100)
                            windowManager.updateViewLayout(button, btnParams)
                        }
                        true
                    }

                    MotionEvent.ACTION_UP -> {
                        if (!dragging) {
                            autoAimEnabled = !autoAimEnabled
                            updateToggleAppearance(button)
                            if (!autoAimEnabled) {
                                overlayView?.clear()
                            }
                        }
                        true
                    }

                    else -> false
                }
            })

            windowManager.addView(button, btnParams)
            toggleButton = button
        }
    }

    private fun updateToggleAppearance(button: TextView) {
        if (autoAimEnabled) {
            button.text = "Auto Aim ON"
            button.setBackgroundResource(R.drawable.bg_floating_toggle_on)
        } else {
            button.text = "Auto Aim OFF"
            button.setBackgroundResource(R.drawable.bg_floating_toggle_off)
        }
    }

    /** Create MediaProjection and attach [ScreenCapturer]. */
    private fun startCapture(resultCode: Int, data: Intent) {
        screenCapturer?.stop()
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(resultCode, data) ?: run {
            stopSelf()
            return
        }

        screenCapturer = ScreenCapturer(
            mediaProjection = projection,
            width = screenWidth,
            height = screenHeight,
            densityDpi = densityDpi,
            onFrame = { rgbaMat -> processFrame(rgbaMat) },
            onProjectionStopped = { stopSelf() }
        ).also { it.start() }
    }

    /** Update FPS counter once per second. */
    private fun updateFps() {
        frameCount++
        val now = System.currentTimeMillis()
        val elapsed = now - fpsStartMs
        if (elapsed >= 1000L) {
            currentFps = (frameCount * 1000.0) / elapsed
            frameCount = 0
            fpsStartMs = now
        }
    }

    /** Run detection -> BestShot -> Physics -> push state to [OverlayView]. */
    private fun processFrame(rgbaMat: Mat) {
        if (!autoAimEnabled) {
            overlayView?.clear()
            return
        }

        // Verify capture is not completely black (e.g., blocked screen or empty surface).
        val meanRgba = Core.mean(rgbaMat)
        val meanBrightness = (meanRgba.`val`[0] + meanRgba.`val`[1] + meanRgba.`val`[2]) / 3.0
        if (meanBrightness < 5.0) {
            updateFps()
            overlayView?.updateState(
                OverlayState(
                    active = true,
                    detection = null,
                    shot = null,
                    segments = emptyList(),
                    fps = currentFps,
                    statusText = "Black capture"
                )
            )
            return
        }

        val det = detector.detectAll(rgbaMat)
        val striker = det.striker
        val allPucks = det.whitePucks + det.blackPucks

        var shot: ShotInfo? = null
        var segments: List<Segment> = emptyList()
        var status = "No striker"

        if (striker != null) {
            shot = bestShot.choose(
                striker = striker,
                pucks = allPucks,
                pockets = det.pockets,
                boardRect = det.boardRect,
                frameWidth = rgbaMat.cols().toDouble()
            )
            if (shot != null) {
                segments = physics.predict(
                    striker = striker,
                    aimDir = shot.aimDir,
                    pucks = allPucks,
                    pockets = det.pockets,
                    boardRect = det.boardRect,
                    frameWidth = rgbaMat.cols().toDouble(),
                    maxSteps = Config.MAX_RAY_STEPS
                )
                val flag = if (shot.clearPath) "" else " [BLK]"
                status = String.format("Ang %.0f° | W:%d B:%d%s", shot.angleDeg, det.whitePucks.size, det.blackPucks.size, flag)
            } else {
                status = "No clear shot (W:${det.whitePucks.size} B:${det.blackPucks.size})"
            }
        }

        updateFps()

        overlayView?.updateState(
            OverlayState(
                active = true,
                detection = det,
                shot = shot,
                segments = segments,
                fps = currentFps,
                statusText = status
            )
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingFlags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val openPending = PendingIntent.getActivity(this, 0, openIntent, pendingFlags)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(openPending)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        screenCapturer?.stop()
        screenCapturer = null

        overlayView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {}
        }
        overlayView = null

        toggleButton?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {}
        }
        toggleButton = null

        super.onDestroy()
    }
}
