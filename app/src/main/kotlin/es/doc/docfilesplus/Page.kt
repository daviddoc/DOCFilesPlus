package es.doc.docfilesplus

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/** Texto con formato dentro de la app: sin internet ni acceso a los archivos. */
object Page {
    fun html(body: String, kind: String = "") =
        "<!doctype html><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><style>${Look.style(STYLE, Ui.palette.light)}</style><body class=\"$kind\">$body"

    /** [at] es el apartado por el que se abre. Solo se usa con textos que van dentro de la app, nunca con archivos de la persona. */
    @SuppressLint("SetJavaScriptEnabled")
    fun view(context: Context, body: String, kind: String = "", at: Int? = null) = WebView(context).apply {
        setBackgroundColor(Ui.BACKGROUND)
        settings.apply {
            javaScriptEnabled = at != null
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            builtInZoomControls = true
            displayZoomControls = false
            defaultTextEncodingName = "utf-8"
        }
        if (at != null) visibility = View.INVISIBLE
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun onPageFinished(view: WebView, url: String?) {
                if (at != null) view.evaluateJavascript("document.getElementById('a$at')?.scrollIntoView()") { view.visibility = View.VISIBLE }
            }
        }
        loadDataWithBaseURL("file:///android_asset/ayuda/", html(body, kind), "text/html", "utf-8", null)
    }
}
