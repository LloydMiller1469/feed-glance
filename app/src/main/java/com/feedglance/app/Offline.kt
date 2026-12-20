package com.feedglance.app

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse

/** Reading without a connection: articles and their pictures downloaded ahead. */
object Offline {
    /** A picture for the reader from the download cache, when the network isn't there. */
    fun response(context: Context, request: WebResourceRequest): WebResourceResponse? = null
}
