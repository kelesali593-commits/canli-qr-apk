package com.ekip.canliqr

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.Camera
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.net.http.SslError
import android.os.*
import android.provider.Settings
import android.util.Base64
import android.view.*
import android.webkit.*
import android.widget.*
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : Activity() {

    companion object {
        const val WEB_APP_URL = "https://enchanting-cassata-09e9b3.netlify.app"
        const val DEFAULT_ROOM = "ekip-qr-9x82kLp74vQ_2026"
        const val EXTRA_AUTO_LOGIN_URL = "extra_auto_login_url"
        const val EXTRA_USER = "extra_user"
        const val EXTRA_PASS = "extra_pass"
        private const val REQ_PERMISSIONS = 1001
        private const val REQ_FILE_CHOOSER = 1002
    }

    private lateinit var rootLayout: FrameLayout
    private lateinit var mainWebView: WebView

    // Auto-Login Overlay (Beyaz Ekran Korumalı)
    private lateinit var loginOverlay: FrameLayout
    private lateinit var loginWebView: WebView
    private lateinit var loginProgressBar: ProgressBar
    private var currentLoginUrl: String = ""
    private var lastLoginLoadMs: Long = 0L
    private var pendingLoginUser: String = ""
    private var pendingLoginPass: String = "" 

    // Native HD Camera Overlay
    private var cameraOverlay: FrameLayout? = null
    @Suppress("DEPRECATION")
    private var camera: Camera? = null
    private var flashOn = false
    private var currentZoomIdx = 0
    private var lastFrameSentMs = 0L
    private var isCameraActive = false

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val ioExecutor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Kilit ekranı üstünde açılma, ekran uyandırma ve kilit aşma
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
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#09090b"))
        }
        setContentView(rootLayout)

        setupMainWebView()
        setupLoginOverlay()
        requestNeededPermissions()
        ensureListenerServiceRunning()

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val url = intent?.getStringExtra(EXTRA_AUTO_LOGIN_URL) ?: return
        val prefs = getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE)
        val user = intent.getStringExtra(EXTRA_USER) ?: prefs.getString("userId", "") ?: ""
        val pass = intent.getStringExtra(EXTRA_PASS) ?: prefs.getString("password", "") ?: ""
        intent.removeExtra(EXTRA_AUTO_LOGIN_URL)
        openLoginOverlay(url, user, pass)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupMainWebView() {
        mainWebView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#09090b"))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                allowFileAccess = true
                allowContentAccess = true
                // v8: Netlify güncellemeleri anında düşsün diye önbellek kapalı
                cacheMode = WebSettings.LOAD_NO_CACHE
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            clearCache(true)

            addJavascriptInterface(AndroidBridge(), "AndroidBridge")

            webViewClient = object : WebViewClient() {
                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                    handler?.proceed()
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    mainHandler.post { request?.grant(request.resources) }
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback
                    return try {
                        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "image/*"
                        }
                        @Suppress("DEPRECATION")
                        startActivityForResult(Intent.createChooser(intent, "QR Fotoğrafı Seç"), REQ_FILE_CHOOSER)
                        true
                    } catch (e: Exception) {
                        this@MainActivity.filePathCallback = null
                        false
                    }
                }
            }
        }

        rootLayout.addView(mainWebView)
        mainWebView.loadUrl("$WEB_APP_URL?v=8&t=${System.currentTimeMillis()}")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupLoginOverlay() {
        loginOverlay = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#09090b"))
            visibility = View.GONE
        }

        loginWebView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.WHITE)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                loadWithOverviewMode = true
                useWideViewPort = true
                builtInZoomControls = true
                displayZoomControls = false
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                // Güncel Chrome Mobile User-Agent (eski/uyumsuz WebView beyaz ekranını önler)
                userAgentString = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    loginProgressBar.progress = newProgress
                    loginProgressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                }
            }

            webViewClient = object : WebViewClient() {
                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                    // Üniversite portalı SSL ara sertifika sorunlarında beyaz ekranda kalmayı önler
                    handler?.proceed()
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val u = request?.url?.toString() ?: return false
                    if (u.startsWith("http://") || u.startsWith("https://")) {
                        currentLoginUrl = u
                        return false
                    }
                    return true
                }

                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) {
                        Toast.makeText(
                            this@MainActivity,
                            "Sayfa yüklenemedi, alttan 'Tarayıcıda Aç' deneyebilirsin.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    loginProgressBar.visibility = View.GONE
                    if (pendingLoginUser.isNotEmpty() && pendingLoginPass.isNotEmpty()) {
                        injectAutoLoginJs(view, pendingLoginUser, pendingLoginPass)
                    }
                }
            }
        }

        loginProgressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(4),
                Gravity.TOP
            )
            max = 100
            visibility = View.GONE
        }

        // Alt Yüzer Kontrol Çubuğu: "✕ QR Odasına Dön" + "Tarayıcıda Aç"
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(22)
            }
        }

        val closeBtn = Button(this).apply {
            text = "✕ QR Odasına Dön"
            setTextColor(Color.WHITE)
            textSize = 13f
            isAllCaps = false
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6111114"))
                setStroke(dp(1), Color.parseColor("#10b981"))
                cornerRadius = dp(24).toFloat()
            }
            setOnClickListener { closeLoginOverlay() }
        }

        val extBtn = Button(this).apply {
            text = "Tarayıcıda Aç"
            setTextColor(Color.parseColor("#10b981"))
            textSize = 13f
            isAllCaps = false
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6111114"))
                setStroke(dp(1), Color.parseColor("#3f3f46"))
                cornerRadius = dp(24).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8) }
            setOnClickListener {
                if (currentLoginUrl.isNotEmpty()) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(currentLoginUrl)))
                    } catch (_: Exception) {}
                }
            }
        }

        bottomBar.addView(closeBtn)
        bottomBar.addView(extBtn)

        loginOverlay.addView(loginWebView)
        loginOverlay.addView(loginProgressBar)
        loginOverlay.addView(bottomBar)
        rootLayout.addView(loginOverlay)
    }

    private fun openLoginOverlay(url: String, user: String, pass: String) {
        mainHandler.post {
            val now = System.currentTimeMillis()
            if (loginOverlay.visibility == View.VISIBLE && currentLoginUrl == url && (now - lastLoginLoadMs) < 5000L) {
                return@post
            }
            lastLoginLoadMs = now
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
                try {
                    val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                    km.requestDismissKeyguard(this, null)
                } catch (_: Exception) {}
            }
            currentLoginUrl = url
            pendingLoginUser = user
            pendingLoginPass = pass
            loginOverlay.visibility = View.VISIBLE
            loginProgressBar.visibility = View.VISIBLE
            loginWebView.loadUrl(url)
        }
    }

    private fun closeLoginOverlay() {
        mainHandler.post {
            loginOverlay.visibility = View.GONE
            loginWebView.stopLoading()
            loginWebView.loadUrl("about:blank")
        }
    }

    private fun injectAutoLoginJs(view: WebView?, user: String, pass: String) {
        val uEsc = JSONObject.quote(user)
        val pEsc = JSONObject.quote(pass)
        val js = """
            (function() {
              if (window.__cqrAutoRunning) return;
              window.__cqrAutoRunning = true;
              var u = $uEsc, p = $pEsc;
              var tries = 0;
              function setVal(el, val) {
                if (!el) return;
                el.focus();
                var proto = window.HTMLInputElement.prototype;
                var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                if (desc && desc.set) desc.set.call(el, val);
                else el.value = val;
                el.dispatchEvent(new Event('input', { bubbles: true }));
                el.dispatchEvent(new Event('change', { bubbles: true }));
                el.dispatchEvent(new Event('blur', { bubbles: true }));
              }
              function attempt() {
                tries++;
                try {
                  var inputs = Array.from(document.querySelectorAll('input'));
                  var passEl = inputs.find(function(i){ return i.type === 'password' && i.offsetParent !== null && !i.disabled; })
                            || inputs.find(function(i){ return i.type === 'password' && !i.disabled; });
                  var userEl = inputs.find(function(i){
                    var t = (i.type || 'text').toLowerCase();
                    return (t === 'text' || t === 'email' || t === 'number' || t === 'tel') && i.offsetParent !== null && !i.readOnly && !i.disabled;
                  }) || inputs.find(function(i){
                    var t = (i.type || 'text').toLowerCase();
                    return (t === 'text' || t === 'email' || t === 'number') && !i.readOnly && !i.disabled;
                  });
                  if (userEl && passEl) {
                    setVal(userEl, u);
                    setVal(passEl, p);
                    setTimeout(function() {
                      var form = passEl.form || userEl.form;
                      var scope = form || document;
                      var loginRegex = /(giri[şs]|oturum|login|sign\s*in|devam|onayla|kat[ıi]l|g[öo]nder)/i;
                      var allBtns = Array.from(scope.querySelectorAll('button, input[type="submit"], input[type="button"], a[role="button"], a.btn, [role="button"]'))
                        .filter(function(el) { return !el.disabled && el.offsetParent !== null; });
                      var btn = allBtns.find(function(el) {
                          var txt = ((el.innerText || el.value || el.getAttribute('aria-label') || '') + '').trim();
                          return loginRegex.test(txt);
                        })
                        || scope.querySelector('button[type="submit"]:not([disabled]), input[type="submit"]:not([disabled])')
                        || document.querySelector('button[type="submit"]:not([disabled]), input[type="submit"]:not([disabled]), #loginbtn, button[name="login"], .login-btn');
                      if (btn) {
                        btn.focus();
                        btn.click();
                      } else if (form && typeof form.requestSubmit === 'function') {
                        form.requestSubmit();
                      } else if (form) {
                        form.submit();
                      } else {
                        passEl.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                        passEl.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                      }
                    }, 450);
                    return;
                  }
                } catch(e) {}
                if (tries < 20) setTimeout(attempt, 300);
                else window.__cqrAutoRunning = false;
              }
              attempt();
            })();
        """.trimIndent()
        view?.evaluateJavascript(js, null)
    }

    // =========================================================================
    // NATIVE HD CAMERA OVERLAY (Yüksek Çözünürlük + Flaş + Zoom + Galeri)
    // =========================================================================
    @Suppress("DEPRECATION")
    private fun openNativeCameraOverlay() {
        mainHandler.post {
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_PERMISSIONS)
                Toast.makeText(this, "Kamera izni gerekli, izin verip tekrar dene.", Toast.LENGTH_SHORT).show()
                return@post
            }
            if (isCameraActive) return@post
            isCameraActive = true
            flashOn = false
            currentZoomIdx = 0

            val overlay = FrameLayout(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                setBackgroundColor(Color.BLACK)
            }

            val surfaceView = SurfaceView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }

            // Odak çerçevesi
            val reticle = View(this).apply {
                layoutParams = FrameLayout.LayoutParams(dp(250), dp(250), Gravity.CENTER)
                background = GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(2), Color.parseColor("#10b981"))
                    cornerRadius = dp(20).toFloat()
                }
            }

            // Üst Bar: Kapat + Flaş
            val topBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP
                ).apply { topMargin = dp(28); leftMargin = dp(16); rightMargin = dp(16) }
            }

            val closeCamBtn = makeCamPill("✕ Kapat") { closeNativeCameraOverlay() }
            val spacer = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
            val flashBtn = makeCamPill("⚡ Flaş") {
                try {
                    val params = camera?.parameters ?: return@makeCamPill
                    val modes = params.supportedFlashModes ?: return@makeCamPill
                    flashOn = !flashOn
                    params.flashMode = if (flashOn && modes.contains(Camera.Parameters.FLASH_MODE_TORCH))
                        Camera.Parameters.FLASH_MODE_TORCH else Camera.Parameters.FLASH_MODE_OFF
                    camera?.parameters = params
                } catch (_: Exception) {}
            }
            topBar.addView(closeCamBtn)
            topBar.addView(spacer)
            topBar.addView(flashBtn)

            // Alt Bar: Zoom (1x, 2x, 3x, 5x) + Galeri
            val bottomCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                ).apply { bottomMargin = dp(28) }
            }

            val zoomRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            listOf(1.0f to "1x", 2.0f to "2x", 3.0f to "3x", 5.0f to "5x").forEach { (factor, label) ->
                val b = makeCamPill(label) { applyNativeZoom(factor) }
                (b.layoutParams as? LinearLayout.LayoutParams)?.setMargins(dp(5), 0, dp(5), dp(12))
                zoomRow.addView(b)
            }

            val galleryBtn = makeCamPill("🖼 Galeriden Seç") {
                closeNativeCameraOverlay()
                mainWebView.evaluateJavascript("window.triggerGalleryFromNative && window.triggerGalleryFromNative();", null)
            }

            bottomCol.addView(zoomRow)
            bottomCol.addView(galleryBtn)

            surfaceView.setOnClickListener {
                try { camera?.autoFocus(null) } catch (_: Exception) {}
            }

            surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    try {
                        val cam = Camera.open()
                        camera = cam
                        cam.setDisplayOrientation(90)
                        val params = cam.parameters

                        // En iyi yüksek çözünürlüklü önizleme boyutunu seç (1080p öncelikli)
                        val bestSize = params.supportedPreviewSizes
                            ?.filter { it.width <= 1920 && it.height <= 1080 }
                            ?.maxByOrNull { it.width * it.height }
                            ?: params.supportedPreviewSizes?.maxByOrNull { it.width * it.height }
                        if (bestSize != null) {
                            params.setPreviewSize(bestSize.width, bestSize.height)
                        }

                        val focusModes = params.supportedFocusModes
                        if (focusModes != null) {
                            when {
                                focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE) ->
                                    params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
                                focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO) ->
                                    params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO
                                focusModes.contains(Camera.Parameters.FOCUS_MODE_AUTO) ->
                                    params.focusMode = Camera.Parameters.FOCUS_MODE_AUTO
                            }
                        }
                        cam.parameters = params
                        cam.setPreviewDisplay(holder)
                        cam.setPreviewCallback { data, c ->
                            val now = System.currentTimeMillis()
                            if (now - lastFrameSentMs < 180L || data == null) return@setPreviewCallback
                            lastFrameSentMs = now
                            val sz = try { c.parameters.previewSize } catch (_: Exception) { null } ?: return@setPreviewCallback
                            ioExecutor.execute {
                                try {
                                    val yuv = YuvImage(data, ImageFormat.NV21, sz.width, sz.height, null)
                                    val out = ByteArrayOutputStream()
                                    yuv.compressToJpeg(Rect(0, 0, sz.width, sz.height), 82, out)
                                    val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                                    mainHandler.post {
                                        if (isCameraActive) {
                                            mainWebView.evaluateJavascript("window.onNativeCameraFrame && window.onNativeCameraFrame('$b64');", null)
                                        }
                                    }
                                } catch (_: Exception) {}
                            }
                        }
                        cam.startPreview()
                    } catch (e: Exception) {
                        closeNativeCameraOverlay()
                        Toast.makeText(this@MainActivity, "Kamera başlatılamadı.", Toast.LENGTH_SHORT).show()
                    }
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                override fun surfaceDestroyed(holder: SurfaceHolder) { releaseNativeCamera() }
            })

            overlay.addView(surfaceView)
            overlay.addView(reticle)
            overlay.addView(topBar)
            overlay.addView(bottomCol)

            cameraOverlay = overlay
            rootLayout.addView(overlay)
        }
    }

    @Suppress("DEPRECATION")
    private fun applyNativeZoom(factor: Float) {
        try {
            val cam = camera ?: return
            val params = cam.parameters
            if (!params.isZoomSupported) return
            val ratios = params.zoomRatios ?: return
            val target = (factor * 100).toInt()
            var bestIdx = 0
            var bestDiff = Int.MAX_VALUE
            for (i in ratios.indices) {
                val d = abs(ratios[i] - target)
                if (d < bestDiff) { bestDiff = d; bestIdx = i }
            }
            currentZoomIdx = bestIdx.coerceIn(0, params.maxZoom)
            params.zoom = currentZoomIdx
            cam.parameters = params
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun releaseNativeCamera() {
        try {
            camera?.setPreviewCallback(null)
            camera?.stopPreview()
            camera?.release()
        } catch (_: Exception) {}
        camera = null
    }

    private fun closeNativeCameraOverlay() {
        mainHandler.post {
            isCameraActive = false
            releaseNativeCamera()
            cameraOverlay?.let { rootLayout.removeView(it) }
            cameraOverlay = null
        }
    }

    private fun makeCamPill(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 13f
            isAllCaps = false
            setPadding(dp(14), dp(8), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC18181d"))
                setStroke(dp(1), Color.parseColor("#33ffffff"))
                cornerRadius = dp(20).toFloat()
            }
            setOnClickListener { onClick() }
        }
    }

    // =========================================================================
    // AUDIO & VIBRATION HELPERS
    // =========================================================================
    private fun doVibrate(pattern: LongArray) {
        try {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(pattern, -1)
            }
        } catch (_: Exception) {}
    }

    private fun playNativeAlert(volumePct: Int, vibeEnabled: Boolean) {
        if (vibeEnabled) {
            doVibrate(longArrayOf(0, 150, 70, 200))
        }
        if (volumePct <= 0) return
        ioExecutor.execute {
            try {
                val vol = volumePct.coerceIn(1, 100)
                val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, vol)
                tg.startTone(ToneGenerator.TONE_PROP_ACK, 260)
                Thread.sleep(320)
                tg.release()
            } catch (_: Exception) {}
        }
    }

    // =========================================================================
    // JAVASCRIPT BRIDGE (v8 Native POST + Vibe + Camera + AutoLogin)
    // =========================================================================
    inner class AndroidBridge {

        @JavascriptInterface
        fun postToNtfy(channel: String, jsonBody: String, callbackId: String) {
            ioExecutor.execute {
                var ok = false
                var code = 0
                var detail = ""
                try {
                    val conn = (URL("https://ntfy.sh/$channel").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 5000
                        readTimeout = 5000
                        doOutput = true
                        setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                    }
                    conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
                    code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    detail = stream?.bufferedReader()?.use { it.readText() } ?: ""
                    ok = code in 200..299
                    conn.disconnect()
                } catch (e: Exception) {
                    ok = false
                    detail = e.message ?: "Native ağ hatası"
                }
                val safeDetail = JSONObject.quote(detail.take(300))
                val safeCb = JSONObject.quote(callbackId)
                mainHandler.post {
                    mainWebView.evaluateJavascript(
                        "window.onNativePostResult && window.onNativePostResult($safeCb, $ok, $code, $safeDetail);",
                        null
                    )
                }
            }
        }

        @JavascriptInterface
        fun vibrateShort() {
            doVibrate(longArrayOf(0, 120))
        }

        @JavascriptInterface
        fun openNativeCamera() {
            openNativeCameraOverlay()
        }

        @JavascriptInterface
        fun closeNativeCamera() {
            closeNativeCameraOverlay()
        }

        @JavascriptInterface
        fun autoLogin(url: String, userId: String, password: String) {
            openLoginOverlay(url, userId, password)
        }

        @JavascriptInterface
        fun getDeviceInfo(): String {
            return "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        }

        @JavascriptInterface
        fun setAudioConfig(volumePct: Int, vibeEnabled: Boolean) {
            getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE).edit()
                .putInt("volumePct", volumePct)
                .putBoolean("vibeEnabled", vibeEnabled)
                .apply()
        }

        @JavascriptInterface
        fun playAlertTone(volumePct: Int, vibeEnabled: Boolean) {
            playNativeAlert(volumePct, vibeEnabled)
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
            getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE).edit()
                .putString("room", room)
                .putString("userId", userId)
                .putString("password", password)
                .putBoolean("autoOpen", autoOpen)
                .putString("deviceId", deviceId)
                .putBoolean("mode247", mode247)
                .putBoolean("isApproved", isApproved)
                .apply()

            val restartIntent = Intent(this@MainActivity, QrListenerService::class.java).apply {
                action = QrListenerService.ACTION_RECONNECT
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(restartIntent)
                } else {
                    startService(restartIntent)
                }
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun openBackgroundSettings() {
            mainHandler.post {
                try {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                } catch (_: Exception) {}
            }
        }
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQ_PERMISSIONS)
        }
    }

    private fun ensureListenerServiceRunning() {
        val intent = Intent(this, QrListenerService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Exception) {}
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_FILE_CHOOSER) {
            val res = if (resultCode == Activity.RESULT_OK && data?.data != null) arrayOf(data.data!!) else null
            filePathCallback?.onReceiveValue(res)
            filePathCallback = null
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            isCameraActive -> closeNativeCameraOverlay()
            loginOverlay.visibility == View.VISIBLE -> {
                if (loginWebView.canGoBack()) loginWebView.goBack() else closeLoginOverlay()
            }
            else -> super.onBackPressed()
        }
    }

    override fun onPause() {
        if (isCameraActive) closeNativeCameraOverlay()
        super.onPause()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}

// =========================================================================
// ARKA PLAN NÖBET SERVİSİ (Honor & Uyku Modu İyileştirmeli)
// =========================================================================
class QrListenerService : Service() {

    companion object {
        const val ACTION_RECONNECT = "com.ekip.canliqr.ACTION_RECONNECT"
        private const val CH_GUARD = "canliqr_guard_v8"
        private const val CH_ALERT = "canliqr_alert_v9"
    }

    @Volatile
    private var running = false
    private var workerThread: Thread? = null
    private val seenIds = LinkedHashSet<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        startForeground(101, buildGuardNotification())
        startListeningLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_RECONNECT) {
            workerThread?.interrupt()
            startListeningLoop()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        workerThread?.interrupt()
        super.onDestroy()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val guard = NotificationChannel(CH_GUARD, "Canlı QR Nöbeti", NotificationManager.IMPORTANCE_LOW)
            val alert = NotificationChannel(CH_ALERT, "Canlı QR Bildirimleri", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(guard)
            nm.createNotificationChannel(alert)
        }
    }

    private fun buildGuardNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CH_GUARD)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setContentTitle("Canlı QR Nöbette")
            .setContentText("Ekip yoklama QR kodları canlı dinleniyor")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    private fun startListeningLoop() {
        running = true
        workerThread = Thread {
            while (running && !Thread.currentThread().isInterrupted) {
                try {
                    val prefs = getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE)
                    val mode247 = prefs.getBoolean("mode247", false)
                    if (!mode247 && !isWithinWeekdayWindow()) {
                        Thread.sleep(60_000L)
                        continue
                    }

                    val room = prefs.getString("room", MainActivity.DEFAULT_ROOM) ?: MainActivity.DEFAULT_ROOM
                    val conn = (URL("https://ntfy.sh/$room/json?since=50s").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 65_000
                    }
                    BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
                        var line: String? = null
                        while (running && reader.readLine().also { line = it } != null) {
                            line?.let { if (it.isNotBlank()) handleStreamLine(it) }
                        }
                    }
                    conn.disconnect()
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {
                    try { Thread.sleep(4_000L) } catch (_: InterruptedException) { break }
                }
            }
        }.apply { start() }
    }

    private fun isWithinWeekdayWindow(): Boolean {
        val cal = Calendar.getInstance()
        val day = cal.get(Calendar.DAY_OF_WEEK)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        return day in Calendar.MONDAY..Calendar.FRIDAY && hour in 8..19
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
                if (it.hasNext()) { it.next(); it.remove() }
            }

            val msgTimeSec = wrapper.optLong("time", 0L)
            if (msgTimeSec > 0L && System.currentTimeMillis() - (msgTimeSec * 1000L) > 50_000L) return

            val payload = JSONObject(wrapper.optString("message", "{}"))
            val type = payload.optString("type", "")
            if (type == "qr_checkin" || type == "ping_test") return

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

            if (myDevId.isNotEmpty() && senderDevId == myDevId) return

            val targetUrl = normalizeLink(rawUrl) ?: return
            // v8: Şifre boş olsa bile (Honor vb.) bildirim ve ekran uyandırma mutlaka tetiklenir
            wakeAndNotify(targetUrl, sender, userId, password, autoOpen)
        } catch (_: Exception) {}
    }

    private fun normalizeLink(text: String): String? {
        val t = text.trim()
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) return t
        if (t.contains(".") && !t.contains(" ")) return "https://$t"
        return null
    }

    private fun playServiceAlert(volumePct: Int, vibeEnabled: Boolean) {
        if (vibeEnabled) {
            try {
                val pattern = longArrayOf(0, 180, 80, 220)
                val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vib.vibrate(VibrationEffect.createWaveform(pattern, -1))
                } else {
                    @Suppress("DEPRECATION")
                    vib.vibrate(pattern, -1)
                }
            } catch (_: Exception) {}
        }
        if (volumePct <= 0) return
        Thread {
            try {
                val vol = volumePct.coerceIn(1, 100)
                val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, vol)
                tg.startTone(ToneGenerator.TONE_PROP_ACK, 260)
                Thread.sleep(320)
                tg.release()
            } catch (_: Exception) {}
        }.start()
    }

    private fun wakeAndNotify(targetUrl: String, sender: String, userId: String, password: String, autoOpen: Boolean) {
        val prefs = getSharedPreferences("CanliQRPrefs", Context.MODE_PRIVATE)
        val volPct = prefs.getInt("volumePct", 25)
        val vibeOn = prefs.getBoolean("vibeEnabled", true)
        playServiceAlert(volPct, vibeOn)

        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "CanliQR:WakeAlert"
            )
            wl.acquire(8_000L)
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

        val pi = PendingIntent.getActivity(
            this,
            (System.currentTimeMillis() % 10000).toInt(),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CH_ALERT)
        else @Suppress("DEPRECATION") Notification.Builder(this)

        @Suppress("DEPRECATION")
        val notif = b.setContentTitle("Yoklama QR Geldi ($sender)")
            .setContentText("Otomatik yoklama açılıyor...")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setCategory(Notification.CATEGORY_ALARM)
            .setPriority(Notification.PRIORITY_MAX)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .setAutoCancel(true)
            .build()

        val nm = getSystemService(NotificationManager::class.java)
        val notifId = 2000 + ((System.currentTimeMillis() / 1000L) % 10000L).toInt()
        nm.cancelAll()
        nm.notify(notifId, notif)

        if (autoOpen) {
            try { pi.send() } catch (_: Exception) {}
            try { startActivity(launchIntent) } catch (_: Exception) {}
        }
    }
}
