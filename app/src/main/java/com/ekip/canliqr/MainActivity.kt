package com.ekip.canliqr

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.*
import android.hardware.camera2.params.MeteringRectangle
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Base64
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.webkit.*
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object NativeAlertPlayer {
    fun playChimeAndVibrate(context: Context, volumePct: Int, vibeEnabled: Boolean) {
        if (vibeEnabled) {
            try {
                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                    vm.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 180L, 80L, 220L), -1))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(longArrayOf(0L, 180L, 80L, 220L), -1)
                }
            } catch (_: Exception) {}
        }

        if (volumePct <= 0) return

        Thread {
            try {
                val sampleRate = 24000
                val totalMs = 520
                val numSamples = (sampleRate * totalMs) / 1000
                val pcm = ShortArray(numSamples)
                val ampScale = (volumePct.coerceIn(1, 100) / 100.0) * 32000.0

                for (i in 0 until numSamples) {
                    val tSec = i.toDouble() / sampleRate.toDouble()
                    val isSecondNote = tSec >= 0.16
                    val noteTime = if (isSecondNote) tSec - 0.16 else tSec
                    val freq = if (isSecondNote) 987.77 else 659.25

                    val attack = (noteTime / 0.012).coerceIn(0.0, 1.0)
                    val decay = exp(-noteTime * 7.5)
                    val env = attack * decay

                    val fundamental = sin(2.0 * PI * freq * noteTime)
                    val harmonic = 0.35 * sin(2.0 * PI * (freq * 2.0) * noteTime)
                    val sampleVal = ((fundamental + harmonic) / 1.35) * env * ampScale
                    pcm[i] = sampleVal.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }

                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()

                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()

                val track = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()

                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(totalMs.toLong() + 80L)
                track.stop()
                track.release()
            } catch (_: Exception) {}
        }.start()
    }
}

object QrScheduler {
    const val ACTION_ALARM_TRIGGER = "com.ekip.canliqr.ALARM_TRIGGER"

    fun isWithinActiveWindow(context: Context): Boolean {
        val prefs = context.getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("isApproved", false)) return false
        if (prefs.getBoolean("mode247", false)) return true

        val cal = Calendar.getInstance()
        val day = cal.get(Calendar.DAY_OF_WEEK)
        if (day !in Calendar.MONDAY..Calendar.FRIDAY) return false

        val minutesOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return minutesOfDay in (7 * 60 + 55)..(20 * 60 - 1)
    }

    fun scheduleNextBoundary(context: Context) {
        val prefs = context.getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("isApproved", false) || prefs.getBoolean("mode247", false)) return

        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, ScheduleReceiver::class.java).apply {
            action = ACTION_ALARM_TRIGGER
        }
        val pi = PendingIntent.getBroadcast(
            context,
            3001,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val now = Calendar.getInstance()
        val target = Calendar.getInstance()

        if (isWithinActiveWindow(context)) {
            target.set(Calendar.HOUR_OF_DAY, 20)
            target.set(Calendar.MINUTE, 0)
            target.set(Calendar.SECOND, 5)
            target.set(Calendar.MILLISECOND, 0)
        } else {
            target.set(Calendar.HOUR_OF_DAY, 7)
            target.set(Calendar.MINUTE, 55)
            target.set(Calendar.SECOND, 0)
            target.set(Calendar.MILLISECOND, 0)

            if (!target.after(now)) {
                target.add(Calendar.DAY_OF_YEAR, 1)
            }
            while (target.get(Calendar.DAY_OF_WEEK) !in Calendar.MONDAY..Calendar.FRIDAY) {
                target.add(Calendar.DAY_OF_YEAR, 1)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, target.timeInMillis, pi)
        } else {
            am.set(AlarmManager.RTC_WAKEUP, target.timeInMillis, pi)
        }
    }

    fun evaluateServiceState(context: Context) {
        scheduleNextBoundary(context)
        if (isWithinActiveWindow(context)) {
            try {
                val intent = Intent(context, QrListenerService::class.java)
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {}
        } else {
            try {
                context.stopService(Intent(context, QrListenerService::class.java))
            } catch (_: Exception) {}
        }
    }
}

class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        QrScheduler.evaluateServiceState(context)
    }
}

class NativeCamera2Overlay(
    private val activity: Activity,
    private val onFrameBase64: (String) -> Unit,
    private val onGalleryRequested: () -> Unit,
    private val onClosed: () -> Unit
) {
    val rootView: FrameLayout = FrameLayout(activity).apply {
        visibility = View.GONE
        setBackgroundColor(Color.BLACK)
        isClickable = true
        isFocusable = true
    }

    private val textureView = TextureView(activity)
    private val focusBox = View(activity)
    private val zoomBadge: TextView
    private val torchBtn: TextView
    private val zoomPills = mutableListOf<Pair<Float, TextView>>()

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private val cameraOpenCloseLock = Semaphore(1)

    private var selectedCameraId: String? = null
    private var sensorRect: Rect? = null
    private var previewSize: Size = Size(1920, 1080)
    private var maxZoom: Float = 6.0f
    private var currentZoom: Float = 1.0f
    private var torchOn: Boolean = false
    private var hasFlash: Boolean = false

    private val uiHandler = Handler(Looper.getMainLooper())
    private var frameGrabActive = false
    private var frameCounter = 0

    private val scaleDetector: ScaleGestureDetector

    init {
        val density = activity.resources.displayMetrics.density

        rootView.addView(
            textureView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Dimmed viewfinder border
        val reticleSize = (255 * density).toInt()
        val reticle = View(activity).apply {
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = 22 * density
                setStroke((2.5f * density).toInt(), Color.parseColor("#10B981"))
            }
        }
        rootView.addView(
            reticle,
            FrameLayout.LayoutParams(reticleSize, reticleSize, Gravity.CENTER)
        )

        // Tap-to-focus indicator box
        val focusSize = (72 * density).toInt()
        focusBox.apply {
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = 14 * density
                setStroke((2 * density).toInt(), Color.parseColor("#34D399"))
            }
        }
        rootView.addView(focusBox, FrameLayout.LayoutParams(focusSize, focusSize))

        // Top HUD bar
        val topBar = FrameLayout(activity).apply {
            setPadding(
                (16 * density).toInt(),
                (18 * density).toInt(),
                (16 * density).toInt(),
                (14 * density).toInt()
            )
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#CC000000"), Color.TRANSPARENT)
            )
        }

        val closeBtn = TextView(activity).apply {
            text = "✕ Kapat"
            setTextColor(Color.WHITE)
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(
                (14 * density).toInt(),
                (9 * density).toInt(),
                (14 * density).toInt(),
                (9 * density).toInt()
            )
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D918181D"))
                cornerRadius = 10 * density
                setStroke((1 * density).toInt(), Color.parseColor("#2EFFFFFF"))
            }
            setOnClickListener { close() }
        }
        topBar.addView(
            closeBtn,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            )
        )

        torchBtn = TextView(activity).apply {
            text = "Flaş"
            setTextColor(Color.parseColor("#E4E4E7"))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setPadding(
                (14 * density).toInt(),
                (9 * density).toInt(),
                (14 * density).toInt(),
                (9 * density).toInt()
            )
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D918181D"))
                cornerRadius = 10 * density
                setStroke((1 * density).toInt(), Color.parseColor("#2EFFFFFF"))
            }
            setOnClickListener { toggleTorch() }
        }
        topBar.addView(
            torchBtn,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        zoomBadge = TextView(activity).apply {
            text = "HD • 1.0x"
            setTextColor(Color.parseColor("#10B981"))
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setPadding(
                (11 * density).toInt(),
                (8 * density).toInt(),
                (11 * density).toInt(),
                (8 * density).toInt()
            )
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D909090B"))
                cornerRadius = 8 * density
                setStroke((1 * density).toInt(), Color.parseColor("#5510B981"))
            }
        }
        topBar.addView(
            zoomBadge,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            )
        )

        rootView.addView(
            topBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )

        // Bottom HUD bar
        val bottomBar = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                (16 * density).toInt(),
                (18 * density).toInt(),
                (16 * density).toInt(),
                (26 * density).toInt()
            )
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.parseColor("#E6000000"), Color.TRANSPARENT)
            )
        }

        val pillsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        listOf(1.0f, 2.0f, 3.0f, 5.0f).forEach { z ->
            val pill = TextView(activity).apply {
                text = "${z.toInt()}x"
                textSize = 12.5f
                typeface = Typeface.MONOSPACE
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(
                    (15 * density).toInt(),
                    (7 * density).toInt(),
                    (15 * density).toInt(),
                    (7 * density).toInt()
                )
                setOnClickListener { setZoom(z) }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins((5 * density).toInt(), 0, (5 * density).toInt(), 0)
            }
            pillsRow.addView(pill, lp)
            zoomPills.add(z to pill)
        }
        bottomBar.addView(pillsRow)

        val bottomActions = FrameLayout(activity).apply {
            setPadding(0, (14 * density).toInt(), 0, 0)
        }

        val galleryBtn = TextView(activity).apply {
            text = "Galeri"
            setTextColor(Color.parseColor("#F4F4F5"))
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(
                (14 * density).toInt(),
                (10 * density).toInt(),
                (14 * density).toInt(),
                (10 * density).toInt()
            )
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E618181D"))
                cornerRadius = 10 * density
                setStroke((1 * density).toInt(), Color.parseColor("#2EFFFFFF"))
            }
            setOnClickListener {
                close()
                onGalleryRequested()
            }
        }
        bottomActions.addView(
            galleryBtn,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            )
        )

        val hintText = TextView(activity).apply {
            text = "Netlemek için dokun • 2 parmak zoom"
            setTextColor(Color.parseColor("#A1A1AA"))
            textSize = 12f
        }
        bottomActions.addView(
            hintText,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            )
        )

        bottomBar.addView(bottomActions)
        rootView.addView(
            bottomBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        scaleDetector = ScaleGestureDetector(
            activity,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    setZoom(currentZoom * detector.scaleFactor)
                    return true
                }
            }
        )

        var downX = 0f
        var downY = 0f
        var multiTouch = false
        textureView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (event.pointerCount > 1) multiTouch = true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    multiTouch = false
                }
                MotionEvent.ACTION_UP -> {
                    if (!multiTouch && hypot((event.x - downX).toDouble(), (event.y - downY).toDouble()) < 25.0) {
                        triggerTapToFocus(event.x, event.y)
                    }
                }
            }
            true
        }

        updateZoomUI()
    }

    fun isOpen(): Boolean = rootView.visibility == View.VISIBLE

    fun open() {
        if (isOpen()) return
        rootView.visibility = View.VISIBLE
        currentZoom = 1.0f
        torchOn = false
        updateZoomUI()
        updateTorchUI()
        startBackgroundThread()

        if (textureView.isAvailable) {
            openCameraInternal(textureView.width, textureView.height)
        } else {
            textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                    openCameraInternal(width, height)
                }
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                    configureTransform(width, height)
                }
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
        }
    }

    fun close() {
        frameGrabActive = false
        uiHandler.removeCallbacks(frameGrabRunnable)
        closeCameraInternal()
        stopBackgroundThread()
        if (rootView.visibility == View.VISIBLE) {
            rootView.visibility = View.GONE
            onClosed()
        }
    }

    private fun startBackgroundThread() {
        if (cameraThread != null) return
        cameraThread = HandlerThread("CanliQRCamera2").apply { start() }
        cameraHandler = Handler(cameraThread!!.looper)
    }

    private fun stopBackgroundThread() {
        try {
            cameraThread?.quitSafely()
            cameraThread?.join(500)
        } catch (_: Exception) {}
        cameraThread = null
        cameraHandler = null
    }

    @SuppressLint("MissingPermission")
    private fun openCameraInternal(viewWidth: Int, viewHeight: Int) {
        val manager = activity.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        try {
            var bestId: String? = null
            var bestArea = 0L

            for (id in manager.cameraIdList) {
                val chars = manager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                    val area = if (active != null) active.width().toLong() * active.height().toLong() else 1L
                    if (bestId == null || area > bestArea) {
                        bestArea = area
                        bestId = id
                    }
                }
            }
            if (bestId == null && manager.cameraIdList.isNotEmpty()) {
                bestId = manager.cameraIdList[0]
            }
            selectedCameraId = bestId ?: return

            val chars = manager.getCameraCharacteristics(bestId)
            sensorRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            torchBtn.visibility = if (hasFlash) View.VISIBLE else View.GONE

            val hwMaxZoom = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 4.0f
            maxZoom = hwMaxZoom.coerceIn(2.0f, 10.0f)

            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(SurfaceTexture::class.java) ?: arrayOf(Size(1920, 1080))
            previewSize = chooseOptimalSize(sizes)

            configureTransform(viewWidth, viewHeight)

            if (!cameraOpenCloseLock.tryAcquire(2500, TimeUnit.MILLISECONDS)) return

            manager.openCamera(
                bestId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        cameraOpenCloseLock.release()
                        cameraDevice = camera
                        createPreviewSession()
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        cameraOpenCloseLock.release()
                        camera.close()
                        cameraDevice = null
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        cameraOpenCloseLock.release()
                        camera.close()
                        cameraDevice = null
                    }
                },
                cameraHandler
            )
        } catch (_: Exception) {
            cameraOpenCloseLock.release()
        }
    }

    private fun chooseOptimalSize(choices: Array<Size>): Size {
        // Pick crisp Full HD (1920x1080 or 1440x1080) without exceeding 1920px width for 60fps smoothness
        val hdCandidates = choices.filter { it.width in 1280..1920 && it.height in 720..1440 }
        if (hdCandidates.isNotEmpty()) {
            return hdCandidates.maxByOrNull { it.width * it.height } ?: hdCandidates[0]
        }
        return choices.minByOrNull { abs(it.width - 1920) + abs(it.height - 1080) } ?: Size(1280, 720)
    }

    private fun configureTransform(viewWidth: Int, viewHeight: Int) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        val matrix = Matrix()
        val viewAspect = viewWidth.toFloat() / viewHeight.toFloat()
        // Camera sensor in portrait has width=previewSize.height, height=previewSize.width
        val camW = previewSize.height.toFloat()
        val camH = previewSize.width.toFloat()
        val camAspect = camW / camH

        var scaleX = 1f
        var scaleY = 1f
        if (camAspect > viewAspect) {
            scaleX = camAspect / viewAspect
        } else {
            scaleY = viewAspect / camAspect
        }
        matrix.setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
        textureView.setTransform(matrix)
    }

    private fun createPreviewSession() {
        val device = cameraDevice ?: return
        val st = textureView.surfaceTexture ?: return
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        val surface = Surface(st)

        try {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(surface)
            applyHighQualityControls(builder)
            previewBuilder = builder

            @Suppress("DEPRECATION")
            device.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cameraDevice == null) return
                        captureSession = session
                        updateRepeatingRequest()
                        uiHandler.post {
                            frameGrabActive = true
                            frameCounter = 0
                            uiHandler.postDelayed(frameGrabRunnable, 220)
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {}
                },
                cameraHandler
            )
        } catch (_: Exception) {}
    }

    private fun applyHighQualityControls(builder: CaptureRequest.Builder) {
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_HIGH_QUALITY)
        builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
        builder.set(
            CaptureRequest.FLASH_MODE,
            if (torchOn && hasFlash) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF
        )

        val rect = sensorRect
        if (rect != null && currentZoom > 1.0f) {
            val cropW = (rect.width() / currentZoom).roundToInt()
            val cropH = (rect.height() / currentZoom).roundToInt()
            val left = (rect.width() - cropW) / 2
            val top = (rect.height() - cropH) / 2
            builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + cropW, top + cropH))
        } else if (rect != null) {
            builder.set(CaptureRequest.SCALER_CROP_REGION, rect)
        }
    }

    private fun updateRepeatingRequest() {
        val session = captureSession ?: return
        val builder = previewBuilder ?: return
        try {
            applyHighQualityControls(builder)
            session.setRepeatingRequest(builder.build(), null, cameraHandler)
        } catch (_: Exception) {}
    }

    private fun setZoom(z: Float) {
        currentZoom = z.coerceIn(1.0f, maxZoom)
        updateZoomUI()
        updateRepeatingRequest()
    }

    private fun updateZoomUI() {
        val rounded = (currentZoom * 10f).roundToInt() / 10f
        zoomBadge.text = "${previewSize.height}p • ${rounded}x"
        val density = activity.resources.displayMetrics.density
        for ((zVal, pill) in zoomPills) {
            val active = abs(zVal - currentZoom) < 0.35f
            pill.setTextColor(if (active) Color.parseColor("#052E16") else Color.parseColor("#D4D4D8"))
            pill.background = GradientDrawable().apply {
                setColor(if (active) Color.parseColor("#10B981") else Color.parseColor("#E018181D"))
                cornerRadius = 20 * density
                if (!active) setStroke((1 * density).toInt(), Color.parseColor("#28FFFFFF"))
            }
        }
    }

    private fun toggleTorch() {
        if (!hasFlash) return
        torchOn = !torchOn
        updateTorchUI()
        updateRepeatingRequest()
    }

    private fun updateTorchUI() {
        val density = activity.resources.displayMetrics.density
        torchBtn.text = if (torchOn) "Flaş Açık" else "Flaş"
        torchBtn.setTextColor(if (torchOn) Color.parseColor("#052E16") else Color.parseColor("#E4E4E7"))
        torchBtn.background = GradientDrawable().apply {
            setColor(if (torchOn) Color.parseColor("#10B981") else Color.parseColor("#D918181D"))
            cornerRadius = 10 * density
            if (!torchOn) setStroke((1 * density).toInt(), Color.parseColor("#2EFFFFFF"))
        }
    }

    private fun triggerTapToFocus(touchX: Float, touchY: Float) {
        val half = focusBox.width / 2f
        focusBox.x = (touchX - half).coerceIn(0f, max(0f, (rootView.width - focusBox.width).toFloat()))
        focusBox.y = (touchY - half).coerceIn(0f, max(0f, (rootView.height - focusBox.height).toFloat()))
        focusBox.visibility = View.VISIBLE
        uiHandler.removeCallbacks(hideFocusRunnable)
        uiHandler.postDelayed(hideFocusRunnable, 950)

        val session = captureSession ?: return
        val builder = previewBuilder ?: return
        val rect = sensorRect ?: return
        val vw = textureView.width.coerceAtLeast(1)
        val vh = textureView.height.coerceAtLeast(1)

        try {
            val activeCrop = builder.get(CaptureRequest.SCALER_CROP_REGION) ?: rect
            // Portrait sensor orientation (90 deg): screen Y -> sensor X, screen (1 - X) -> sensor Y
            val normX = (touchY / vh.toFloat()).coerceIn(0.05f, 0.95f)
            val normY = (1f - (touchX / vw.toFloat())).coerceIn(0.05f, 0.95f)

            val cx = activeCrop.left + (normX * activeCrop.width()).toInt()
            val cy = activeCrop.top + (normY * activeCrop.height()).toInt()
            val boxW = (activeCrop.width() * 0.14f).toInt().coerceAtLeast(80)
            val boxH = (activeCrop.height() * 0.14f).toInt().coerceAtLeast(80)

            val mRect = Rect(
                (cx - boxW).coerceIn(rect.left, rect.right - 1),
                (cy - boxH).coerceIn(rect.top, rect.bottom - 1),
                (cx + boxW).coerceIn(rect.left + 1, rect.right),
                (cy + boxH).coerceIn(rect.top + 1, rect.bottom)
            )
            val metering = arrayOf(MeteringRectangle(mRect, MeteringRectangle.METERING_WEIGHT_MAX - 1))

            builder.set(CaptureRequest.CONTROL_AF_REGIONS, metering)
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, metering)
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            session.capture(builder.build(), null, cameraHandler)

            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            session.setRepeatingRequest(builder.build(), null, cameraHandler)

            cameraHandler?.postDelayed({
                if (captureSession != null && previewBuilder != null) {
                    previewBuilder?.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    updateRepeatingRequest()
                }
            }, 1400)
        } catch (_: Exception) {}
    }

    private val hideFocusRunnable = Runnable {
        focusBox.visibility = View.GONE
    }

    private val frameGrabRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!frameGrabActive || !isOpen()) return
            try {
                if (textureView.isAvailable) {
                    frameCounter++
                    val fullBmp = textureView.getBitmap(720, 960)
                    if (fullBmp != null) {
                        val sendBmp = if (frameCounter % 2 == 0) {
                            // Alternate pass: crop center 55% viewfinder at full pixel density for distant boards
                            val cw = (fullBmp.width * 0.56f).toInt()
                            val ch = (fullBmp.height * 0.56f).toInt()
                            val sx = (fullBmp.width - cw) / 2
                            val sy = (fullBmp.height - ch) / 2
                            Bitmap.createBitmap(fullBmp, sx, sy, cw, ch)
                        } else {
                            fullBmp
                        }
                        val out = ByteArrayOutputStream()
                        sendBmp.compress(Bitmap.CompressFormat.JPEG, 86, out)
                        if (sendBmp !== fullBmp) sendBmp.recycle()
                        fullBmp.recycle()

                        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        onFrameBase64(b64)
                    }
                }
            } catch (_: Exception) {}
            if (frameGrabActive) {
                uiHandler.postDelayed(this, 170)
            }
        }
    }

    private fun closeCameraInternal() {
        try {
            cameraOpenCloseLock.acquire()
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
        } catch (_: Exception) {
        } finally {
            cameraOpenCloseLock.release()
        }
    }
}

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_AUTO_LOGIN_URL = "extra_auto_login_url"
        const val EXTRA_USER = "extra_user"
        const val EXTRA_PASS = "extra_pass"
        private const val FILE_CHOOSER_REQ = 1001
        private const val CAMERA_PERM_REQ = 1002
    }

    private val WEB_APP_URL = "https://enchanting-cassata-09e9b3.netlify.app"

    private lateinit var mainWebView: WebView
    private lateinit var loginContainer: FrameLayout
    private lateinit var loginWebView: WebView
    private lateinit var closeBtn: DraggableCloseButton
    private lateinit var nativeCameraOverlay: NativeCamera2Overlay

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var openCameraAfterPerm = false

    private var pendingUser = ""
    private var pendingPass = ""
    private var shouldInjectLogin = false

    private var lastAutoLoginUrl = ""
    private var lastAutoLoginTime = 0L

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableLockScreenWake()

        requestNeededPermissions()
        QrScheduler.evaluateServiceState(this)

        val density = resources.displayMetrics.density
        val root = FrameLayout(this)

        mainWebView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun getDefaultVideoPoster(): Bitmap {
                    return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                }

                override fun onPermissionRequest(request: PermissionRequest) {
                    runOnUiThread { request.grant(request.resources) }
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback

                    val pickIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "image/*"
                    }
                    val chooser = Intent.createChooser(pickIntent, "QR Fotoğrafı Seç")
                    return try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(chooser, FILE_CHOOSER_REQ)
                        true
                    } catch (_: Exception) {
                        this@MainActivity.filePathCallback?.onReceiveValue(null)
                        this@MainActivity.filePathCallback = null
                        false
                    }
                }
            }
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        }

        nativeCameraOverlay = NativeCamera2Overlay(
            activity = this,
            onFrameBase64 = { b64 ->
                mainWebView.evaluateJavascript("if(window.onNativeCameraFrame){window.onNativeCameraFrame('$b64');}", null)
            },
            onGalleryRequested = {
                mainWebView.evaluateJavascript("if(window.triggerGalleryFromNative){window.triggerGalleryFromNative();}", null)
            },
            onClosed = {}
        )

        loginContainer = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.WHITE)
        }

        loginWebView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!shouldInjectLogin || pendingUser.isEmpty() || pendingPass.isEmpty()) return

                    val qUser = JSONObject.quote(pendingUser)
                    val qPass = JSONObject.quote(pendingPass)

                    val js = """
                        (function() {
                          var attempts = 0;
                          var timer = setInterval(function() {
                            attempts++;
                            if (attempts > 35) { clearInterval(timer); return; }

                            function getDocs() {
                              var docs = [document];
                              var frames = document.querySelectorAll('iframe');
                              for (var f = 0; f < frames.length; f++) {
                                try {
                                  if (frames[f].contentDocument) docs.push(frames[f].contentDocument);
                                } catch (e) {}
                              }
                              return docs;
                            }

                            var targetDoc = null;
                            var passEl = null;
                            var docs = getDocs();
                            for (var d = 0; d < docs.length; d++) {
                              var p = docs[d].querySelector('input[type="password"]');
                              if (p) { targetDoc = docs[d]; passEl = p; break; }
                            }

                            if (!passEl || passEl.dataset.qrFilled) return;
                            passEl.dataset.qrFilled = '1';
                            clearInterval(timer);

                            var u = $qUser;
                            var p = $qPass;

                            function fill(el, val) {
                              if (!el) return;
                              el.focus();
                              el.dispatchEvent(new KeyboardEvent('keydown', { bubbles: true, key: 'a' }));
                              var setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value');
                              if (setter && setter.set) setter.set.call(el, val);
                              else el.value = val;
                              el.dispatchEvent(new Event('input', { bubbles: true }));
                              el.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, key: 'a' }));
                              el.dispatchEvent(new Event('change', { bubbles: true }));
                              el.blur();
                            }

                            var inputs = Array.from(targetDoc.querySelectorAll('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"])'));
                            var userEl = inputs.find(function(i) {
                              return /user|id|mail|tc|ogr|no|login|ad|kullanici/i.test((i.name||'') + (i.id||'') + (i.placeholder||''));
                            }) || inputs[0];

                            fill(userEl, u);
                            fill(passEl, p);

                            function triggerLogin() {
                              var form = passEl.closest('form');
                              var scope = form || targetDoc;
                              var candidates = Array.from(scope.querySelectorAll('button, input[type="submit"], input[type="button"], a, [role="button"]')).filter(function(el) {
                                var rect = el.getBoundingClientRect();
                                return rect.width > 0 && rect.height > 0;
                              });

                              var btn = candidates.find(function(b) {
                                var txt = (b.innerText || b.textContent || b.value || '').toLocaleLowerCase('tr-TR').trim();
                                if (txt.indexOf('devlet') !== -1 || txt.indexOf('unuttum') !== -1 || txt.indexOf('kayıt') !== -1) return false;
                                return txt === 'giriş yap' || txt === 'giris yap' || txt === 'oturum aç' || txt === 'giriş';
                              }) || candidates.find(function(b) {
                                var txt = (b.innerText || b.textContent || b.value || '').toLocaleLowerCase('tr-TR').trim();
                                if (txt.indexOf('devlet') !== -1 || txt.indexOf('unuttum') !== -1 || txt.indexOf('kayıt') !== -1) return false;
                                return /giriş|giris|login|oturum|onay|devam/.test(txt);
                              }) || scope.querySelector('button[type="submit"], input[type="submit"]');

                              if (btn) {
                                btn.disabled = false;
                                btn.removeAttribute('disabled');
                                btn.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));
                                btn.dispatchEvent(new MouseEvent('mouseup', { bubbles: true }));
                                btn.click();
                              }

                              passEl.focus();
                              passEl.dispatchEvent(new KeyboardEvent('keydown', { bubbles: true, key: 'Enter', code: 'Enter', keyCode: 13, which: 13 }));
                              passEl.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, key: 'Enter', code: 'Enter', keyCode: 13, which: 13 }));

                              if (form) {
                                try {
                                  if (form.requestSubmit) form.requestSubmit();
                                  else form.submit();
                                } catch (e) {}
                              }
                            }

                            setTimeout(triggerLogin, 350);
                            setTimeout(triggerLogin, 1100);
                          }, 150);
                        })();
                    """.trimIndent()

                    view?.evaluateJavascript(js, null)
                }
            }
        }

        closeBtn = DraggableCloseButton(this).apply {
            text = "✕ QR Odasına Dön"
            setTextColor(Color.WHITE)
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(
                (16 * density).toInt(),
                (11 * density).toInt(),
                (16 * density).toInt(),
                (11 * density).toInt()
            )
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#18181D"))
                cornerRadius = 24 * density
                setStroke((1 * density).toInt(), Color.parseColor("#10B981"))
            }
            elevation = 8 * density
            setOnClickListener {
                closeLoginOverlay()
            }
        }

        val btnParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        loginContainer.addView(loginWebView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        loginContainer.addView(closeBtn, btnParams)

        loginContainer.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val containerW = right - left
            val containerH = bottom - top
            if (containerW <= 0 || containerH <= 0 || closeBtn.width <= 0 || closeBtn.height <= 0) return@addOnLayoutChangeListener

            val maxW = (containerW - closeBtn.width).toFloat().coerceAtLeast(0f)
            val maxH = (containerH - closeBtn.height).toFloat().coerceAtLeast(0f)

            if (!closeBtn.hasCustomPosition) {
                closeBtn.x = maxW / 2f
                closeBtn.y = (maxH - 24f * density).coerceAtLeast(0f)
            } else {
                closeBtn.x = closeBtn.x.coerceIn(0f, maxW)
                closeBtn.y = closeBtn.y.coerceIn(0f, maxH)
            }
        }

        root.addView(mainWebView)
        root.addView(nativeCameraOverlay.rootView)
        root.addView(loginContainer)
        setContentView(root)

        mainWebView.loadUrl(WEB_APP_URL)
        handleIncomingAutoLoginIntent(intent)
    }

    override fun onPause() {
        if (nativeCameraOverlay.isOpen()) {
            nativeCameraOverlay.close()
        }
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERM_REQ && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (openCameraAfterPerm) {
                openCameraAfterPerm = false
                nativeCameraOverlay.open()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == FILE_CHOOSER_REQ) {
            val results: Array<Uri>? = if (resultCode == Activity.RESULT_OK && data != null) {
                val clip = data.clipData
                val dataStr = data.dataString
                when {
                    clip != null && clip.itemCount > 0 -> Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
                    dataStr != null -> arrayOf(Uri.parse(dataStr))
                    data.data != null -> arrayOf(data.data!!)
                    else -> null
                }
            } else {
                null
            }
            filePathCallback?.onReceiveValue(results)
            filePathCallback = null
            return
        }
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        enableLockScreenWake()
        handleIncomingAutoLoginIntent(intent)
    }

    private fun enableLockScreenWake() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            try {
                val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                km.requestDismissKeyguard(this, null)
            } catch (_: Exception) {}
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.CAMERA)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (perms.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), 100)
        }

        val prefs = getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("battery_prompted", false)) {
            prefs.edit().putBoolean("battery_prompted", true).apply()
            requestBatteryExemption()
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    openAppDetailsSettings()
                }
            }
        }
    }

    private fun openAppDetailsSettings() {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {}
    }

    private fun handleIncomingAutoLoginIntent(intent: Intent?) {
        if (intent == null) return
        val url = intent.getStringExtra(EXTRA_AUTO_LOGIN_URL) ?: return
        val prefs = getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE)
        val user = intent.getStringExtra(EXTRA_USER) ?: prefs.getString("userId", "") ?: ""
        val pass = intent.getStringExtra(EXTRA_PASS) ?: prefs.getString("password", "") ?: ""
        intent.removeExtra(EXTRA_AUTO_LOGIN_URL)

        if (url.isNotEmpty() && user.isNotEmpty() && pass.isNotEmpty()) {
            triggerAutoLogin(url, user, pass)
        }
    }

    private fun triggerAutoLogin(url: String, userId: String, password: String) {
        val now = System.currentTimeMillis()
        if (url == lastAutoLoginUrl && now - lastAutoLoginTime < 25_000L && loginContainer.visibility == View.VISIBLE) {
            return
        }
        lastAutoLoginUrl = url
        lastAutoLoginTime = now

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(2002)

        pendingUser = userId
        pendingPass = password
        shouldInjectLogin = true
        loginContainer.visibility = View.VISIBLE
        loginWebView.loadUrl(url)
    }

    private fun closeLoginOverlay() {
        shouldInjectLogin = false
        loginContainer.visibility = View.GONE
        loginWebView.loadUrl("about:blank")
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun openNativeCamera() {
            runOnUiThread {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    nativeCameraOverlay.open()
                } else {
                    openCameraAfterPerm = true
                    ActivityCompat.requestPermissions(this@MainActivity, arrayOf(Manifest.permission.CAMERA), CAMERA_PERM_REQ)
                }
            }
        }

        @JavascriptInterface
        fun closeNativeCamera() {
            runOnUiThread {
                nativeCameraOverlay.close()
            }
        }

        @JavascriptInterface
        fun autoLogin(url: String, userId: String, password: String) {
            runOnUiThread {
                triggerAutoLogin(url, userId, password)
            }
        }

        @JavascriptInterface
        fun getDeviceInfo(): String {
            val brand = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
            val model = Build.MODEL
            return if (model.startsWith(brand, ignoreCase = true)) model else "$brand $model"
        }

        @JavascriptInterface
        fun setAudioConfig(volumePct: Int, vibeEnabled: Boolean) {
            val prefs = getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE)
            prefs.edit()
                .putInt("audioVol", volumePct.coerceIn(0, 100))
                .putBoolean("vibeEnabled", vibeEnabled)
                .apply()
        }

        @JavascriptInterface
        fun playAlertTone(volumePct: Int, vibeEnabled: Boolean) {
            NativeAlertPlayer.playChimeAndVibrate(this@MainActivity, volumePct, vibeEnabled)
        }

        @JavascriptInterface
        fun syncConfig(
            room: String,
            userId: String,
            password: String,
            autoOpen: Boolean,
            deviceId: String,
            mode247: Boolean,
            isApproved: Boolean
        ) {
            val prefs = getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE)
            val oldRoom = prefs.getString("room", "")
            prefs.edit()
                .putString("room", room)
                .putString("userId", userId)
                .putString("password", password)
                .putBoolean("autoOpen", autoOpen)
                .putString("deviceId", deviceId)
                .putBoolean("mode247", mode247)
                .putBoolean("isApproved", isApproved)
                .apply()

            QrScheduler.evaluateServiceState(this@MainActivity)

            if (oldRoom != room && QrScheduler.isWithinActiveWindow(this@MainActivity)) {
                val restartIntent = Intent(this@MainActivity, QrListenerService::class.java).apply {
                    action = QrListenerService.ACTION_RECONNECT
                }
                ContextCompat.startForegroundService(this@MainActivity, restartIntent)
            }
        }

        @JavascriptInterface
        fun openBackgroundSettings() {
            runOnUiThread {
                requestBatteryExemption()
                openAppDetailsSettings()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            nativeCameraOverlay.isOpen() -> nativeCameraOverlay.close()
            loginContainer.visibility == View.VISIBLE -> closeLoginOverlay()
            else -> {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
        }
    }

    private class DraggableCloseButton(context: Context) : AppCompatTextView(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downRawX = 0f
        private var downRawY = 0f
        private var dX = 0f
        private var dY = 0f
        private var isDragging = false
        var hasCustomPosition = false

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val parentView = parent as? View ?: return super.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    dX = x - event.rawX
                    dY = y - event.rawY
                    isDragging = false
                    alpha = 0.85f
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dist = hypot((event.rawX - downRawX).toDouble(), (event.rawY - downRawY).toDouble())
                    if (!isDragging && dist > touchSlop) {
                        isDragging = true
                    }
                    if (isDragging) {
                        hasCustomPosition = true
                        val maxX = (parentView.width - width).toFloat().coerceAtLeast(0f)
                        val maxY = (parentView.height - height).toFloat().coerceAtLeast(0f)
                        x = (event.rawX + dX).coerceIn(0f, maxX)
                        y = (event.rawY + dY).coerceIn(0f, maxY)
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    alpha = 1f
                    if (!isDragging) {
                        performClick()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    alpha = 1f
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            return super.performClick()
        }
    }
}

class QrListenerService : Service() {

    companion object {
        const val CHANNEL_GUARD = "qr_guard_channel"
        const val CHANNEL_ALERT = "qr_alert_channel"
        const val NOTIF_GUARD_ID = 2001
        const val NOTIF_ALERT_ID = 2002
        const val ACTION_RECONNECT = "com.ekip.canliqr.RECONNECT"
    }

    @Volatile
    private var running = false
    private var workerThread: Thread? = null
    private var activeConn: HttpURLConnection? = null
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private val seenIds = LinkedHashSet<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()

        val notif = buildGuardNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_GUARD_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_GUARD_ID, notif)
        }

        if (!QrScheduler.isWithinActiveWindow(this)) {
            QrScheduler.scheduleNextBoundary(this)
            stopSelf()
            return
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        cpuWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CanliQR::BackgroundGuard").apply {
            setReferenceCounted(false)
            acquire()
        }

        startListeningLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!QrScheduler.isWithinActiveWindow(this)) {
            QrScheduler.scheduleNextBoundary(this)
            stopSelf()
            return START_NOT_STICKY
        }

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_GUARD_ID, buildGuardNotification())

        if (intent?.action == ACTION_RECONNECT) {
            try {
                activeConn?.disconnect()
            } catch (_: Exception) {}
        }
        if (!running) {
            startListeningLoop()
        }
        return START_STICKY
    }

    private fun buildGuardNotification(): Notification {
        val prefs = getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE)
        val mode247 = prefs.getBoolean("mode247", false)
        val scheduleLabel = if (mode247) "7/24 Aktif" else "Hafta İçi 08:00–20:00"

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_GUARD)
            .setSmallIcon(R.drawable.app_icon)
            .setContentTitle("Canlı QR Nöbette ($scheduleLabel)")
            .setContentText("QR paylaşıldığında ekran uyanıp otomatik giriş yapılır")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val guardChannel = NotificationChannel(
                CHANNEL_GUARD,
                "Arka Plan QR Dinleyici",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Ekran kapalıyken ekip kanalını dinler"
            }
            val alertChannel = NotificationChannel(
                CHANNEL_ALERT,
                "Acil QR Otomatik Giriş",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "QR geldiğinde ekranı uyandırıp giriş yapar"
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(guardChannel)
            nm.createNotificationChannel(alertChannel)
        }
    }

    private fun startListeningLoop() {
        running = true
        workerThread = Thread {
            while (running) {
                if (!QrScheduler.isWithinActiveWindow(this@QrListenerService)) {
                    QrScheduler.scheduleNextBoundary(this@QrListenerService)
                    stopSelf()
                    break
                }

                var conn: HttpURLConnection? = null
                try {
                    val prefs = getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE)
                    val room = (prefs.getString("room", "ekip-qr-9x82kLp74vQ_2026") ?: "ekip-qr-9x82kLp74vQ_2026")
                        .replace(Regex("[^a-zA-Z0-9_-]"), "")
                        .ifEmpty { "ekip-qr-9x82kLp74vQ_2026" }

                    val url = URL("https://ntfy.sh/$room/json?since=35s")
                    conn = (url.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15_000
                        readTimeout = 65_000
                        setRequestProperty("Accept", "application/x-ndjson")
                    }
                    activeConn = conn

                    BufferedReader(InputStreamReader(conn.inputStream, "UTF-8")).use { reader ->
                        while (running) {
                            val line = reader.readLine() ?: break
                            if (line.isBlank()) continue
                            handleStreamLine(line)
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    try {
                        conn?.disconnect()
                    } catch (_: Exception) {}
                    activeConn = null
                }

                if (running) {
                    try {
                        Thread.sleep(2000)
                    } catch (_: InterruptedException) {}
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    private fun handleStreamLine(line: String) {
        try {
            val wrapper = JSONObject(line)
            if (wrapper.optString("event") != "message") return

            val msgId = wrapper.optString("id")
            if (msgId.isEmpty() || seenIds.contains(msgId)) return
            seenIds.add(msgId)
            if (seenIds.size > 200) {
                val it = seenIds.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }

            val msgTimeSec = wrapper.optLong("time", 0L)
            if (msgTimeSec > 0L && System.currentTimeMillis() - (msgTimeSec * 1000L) > 50_000L) {
                return
            }

            val payload = JSONObject(wrapper.optString("message", "{}"))
            if (payload.optString("type") == "qr_checkin") return

            val rawUrl = payload.optString("url", "").trim()
            val sender = payload.optString("sender", "Ekip Üyesi")
            val senderDevId = payload.optString("deviceId", "")

            if (rawUrl.isEmpty()) return

            val prefs = getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("isApproved", false)) return

            val myDevId = prefs.getString("deviceId", "") ?: ""
            val autoOpen = prefs.getBoolean("autoOpen", true)
            val userId = prefs.getString("userId", "") ?: ""
            val password = prefs.getString("password", "") ?: ""

            if (!autoOpen || userId.isEmpty() || password.isEmpty()) return
            if (myDevId.isNotEmpty() && senderDevId == myDevId) return

            val targetUrl = normalizeLink(rawUrl) ?: return
            wakeAndLaunchAutoLogin(targetUrl, sender, userId, password)
        } catch (_: Exception) {}
    }

    private fun normalizeLink(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        if (trimmed.contains(".") && !trimmed.contains(" ")) {
            return "https://$trimmed"
        }
        return null
    }

    @SuppressLint("FullScreenIntentPolicy")
    private fun wakeAndLaunchAutoLogin(targetUrl: String, sender: String, userId: String, password: String) {
        val prefs = getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE)
        val audioVol = prefs.getInt("audioVol", 50)
        val vibeEnabled = prefs.getBoolean("vibeEnabled", true)
        NativeAlertPlayer.playChimeAndVibrate(this, audioVol, vibeEnabled)

        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            @Suppress("DEPRECATION")
            val screenLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "CanliQR::WakeScreenLock"
            )
            screenLock.acquire(15_000L)
        } catch (_: Exception) {}

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
            putExtra(MainActivity.EXTRA_AUTO_LOGIN_URL, targetUrl)
            putExtra(MainActivity.EXTRA_USER, userId)
            putExtra(MainActivity.EXTRA_PASS, password)
        }

        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            (System.currentTimeMillis() and 0xFFFF).toInt(),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val alertNotif = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.app_icon)
            .setContentTitle("$sender QR Okuttu — Giriş Yapılıyor")
            .setContentText(targetUrl)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(fullScreenPendingIntent)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ALERT_ID, alertNotif)

        try {
            startActivity(launchIntent)
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        running = false
        try {
            activeConn?.disconnect()
        } catch (_: Exception) {}
        try {
            if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release()
        } catch (_: Exception) {}
        super.onDestroy()
    }
}
