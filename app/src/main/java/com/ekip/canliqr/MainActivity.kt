package com.ekip.canliqr

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.*
import android.widget.Button
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private val WEB_APP_URL = "https://enchanting-cassata-09e9b3.netlify.app"

    private lateinit var mainWebView: WebView
    private lateinit var loginContainer: FrameLayout
    private lateinit var loginWebView: WebView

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
                            if (attempts > 25) { clearInterval(timer); return; }
                            var passEl = document.querySelector('input[type="password"]');
                            if (!passEl || passEl.dataset.qrFilled) return;
                            passEl.dataset.qrFilled = '1';
                            clearInterval(timer);

                            var u = $qUser;
                            var p = $qPass;
                            function fill(el, val) {
                              if (!el) return;
                              el.focus();
                              var setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value');
                              if (setter && setter.set) setter.set.call(el, val);
                              else el.value = val;
                              el.dispatchEvent(new Event('input', { bubbles: true }));
                              el.dispatchEvent(new Event('change', { bubbles: true }));
                            }
                            var inputs = Array.from(document.querySelectorAll('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"])'));
                            var userEl = inputs.find(function(i) {
                              return /user|id|mail|tc|ogr|no|login|ad|kullanici/i.test((i.name||'') + (i.id||'') + (i.placeholder||''));
                            }) || inputs[0];
                            fill(userEl, u);
                            fill(passEl, p);
                            setTimeout(function() {
                              var btn = document.querySelector('button[type="submit"], input[type="submit"]') ||
                                Array.from(document.querySelectorAll('button, input[type="button"], a')).find(function(b) {
                                  return /giriş|giris|login|oturum|tamam|onay|devam/i.test((b.innerText || b.value || ''));
                                });
                              if (btn) btn.click();
                            }, 200);
                          }, 200);
                        })();
                    """.trimIndent()

                    view?.evaluateJavascript(js, null)
                }
            }
        }

        val closeBtn = Button(this).apply {
            text = "✕ QR Odasına Dön"
            setBackgroundColor(Color.parseColor("#1E293B"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                shouldInjectLogin = false
                loginContainer.visibility = View.GONE
            }
        }
        val btnParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(16, 48, 16, 16)
        }

        loginContainer.addView(loginWebView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        loginContainer.addView(closeBtn, btnParams)

        root.addView(mainWebView)
        root.addView(loginContainer)
        setContentView(root)

        mainWebView.loadUrl(WEB_APP_URL)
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
            shouldInjectLogin = false
            loginContainer.visibility = View.GONE
        } else {
            super.onBackPressed()
        }
    }
}
