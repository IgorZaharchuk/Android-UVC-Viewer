package com.igorzh.androiduvcviewer

import android.graphics.Color
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.jiangdg.ausbc.MultiCameraClient
import com.jiangdg.ausbc.base.CameraFragment
import com.jiangdg.ausbc.callback.ICameraStateCallBack
import com.jiangdg.ausbc.callback.IPreviewDataCallBack
import com.jiangdg.ausbc.camera.bean.CameraRequest
import com.jiangdg.ausbc.widget.AspectRatioTextureView
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class UvcViewerFragment : CameraFragment() {
    private lateinit var previewContainer: FrameLayout
    private lateinit var previewView: AspectRatioTextureView
    private lateinit var statusText: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val frameCount = AtomicLong(0)
    private val fallbackStarted = AtomicBoolean(false)
    private var lastFpsSampleAtMs = 0L
    private var lastFpsSampleCount = 0L

    private val requestedFormat: String
        get() = requireContext()
            .getSharedPreferences("uvc_viewer_settings", android.content.Context.MODE_PRIVATE)
            .getString(MainActivity.KEY_FORMAT, MainActivity.FORMAT_MJPEG)
            ?: MainActivity.FORMAT_MJPEG

    private val previewCallback = object : IPreviewDataCallBack {
        override fun onPreviewData(
            data: ByteArray?,
            width: Int,
            height: Int,
            format: IPreviewDataCallBack.DataFormat
        ) {
            if (data == null) return
            val count = frameCount.incrementAndGet()
            val now = SystemClock.elapsedRealtime()
            if (count == 1L) {
                mainHandler.post {
                    if (isAdded && ::statusText.isInitialized) statusText.visibility = View.GONE
                    (activity as? MainActivity)?.updateViewerStatus(
                        "Video frames received: ${width}×${height}, callback format=${format.name}"
                    )
                }
            }
            if (now - lastFpsSampleAtMs >= 1000L) {
                val elapsed = (now - lastFpsSampleAtMs).coerceAtLeast(1L)
                val fps = if (lastFpsSampleAtMs == 0L) 0.0
                else (count - lastFpsSampleCount) * 1000.0 / elapsed
                lastFpsSampleAtMs = now
                lastFpsSampleCount = count
                val message = String.format(
                    Locale.US,
                    "Preview active · %.1f callback FPS · %dx%d · %s · %d frames",
                    fps, width, height, format.name, count
                )
                mainHandler.post {
                    if (isAdded) (activity as? MainActivity)?.updateViewerStatus(message)
                }
            }
        }
    }

    override fun getRootView(inflater: LayoutInflater, container: ViewGroup?): View {
        previewContainer = FrameLayout(requireContext()).apply {
            setBackgroundColor(Color.BLACK)
        }
        statusText = TextView(requireContext()).apply {
            text = "Starting UVC preview…"
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(12, 8, 12, 8)
            setBackgroundColor(0x99000000.toInt())
        }
        val root = FrameLayout(requireContext()).apply {
            setBackgroundColor(Color.BLACK)
            addView(previewContainer, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
            addView(statusText, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ))
        }
        return root
    }

    override fun getCameraView(): AspectRatioTextureView {
        previewView = AspectRatioTextureView(requireContext())
        return previewView
    }

    override fun getCameraViewContainer(): ViewGroup = previewContainer

    override fun getGravity(): Int = Gravity.CENTER

    override fun getDefaultCamera(): UsbDevice? {
        val usb = requireContext().getSystemService(android.content.Context.USB_SERVICE) as UsbManager
        return usb.deviceList.values.firstOrNull(::isUvcVideoDevice)
    }

    override fun getCameraRequest(): CameraRequest {
        val format = if (requestedFormat == MainActivity.FORMAT_YUYV) {
            CameraRequest.PreviewFormat.FORMAT_YUYV
        } else {
            CameraRequest.PreviewFormat.FORMAT_MJPEG
        }
        return CameraRequest.Builder()
            .setPreviewWidth(1920)
            .setPreviewHeight(1080)
            .setRenderMode(CameraRequest.RenderMode.NORMAL)
            .setAspectRatioShow(false)
            .setPreviewFormat(format)
            .setRawPreviewData(true)
            .setAudioSource(CameraRequest.AudioSource.NONE)
            .create()
    }

    override fun onCameraState(
        self: MultiCameraClient.ICamera,
        code: ICameraStateCallBack.State,
        msg: String?
    ) {
        when (code) {
            ICameraStateCallBack.State.OPENED -> {
                frameCount.set(0)
                lastFpsSampleAtMs = 0L
                lastFpsSampleCount = 0L
                addPreviewDataCallBack(previewCallback)
                statusText.text = "Camera opened; waiting for decoded frames…"
                statusText.visibility = View.VISIBLE
                (activity as? MainActivity)?.updateViewerStatus("UVC device opened. Waiting for video…")
                val generation = SystemClock.elapsedRealtime()
                mainHandler.postDelayed({
                    if (isAdded && frameCount.get() == 0L &&
                        fallbackStarted.compareAndSet(false, true)
                    ) {
                        (activity as? MainActivity)?.retryWithNextFormat(
                            requestedFormat,
                            "camera opened but no preview frames arrived after 7 seconds (session $generation)"
                        )
                    }
                }, 7000L)
            }
            ICameraStateCallBack.State.CLOSED -> {
                removePreviewDataCallBack(previewCallback)
                statusText.text = "UVC camera closed"
                statusText.visibility = View.GONE
                (activity as? MainActivity)?.updateViewerStatus("UVC camera closed.")
            }
            ICameraStateCallBack.State.ERROR -> {
                statusText.visibility = View.GONE
                if (fallbackStarted.compareAndSet(false, true)) {
                    (activity as? MainActivity)?.retryWithNextFormat(
                        requestedFormat,
                        msg ?: "UVC camera open error"
                    )
                } else {
                    (activity as? MainActivity)?.updateViewerStatus("UVC error: ${msg ?: "unknown error"}")
                }
            }
        }
    }

    override fun clear() {
        removePreviewDataCallBack(previewCallback)
        mainHandler.removeCallbacksAndMessages(null)
        super.clear()
    }
}
