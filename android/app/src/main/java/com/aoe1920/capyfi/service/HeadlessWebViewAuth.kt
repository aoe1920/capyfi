package com.aoe1920.capyfi.service

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.net.http.SslError
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object HeadlessWebViewAuth {
    private val inProgress = AtomicBoolean(false)
    private const val DEFAULT_TIMEOUT_MS = 14_000L
    private const val POST_SUBMIT_WAIT_MS = 3_000L
    private const val AUTO_SUBMIT_JS =
        "(function(){try{" +
            "var keys=['tiếp tục','đăng nhập','đồng ý','xác nhận','kết nối','truy cập','bắt đầu','continue','login','log in','connect','accept','agree','submit'];" +
            "var btns=document.querySelectorAll('button,input[type=submit],input[type=button],a[role=button],a.btn');" +
            "for(var i=0;i<btns.length;i++){" +
            "var el=btns[i];" +
            "if(el.disabled||el.offsetParent===null){continue;}" +
            "var txt=((el.innerText||el.value||'')+'').trim().toLowerCase();" +
            "var tp=(el.getAttribute('type')||'').toLowerCase();" +
            "if(tp==='submit'){el.click();return 'submit';}" +
            "for(var j=0;j<keys.length;j++){if(txt.indexOf(keys[j])>=0){el.click();return keys[j];}}" +
            "}" +
            "var forms=document.querySelectorAll('form');" +
            "for(var k=0;k<forms.length;k++){" +
            "var f=forms[k];" +
            "if(!f.querySelector('input[type=password]')){f.submit();return 'form';}" +
            "}" +
            "return '';" +
            "}catch(e){return '';}})();"

    data class WebViewAuthResult(
        val attempted: Boolean,
        val submitted: Boolean,
        val detail: String
    )

    fun tryAuthenticate(
        context: Context,
        targetUrl: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): WebViewAuthResult {
        if (targetUrl.isBlank() || (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://"))) {
            return WebViewAuthResult(attempted = false, submitted = false, detail = "Invalid portal URL")
        }
        if (!inProgress.compareAndSet(false, true)) {
            return WebViewAuthResult(attempted = false, submitted = false, detail = "WebView busy")
        }

        val mainHandler = Handler(Looper.getMainLooper())
        val doneLatch = CountDownLatch(1)
        val finishedFlag = AtomicBoolean(false)
        val submittedFlag = AtomicBoolean(false)
        var detail = "WebView timeout"
        var webView: WebView? = null

        val finish: (Boolean, String) -> Unit = { submitted, msg ->
            if (finishedFlag.compareAndSet(false, true)) {
                if (submitted) submittedFlag.set(true)
                detail = msg
                doneLatch.countDown()
            }
        }

        val appContext = context.applicationContext
        mainHandler.post {
            try {
                val wv = createConfiguredWebView(appContext)
                webView = wv
                val submitInjected = AtomicBoolean(false)

                val runAutoSubmit: (Int) -> Unit = { attempt ->
                    if (!finishedFlag.get()) {
                        wv.evaluateJavascript(AUTO_SUBMIT_JS) { value ->
                            val cleaned = value?.trim('"').orEmpty()
                            if (cleaned.isNotEmpty() && cleaned != "null") {
                                submittedFlag.set(true)
                                mainHandler.postDelayed(
                                    { finish(true, "WebView submitted ($cleaned)") },
                                    POST_SUBMIT_WAIT_MS
                                )
                            } else if (attempt >= 2 && submitInjected.get()) {
                                finish(false, "WebView loaded without submit button")
                            }
                        }
                    }
                }

                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (finishedFlag.get()) return
                        submitInjected.set(true)
                        mainHandler.postDelayed({ runAutoSubmit(0) }, 600L)
                        mainHandler.postDelayed({ runAutoSubmit(1) }, 2200L)
                        mainHandler.postDelayed({ runAutoSubmit(2) }, 4500L)
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        if (request?.isForMainFrame == true) {
                            finish(false, "WebView error: ${error?.description ?: "unknown"}")
                        }
                    }

                    override fun onReceivedSslError(
                        view: WebView?,
                        handler: SslErrorHandler?,
                        error: SslError?
                    ) {
                        handler?.cancel()
                        finish(false, "WebView SSL error")
                    }
                }

                wv.loadUrl(targetUrl)
            } catch (t: Throwable) {
                finish(false, "WebView unavailable: ${t.javaClass.simpleName}")
            }
        }

        try {
            doneLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            detail = "WebView interrupted"
        } finally {
            val destroyLatch = CountDownLatch(1)
            mainHandler.post {
                runCatching {
                    webView?.apply {
                        stopLoading()
                        loadUrl("about:blank")
                        clearHistory()
                        removeAllViews()
                        destroy()
                    }
                }
                webView = null
                destroyLatch.countDown()
            }
            runCatching { destroyLatch.await(2L, TimeUnit.SECONDS) }
            inProgress.set(false)
        }

        return WebViewAuthResult(
            attempted = true,
            submitted = submittedFlag.get(),
            detail = detail
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(context: Context): WebView {
        val wv = WebView(context)
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(wv, true)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = false
            blockNetworkImage = true
            loadsImagesAutomatically = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            allowFileAccess = false
            allowContentAccess = false
            userAgentString = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
        }
        return wv
    }
}
