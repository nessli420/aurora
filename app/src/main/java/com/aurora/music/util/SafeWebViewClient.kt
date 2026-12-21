package com.aurora.music.util

import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient

/** Clears a page away when it crashes or android takes its memory back; nobody handling that ends the whole app. */
open class SafeWebViewClient(private val onGone: (WebView) -> Unit) : WebViewClient() {
    final override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        AppLog.w("WebView", if (detail.didCrash()) "a page crashed" else "android ended a page")
        (view.parent as? ViewGroup)?.removeView(view)
        onGone(view)
        view.destroy()
        return true
    }
}
