package com.igorzh.androiduvcviewer

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textview.MaterialTextView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.FragmentActivity

private const val USB_VIDEO_CLASS = 0x0E
private const val USB_VIDEO_STREAMING_SUBCLASS = 0x02

internal fun isUvcVideoDevice(device: UsbDevice): Boolean =
    (0 until device.interfaceCount).any { index ->
        val usbInterface = device.getInterface(index)
        usbInterface.interfaceClass == USB_VIDEO_CLASS &&
            usbInterface.interfaceSubclass == USB_VIDEO_STREAMING_SUBCLASS
    }

class MainActivity : FragmentActivity() {
    private lateinit var container: FrameLayout
    private lateinit var statusPanel: MaterialCardView
    private lateinit var statusText: TextView
    private lateinit var retryButton: MaterialButton
    private lateinit var dismissStatusButton: MaterialButton
    private var pendingFormatRetry: Runnable? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val permissionAction by lazy { "$packageName.USB_PERMISSION" }
    private val preferences by lazy { getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE) }

    private var usbReceiverRegistered = false
    private var permissionReceiverRegistered = false
    private var reconnectGeneration = 0
    private var activeDeviceId: Int? = null

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != permissionAction) return
            val generation = intent.getIntExtra(EXTRA_GENERATION, -1)
            val deviceId = intent.getIntExtra(EXTRA_DEVICE_ID, -1)
            if (generation != reconnectGeneration) return

            val usb = getSystemService(Context.USB_SERVICE) as UsbManager
            val device = usb.deviceList.values.firstOrNull {
                it.deviceId == deviceId && isUvcVideoDevice(it)
            }
            if (device == null) {
                showStatus("USB camera disconnected before permission was granted.")
                return
            }
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) &&
                usb.hasPermission(device)
            ) {
                showCameraFragment(generation, deviceId)
            } else {
                showStatus("USB permission denied. Connect the device and retry.")
            }
        }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = usbDeviceFrom(intent) ?: return
            if (!isUvcVideoDevice(device)) return
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED -> onDeviceDetached(device)
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> scheduleReconnect()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (savedInstanceState == null) ensureCameraPermissionAndConnect()
    }

    private fun buildUi() {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        container = FrameLayout(this).apply { id = View.generateViewId() }
        val root = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(container, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }

        val header = MaterialTextView(this).apply {
            text = "USB VIDEO"
            textSize = 11f
            letterSpacing = 0.14f
            setTextColor(0xFFB7C8D8.toInt())
        }
        statusText = MaterialTextView(this).apply {
            text = "Connect a USB UVC camera or capture card."
            textSize = 14f
            setTextColor(0xFFF3F5F7.toInt())
            setPadding(0, dp(5), 0, dp(2))
        }
        retryButton = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Scan again"
            isAllCaps = false
            setOnClickListener { ensureCameraPermissionAndConnect() }
        }
        dismissStatusButton = MaterialButton(this).apply {
            text = "×"
            textSize = 20f
            minWidth = dp(44)
            contentDescription = "Hide status"
            setOnClickListener { statusPanel.visibility = View.GONE }
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(header, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(dismissStatusButton)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(10), dp(12))
            addView(titleRow)
            addView(statusText)
            addView(retryButton, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
        }
        statusPanel = MaterialCardView(this).apply {
            radius = dp(20).toFloat()
            cardElevation = dp(8).toFloat()
            setCardBackgroundColor(0xF01B222B.toInt())
            strokeWidth = dp(1)
            strokeColor = 0xFF354454.toInt()
            addView(content)
        }
        root.addView(statusPanel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ).apply {
            // Keep the Material status panel below Android status-bar icons/cutouts.
            setMargins(dp(14), dp(56), dp(14), 0)
        })
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        if (!usbReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(usbReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(usbReceiver, filter)
            }
            usbReceiverRegistered = true
        }
        // USB detach broadcasts are occasionally missed by vendor USB stacks.
        // Verify the active device while foregrounded so a frozen TextureView cannot linger.
        mainHandler.removeCallbacks(usbPresenceWatchdog)
        mainHandler.post(usbPresenceWatchdog)
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveMode()
        if (this::container.isInitialized) reconcileUsbSession()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveMode()
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveMode() {
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    override fun onStop() {
        mainHandler.removeCallbacks(usbPresenceWatchdog)
        if (usbReceiverRegistered) {
            unregisterReceiver(usbReceiver)
            usbReceiverRegistered = false
        }
        // Do not keep a stale AUSBC Fragment/USB handle while the Activity is stopped.
        // Recreate the session through the normal permission gate when we return.
        invalidatePendingCameraWork()
        supportFragmentManager.findFragmentByTag(CAMERA_TAG)?.let {
            supportFragmentManager.beginTransaction()
                .remove(it)
                .commitNowAllowingStateLoss()
        }
        activeDeviceId = null
        super.onStop()
    }

    override fun onDestroy() {
        invalidatePendingCameraWork()
        mainHandler.removeCallbacksAndMessages(null)
        if (permissionReceiverRegistered) {
            unregisterReceiver(permissionReceiver)
            permissionReceiverRegistered = false
        }
        super.onDestroy()
    }

    private fun ensureCameraPermissionAndConnect() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION_REQUEST)
            showStatus("Camera permission is required by the Android USB camera stack.")
            return
        }
        requestUsbPermission()
    }

    @Deprecated("Use the Activity Result API")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != CAMERA_PERMISSION_REQUEST) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            requestUsbPermission()
        } else {
            showStatus("Camera permission denied. Allow it in Android settings and retry.")
        }
    }

    private fun requestUsbPermission() {
        val usb = getSystemService(Context.USB_SERVICE) as UsbManager
        val device = usb.deviceList.values.firstOrNull(::isUvcVideoDevice)
        if (device == null) {
            activeDeviceId = null
            showStatus("No UVC video device found. Connect a camera or capture card using USB OTG.")
            return
        }
        if (usb.hasPermission(device)) {
            showCameraFragment(reconnectGeneration, device.deviceId)
            return
        }

        if (!permissionReceiverRegistered) {
            val filter = IntentFilter(permissionAction)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(permissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(permissionReceiver, filter)
            }
            permissionReceiverRegistered = true
        }

        val requestIntent = Intent(permissionAction)
            .setPackage(packageName)
            .putExtra(EXTRA_GENERATION, reconnectGeneration)
            .putExtra(EXTRA_DEVICE_ID, device.deviceId)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(this, device.deviceId, requestIntent, flags)
        showStatus("Requesting USB permission for ${device.productName ?: "UVC device"}…")
        usb.requestPermission(device, pending)
    }

    private fun showCameraFragment(expectedGeneration: Int, expectedDeviceId: Int) {
        if (expectedGeneration != reconnectGeneration || isFinishing || isDestroyed) return
        val usb = getSystemService(Context.USB_SERVICE) as UsbManager
        val device = usb.deviceList.values.firstOrNull {
            it.deviceId == expectedDeviceId && isUvcVideoDevice(it)
        } ?: run {
            showStatus("USB device is no longer available. Reconnect it and scan again.")
            return
        }
        if (!usb.hasPermission(device)) {
            showStatus("USB permission is no longer available. Scan again.")
            return
        }

        activeDeviceId = expectedDeviceId
        preferences.edit().putString(KEY_FORMAT, FORMAT_MJPEG).apply()
        statusPanel.visibility = View.GONE
        if (supportFragmentManager.findFragmentByTag(CAMERA_TAG) == null) {
            supportFragmentManager.beginTransaction()
                .replace(container.id, UvcViewerFragment(), CAMERA_TAG)
                .commit()
        }
    }

    internal fun retryWithNextFormat(current: String, reason: String) {
        val next = if (current == FORMAT_MJPEG) FORMAT_YUYV else null
        if (next == null) {
            showStatus("UVC stream failed: $reason. Reconnect or try another device mode.")
            return
        }
        preferences.edit().putString(KEY_FORMAT, next).apply()
        showStatus("MJPEG stream did not start; retrying with YUYV…")
        pendingFormatRetry?.let(mainHandler::removeCallbacks)
        val generation = reconnectGeneration
        val retry = Runnable {
            pendingFormatRetry = null
            if (generation != reconnectGeneration || isFinishing || isDestroyed) return@Runnable
            val usb = getSystemService(Context.USB_SERVICE) as UsbManager
            val device = usb.deviceList.values.firstOrNull(::isUvcVideoDevice)
            if (device == null || device.deviceId != activeDeviceId || !usb.hasPermission(device)) {
                showStatus("USB device or permission is no longer available.")
                return@Runnable
            }
            supportFragmentManager.beginTransaction()
                .replace(container.id, UvcViewerFragment(), CAMERA_TAG)
                .commit()
        }
        pendingFormatRetry = retry
        mainHandler.postDelayed(retry, 500)
    }

    internal fun updateViewerStatus(message: String) {
        runOnUiThread {
            if (!this::statusText.isInitialized) return@runOnUiThread
            statusText.text = message
            if (message.startsWith("Video frames received:") ||
                message.startsWith("Preview active")
            ) {
                statusPanel.visibility = View.GONE
            } else if (message.startsWith("UVC error:") || message.startsWith("UVC camera closed")) {
                statusPanel.visibility = View.VISIBLE
            }
        }
    }

    private fun showStatus(message: String) {
        if (!this::statusText.isInitialized) return
        statusText.text = message
        statusPanel.visibility = View.VISIBLE
    }

    private val usbPresenceWatchdog = object : Runnable {
        override fun run() {
            if (!usbReceiverRegistered || isFinishing || isDestroyed) return
            val expectedId = activeDeviceId
            if (expectedId != null) {
                val usb = getSystemService(Context.USB_SERVICE) as UsbManager
                val stillPresent = usb.deviceList.values.any {
                    it.deviceId == expectedId && isUvcVideoDevice(it)
                }
                if (!stillPresent) {
                    onDeviceDetached(null)
                }
            }
            if (usbReceiverRegistered && !isFinishing && !isDestroyed) {
                mainHandler.postDelayed(this, 500)
            }
        }
    }

    private fun reconcileUsbSession() {
        if (!this::statusPanel.isInitialized || isFinishing || isDestroyed) return
        val usb = getSystemService(Context.USB_SERVICE) as UsbManager
        val device = usb.deviceList.values.firstOrNull(::isUvcVideoDevice)
        val fragment = supportFragmentManager.findFragmentByTag(CAMERA_TAG)
        if (activeDeviceId != null && device?.deviceId != activeDeviceId) {
            invalidatePendingCameraWork()
            fragment?.let {
                supportFragmentManager.beginTransaction()
                    .remove(it)
                    .commitNowAllowingStateLoss()
            }
            activeDeviceId = null
            if (device == null) showStatus("USB capture device is not connected.")
            else ensureCameraPermissionAndConnect()
        } else if (device != null && fragment == null && activeDeviceId == null) {
            // Activity may survive while AUSBC's Fragment is destroyed/recreated.
            // Re-enter the same permission gate and build a fresh camera session.
            activeDeviceId = null
            ensureCameraPermissionAndConnect()
        }
    }

    private fun invalidatePendingCameraWork() {
        reconnectGeneration++
        pendingFormatRetry?.let(mainHandler::removeCallbacks)
        pendingFormatRetry = null
    }

    private fun onDeviceDetached(device: UsbDevice?) {
        invalidatePendingCameraWork()
        activeDeviceId = null
        supportFragmentManager.findFragmentByTag(CAMERA_TAG)?.let {
            supportFragmentManager.beginTransaction()
                .remove(it)
                .commitNowAllowingStateLoss()
        }
        showStatus("USB video device disconnected. Camera resources released.")
    }

    private fun scheduleReconnect() {
        val generation = ++reconnectGeneration
        fun checkForDevice(attempt: Int) {
            if (generation != reconnectGeneration || isFinishing || isDestroyed ||
                !usbReceiverRegistered
            ) return
            val usb = getSystemService(Context.USB_SERVICE) as UsbManager
            val device = usb.deviceList.values.firstOrNull(::isUvcVideoDevice)
            if (device != null) {
                supportFragmentManager.findFragmentByTag(CAMERA_TAG)?.let {
                    supportFragmentManager.beginTransaction()
                        .remove(it)
                        .commitNowAllowingStateLoss()
                }
                activeDeviceId = null
                ensureCameraPermissionAndConnect()
                return
            }
            if (attempt < 20) {
                mainHandler.postDelayed({ checkForDevice(attempt + 1) }, 300)
            } else {
                showStatus("USB device did not become available. Connect it and tap Retry detection.")
            }
        }
        mainHandler.postDelayed({ checkForDevice(0) }, 250)
    }

    private fun usbDeviceFrom(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    companion object {
        private const val CAMERA_PERMISSION_REQUEST = 2311
        private const val EXTRA_GENERATION = "usb_session_generation"
        private const val EXTRA_DEVICE_ID = "usb_device_id"
        private const val CAMERA_TAG = "uvc-viewer"
        private const val PREFERENCES = "uvc_viewer_settings"
        internal const val KEY_FORMAT = "active_format"
        internal const val FORMAT_MJPEG = "FORMAT_MJPEG"
        internal const val FORMAT_YUYV = "FORMAT_YUYV"
    }
}
