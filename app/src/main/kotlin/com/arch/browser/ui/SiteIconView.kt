package com.arch.browser.ui

import android.graphics.Bitmap
import com.arch.browser.databinding.SiteIconBinding
import com.arch.browser.util.SiteIcons
import com.arch.browser.util.UrlUtils

/** Show the favicon of [url], or its first letter. A private tab passes its own [icon]; nothing is stored for it. */
fun SiteIconBinding.show(url: String, icon: Bitmap? = null, stored: Boolean = true) {
    val bitmap = icon ?: if (stored) SiteIcons.get(root.context, UrlUtils.host(url)) else null
    favicon.setImageBitmap(bitmap)
    letter.text = if (bitmap != null) "" else UrlUtils.displayLabel(url).take(1).uppercase().ifEmpty { "+" }
}
