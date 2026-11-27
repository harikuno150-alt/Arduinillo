package com.example.arduinillo

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject

internal class BootstrapConfirmation(private val context: Context) {
    private var active: Dialog? = null

    fun dismiss() = active?.dismiss()

    @SuppressLint("SetJavaScriptEnabled")
    fun show(
        title: String,
        description: String,
        confirmLabel: String,
        confirmed: () -> Unit,
        unavailable: () -> Unit,
    ) {
        if (active != null) return
        val webView = try {
            WebView(context)
        } catch (_: RuntimeException) {
            unavailable()
            return
        }
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()
        val dialog = Dialog(context).apply {
            setContentView(webView)
            setCanceledOnTouchOutside(false)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        val theme = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val content = JSONObject()
            .put("title", title)
            .put("description", description)
            .put("confirm", confirmLabel)
            .put("cancel", context.getString(R.string.cancel))
            .put("theme", if (theme == Configuration.UI_MODE_NIGHT_YES) "dark" else "light")
        var ready = false
        val timeout = Runnable {
            if (active === dialog && !ready) {
                dialog.dismiss()
                unavailable()
            }
        }

        webView.setBackgroundColor(Color.TRANSPARENT)
        webView.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val uri = request.url
                if (uri.scheme == "https" && uri.authority == HOST && uri.path in ASSETS &&
                    uri.query == null && uri.fragment == null) {
                    loader.shouldInterceptRequest(uri)?.let { return it }
                }
                return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(),
                    ByteArray(0).inputStream())
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.isForMainFrame && ready && active === dialog) {
                    when (request.url.toString()) {
                        "$ORIGIN/confirmation-action/confirm" -> {
                            ready = false
                            view.post {
                                if (active === dialog && dialog.isShowing) {
                                    dialog.dismiss()
                                    confirmed()
                                }
                            }
                        }
                        "$ORIGIN/confirmation-action/cancel" -> {
                            ready = false
                            view.post { dialog.dismiss() }
                        }
                    }
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url != PAGE || ready || active !== dialog) return
                // JSON encoding keeps names and UIDs as data. The page renders them with textContent.
                view.evaluateJavascript("showConfirmation(JSON.parse(${JSONObject.quote(content.toString())}))") {
                    if (active !== dialog) return@evaluateJavascript
                    if (it == "true") ready = true else timeout.run()
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) timeout.run()
            }
        }
        dialog.setOnDismissListener {
            if (active === dialog) active = null
            webView.removeCallbacks(timeout)
            webView.stopLoading()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        active = dialog
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dialog.window?.setDimAmount(0f)
        webView.postDelayed(timeout, 6000)
        webView.loadUrl(PAGE)
    }

    private companion object {
        const val HOST = "appassets.androidplatform.net"
        const val ORIGIN = "https://$HOST"
        const val PAGE = "$ORIGIN/assets/confirmation/index.html"
        val ASSETS = setOf("index.html", "bootstrap.min.css", "bootstrap.bundle.min.js",
            "confirmation.css", "confirmation.js").map { "/assets/confirmation/$it" }.toSet()
    }
}
