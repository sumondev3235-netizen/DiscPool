package com.discpool.aimhelper

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.opencv.android.OpenCVLoader

/**
 * Entry screen to request permissions and start/stop the visual-only Auto Aim overlay service.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private var openCvLoaded = false
    private var projectionResultCode: Int = Activity.RESULT_CANCELED
    private var projectionData: Intent? = null

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            projectionResultCode = result.resultCode
            projectionData = result.data
            Toast.makeText(this, "Screen capture permission granted.", Toast.LENGTH_SHORT).show()
        } else {
            projectionResultCode = Activity.RESULT_CANCELED
            projectionData = null
            Toast.makeText(this, "Screen capture permission denied.", Toast.LENGTH_SHORT).show()
        }
        updateStatus()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        updateStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        openCvLoaded = OpenCVLoader.initLocal()

        requestNotificationPermissionIfNeeded()

        findViewById<Button>(R.id.btnOverlayPermission).setOnClickListener {
            openOverlayPermissionSettings()
        }

        findViewById<Button>(R.id.btnMediaProjection).setOnClickListener {
            requestScreenCapturePermission()
        }

        findViewById<Button>(R.id.btnStartService).setOnClickListener {
            startOverlayService()
        }

        findViewById<Button>(R.id.btnStopService).setOnClickListener {
            stopOverlayService()
        }

        updateStatus()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun hasOverlayPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun openOverlayPermissionSettings() {
        if (hasOverlayPermission()) {
            Toast.makeText(this, "Overlay permission already granted.", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun requestScreenCapturePermission() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun startOverlayService() {
        if (!openCvLoaded) {
            Toast.makeText(this, "OpenCV failed to initialize.", Toast.LENGTH_LONG).show()
            return
        }
        if (!hasOverlayPermission()) {
            Toast.makeText(this, "Grant 'Display over other apps' first.", Toast.LENGTH_SHORT).show()
            openOverlayPermissionSettings()
            return
        }
        val data = projectionData
        if (projectionResultCode != Activity.RESULT_OK || data == null) {
            Toast.makeText(this, "Allow screen capture (step 2) first.", Toast.LENGTH_SHORT).show()
            requestScreenCapturePermission()
            return
        }

        val intent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_START
            putExtra(OverlayService.EXTRA_RESULT_CODE, projectionResultCode)
            putExtra(OverlayService.EXTRA_RESULT_DATA, data)
        }
        ContextCompat.startForegroundService(this, intent)

        // Android 14 MediaProjection tokens are single-use; clear after handing to service.
        projectionResultCode = Activity.RESULT_CANCELED
        projectionData = null

        Toast.makeText(this, "Overlay started! Open Carrom Disc Pool.", Toast.LENGTH_SHORT).show()
        updateStatus()
    }

    private fun stopOverlayService() {
        if (!OverlayService.isRunning) {
            Toast.makeText(this, "Overlay service is not running.", Toast.LENGTH_SHORT).show()
            updateStatus()
            return
        }
        val intent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_STOP
        }
        startService(intent)
        Toast.makeText(this, "Overlay service stopped.", Toast.LENGTH_SHORT).show()
        tvStatus.postDelayed({ updateStatus() }, 250L)
    }

    private fun updateStatus() {
        val overlayOk = if (hasOverlayPermission()) "GRANTED" else "MISSING"
        val captureOk = if (projectionData != null && projectionResultCode == Activity.RESULT_OK) {
            "READY"
        } else {
            "Tap step 2"
        }
        val cvOk = if (openCvLoaded) "LOADED" else "FAILED"
        val runningOk = if (OverlayService.isRunning) "RUNNING" else "STOPPED"

        tvStatus.text = buildString {
            appendLine("OpenCV: $cvOk")
            appendLine("Overlay Permission: $overlayOk")
            appendLine("Screen Capture Token: $captureOk")
            append("Overlay Service: $runningOk")
        }
    }
}
