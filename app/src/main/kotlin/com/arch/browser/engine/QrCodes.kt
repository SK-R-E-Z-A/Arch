package com.arch.browser.engine

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter

/** Makes and reads QR codes. What a code says is untrusted: check it with [webAddress] or ask the user. */
object QrCodes {

    /** Black on white with its white border, so it also scans on a dark screen. Null if [text] is empty or too long. */
    fun encode(text: String, size: Int): Bitmap? {
        val m = matrix(text, size) ?: return null
        val pixels = IntArray(m.width * m.height) { if (m.get(it % m.width, it / m.width)) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(pixels, m.width, m.height, Bitmap.Config.ARGB_8888)
    }

    /** True is black. Larger than [size] if the code would not fit in it. */
    fun matrix(text: String, size: Int): BitMatrix? {
        if (text.isEmpty()) return null
        // Naming the charset adds a marker that some scanners stumble over; plain ASCII is the same bytes without it.
        val hints = if (text.all { it.code < 128 }) null else mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")
        return try {
            QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        } catch (e: WriterException) {
            null // too long
        }
    }

    /** [luminance] is one brightness byte per pixel, row by row; anything after width * height is ignored. */
    fun decode(luminance: ByteArray, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || luminance.size < width.toLong() * height) return null
        return decode(PlanarYUVLuminanceSource(luminance, width, height, 0, 0, width, height, false))
    }

    fun decode(bitmap: Bitmap): String? {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        // See-through pixels count as white; ZXing would read them as black.
        for (i in pixels.indices) if (Color.alpha(pixels[i]) < 128) pixels[i] = Color.WHITE
        return decode(RGBLuminanceSource(bitmap.width, bitmap.height, pixels))
    }

    private fun decode(source: LuminanceSource): String? = read(source) ?: read(source.invert())

    private fun read(source: LuminanceSource): String? = try {
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.TRY_HARDER to true))
            .text?.takeIf { it.isNotEmpty() }
    } catch (e: Exception) {
        null // "nothing found" is an exception in ZXing, and a damaged code can raise any other
    }

    /**
     * Power of two to shrink a picture by before decoding, so that it takes 16 MB at most.
     * ponytail: a tiny code in a huge photo gets lost; decode in tiles if that matters.
     */
    fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (width.toLong() * height / sample / sample > 4_000_000) sample *= 2
        return sample
    }

    // No user name ("https://bank.com@evil.com") and no backslash, which browsers read as a slash.
    private val WEB = Regex("""(https?)(://(?:[\p{L}\p{N}][^/?#\\@:\[\]]*|\[[0-9a-f:.]+\])(?::\d{1,5})?(?:[/?#].*)?)""", RegexOption.IGNORE_CASE)

    /** [text] trimmed, scheme in lower case, if it is a plain http(s) address; null for anything else. */
    fun webAddress(text: String): String? {
        val address = text.trim()
        // FORMAT: invisible characters that can reverse or hide part of an address.
        if (address.any { it.isWhitespace() || it.isISOControl() || it.category == CharCategory.FORMAT }) return null
        val (scheme, rest) = WEB.matchEntire(address)?.destructured ?: return null
        return scheme.lowercase() + rest
    }
}
