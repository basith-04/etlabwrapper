package edu.vjec.campusday

import android.annotation.SuppressLint
import android.content.Intent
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

class SignInActivity : ComponentActivity() {
    private val repository get() = (application as CampusApp).repository
    private val updates get() = (application as CampusApp).updates
    private lateinit var browser: WebView
    private lateinit var status: TextView
    private lateinit var retry: Button
    private var checking = false
    private var established = false
    private var prepared = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (updates.state.value.screen != UpdateScreen.ALLOWED) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val screen = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ViewCompat.setOnApplyWindowInsetsListener(screen) { view, insets ->
            val padding = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(padding.left, padding.top, padding.right, padding.bottom)
            insets
        }
        screen.addView(Button(this).apply { setText(R.string.login_back); setOnClickListener { finish() } })
        status = TextView(this).apply { setText(R.string.login_opening) }
        screen.addView(status)
        retry = Button(this).apply { visibility = View.GONE }
        screen.addView(retry)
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
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    portalUri(request.url.toString()) == null || !request.isForMainFrame

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    if (portalUri(request.url.toString()) != null) return null
                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
                }

                override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                    handler.cancel()
                    status.setText(R.string.login_tls)
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) status.setText(R.string.login_network)
                }

                override fun onPageFinished(view: WebView, url: String) {
                    val path = portalUri(url)?.path ?: return
                    if (loginPath(path)) {
                        retry.visibility = View.GONE
                        status.setText(R.string.login_official)
                        browser.visibility = View.VISIBLE
                    } else verifySession()
                }
            }
        }
        screen.addView(browser, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(screen)
        lifecycleScope.launch {
            updates.state.first { it.screen == UpdateScreen.REQUIRED }
            screen.visibility = View.INVISIBLE
            finish()
        }
        lifecycleScope.launch {
            try {
                repository.beginLogin()
                prepared = true
                browser.loadUrl(loginUrl)
            } catch (failure: kotlinx.coroutines.CancellationException) {
                throw failure
            } catch (_: Exception) {
                status.setText(R.string.login_private_failure)
            }
        }
    }

    private fun verifySession() {
        if (!prepared || checking || isFinishing) return
        checking = true
        retry.visibility = View.GONE
        browser.visibility = View.INVISIBLE
        status.setText(R.string.login_confirming)
        lifecycleScope.launch {
            val verification = repository.finishLogin()
            checking = false
            if (verification == LoginVerification.CONFIRMED) {
                established = true
                setResult(RESULT_OK, Intent())
                finish()
            } else {
                val signInRequired = verification == LoginVerification.SIGN_IN_REQUIRED
                status.setText(if (signInRequired) R.string.login_required else R.string.login_unconfirmed)
                retry.setText(if (signInRequired) R.string.login_open_form else R.string.login_check_again)
                retry.setOnClickListener {
                    if (signInRequired) {
                        retry.visibility = View.GONE
                        status.setText(R.string.login_opening)
                        browser.loadUrl(loginUrl)
                    } else verifySession()
                }
                retry.visibility = View.VISIBLE
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing) updates.check()
    }

    override fun onDestroy() {
        if (::browser.isInitialized) {
            browser.stopLoading()
            browser.clearCache(true)
            browser.clearHistory()
            browser.destroy()
        }
        if (!established && prepared) repository.scope.launch { repository.cancelLogin() }
        super.onDestroy()
    }
}
