package com.ekip.canliqr

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.webkit.*
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import kotlin.math.hypot

class MainActivity : AppCompatActivity() {

    private val WEB_APP_URL = "https://enchanting-cassata-09e9b3.netlify.app"

    private lateinit var mainWebView: WebView
    private lateinit var loginContainer: FrameLayout
    private lateinit var loginWebView: WebView
    private lateinit var closeBtn: DraggableCloseButton

    private var pendingUser = ""
    private var pendingPass = ""
    private var shouldInjectLogin = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 100)
        }

        val density = resources.displayMetrics.density
        val root = FrameLayout(this)

        mainWebView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) {
                    runOnUiThread { request.grant(request.resources) }
                }
            }
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        }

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
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = 24 * density
                setStroke((1 * density).toInt(), Color.parseColor("#475569"))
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
        root.addView(loginContainer)
        setContentView(root)

        mainWebView.loadUrl(WEB_APP_URL)
    }

    private fun closeLoginOverlay() {
        shouldInjectLogin = false
        loginContainer.visibility = View.GONE
        loginWebView.loadUrl("about:blank")
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun autoLogin(url: String, userId: String, password: String) {
            runOnUiThread {
                pendingUser = userId
                pendingPass = password
                shouldInjectLogin = true
                loginContainer.visibility = View.VISIBLE
                loginWebView.loadUrl(url)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (loginContainer.visibility == View.VISIBLE) {
            closeLoginOverlay()
        } else {
            super.onBackPressed()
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
