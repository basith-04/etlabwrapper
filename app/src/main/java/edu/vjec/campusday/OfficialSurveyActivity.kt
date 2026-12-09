package edu.vjec.campusday

import android.annotation.SuppressLint
import android.net.http.SslError
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import java.io.ByteArrayInputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class OfficialSurveyActivity : ComponentActivity() {
    private val app get() = application as CampusApp
    private var browser: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent.getStringExtra("survey_link")?.takeIf { surveyUri(it) != null }
        if (link == null || app.updates.state.value.screen != UpdateScreen.ALLOWED ||
            app.repository.state.value.snapshot.session != Session.ACTIVE) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val screen = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ViewCompat.setOnApplyWindowInsetsListener(screen) { view, insets ->
            val inner = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(inner.left, inner.top, inner.right, inner.bottom)
            insets
        }
        screen.addView(Button(this).apply { setText(R.string.feedback_return); setOnClickListener { finish() } })
        val status = TextView(this).apply { setText(R.string.feedback_official) }
        screen.addView(status)
        browser = WebView(this).apply {
            visibility = View.INVISIBLE
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
                mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url.toString()
                    val path = portalUri(url)?.path
                    if (request.isForMainFrame && path != null && loginPath(path)) {
                        finish()
                        return true
                    }
                    return !request.isForMainFrame || surveyUri(url) == null
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url.toString()
                    val allowed = if (request.isForMainFrame) surveyUri(url) != null else portalUri(url) != null
                    if (allowed) return null
                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (surveyUri(url) != null) view.visibility = View.VISIBLE else finish()
                }

                override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                    handler.cancel()
                    status.setText(R.string.login_tls)
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) status.setText(R.string.feedback_network)
                }
            }
        }
        screen.addView(browser, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(screen)
        browser?.loadUrl(link)
        lifecycleScope.launch {
            app.updates.state.first { it.screen == UpdateScreen.REQUIRED }
            screen.visibility = View.INVISIBLE
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing) app.updates.check()
    }

    override fun onDestroy() {
        browser?.run {
            stopLoading()
            clearHistory()
            destroy()
        }
        browser = null
        super.onDestroy()
    }
}
