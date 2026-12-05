package com.souly.hands.engines.browser

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity

class EmbeddedWebAutomationActivity : AppCompatActivity() {
    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            CookieManager.getInstance().setAcceptCookie(true)
            webViewClient = WebViewClient()
        }
        setContentView(webView)
        webView.loadUrl(intent.getStringExtra("url") ?: "https://soulyp.fr-1.paas.massivegrid.net/hub")
    }

    override fun onDestroy() {
        webView.destroy() // Immediate RAM release for OPPO A5s 3GB budget
        super.onDestroy()
    }
}
