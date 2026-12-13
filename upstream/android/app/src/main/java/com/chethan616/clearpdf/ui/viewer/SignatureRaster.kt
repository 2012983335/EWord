package com.chethan616.clearpdf.ui.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import java.io.File
import kotlin.math.ceil
import kotlin.math.sqrt

/** Existing cutouts already carry coverage. Opaque PNGs still need paper removal. */
fun hasTransparentInk(bitmap: Bitmap): Boolean {
    if (!bitmap.hasAlpha()) return false
    val row = IntArray(bitmap.width)
    var ink = false
    var clear = false
    for (y in 0 until bitmap.height) {
        bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
        for (pixel in row) {
            if (pixel ushr 24 <= 16) clear = true else ink = true
            if (clear && ink) return true
        }
    }
    return false
}

data class SignatureStyle(val contrast: Float = 1f, val depth: Float = 0f, val opacity: Float = 1f) {
    // Change ink around mid-grey, then blend towards black or white. Sharpening the
    // edges must leave transparent pixels clear and fully covered ink at the chosen opacity.
    internal fun matrix(): FloatArray {
        val weight = 1f - kotlin.math.abs(depth)
        val gain = contrast * weight
        val bias = 127.5f * (1f - contrast) * weight + 255f * maxOf(0f, -depth)
        val edge = maxOf(0f, contrast - 1f) / 2
        return floatArrayOf(
            gain, 0f, 0f, 0f, bias,
            0f, gain, 0f, 0f, bias,
            0f, 0f, gain, 0f, bias,
            0f, 0f, 0f, (1f + edge) * opacity, -255f * edge * opacity,
        )
    }

    fun paint() = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(matrix())
    }
}

/** Bake the preview's transform into transparent pixels so Word and PDF use identical ink. */
object SignatureRaster {
    fun draw(canvas: Canvas, source: Bitmap, transform: SignatureTransform, paint: Paint) {
        val rect = transform.rect
        canvas.save()
        canvas.rotate(transform.rotation, rect.center.x, rect.center.y)
        canvas.drawBitmap(source, null, RectF(rect.left, rect.top, rect.right, rect.bottom), paint)
        canvas.restore()
    }

    fun render(source: Bitmap, width: Float, height: Float, rotation: Float, style: SignatureStyle = SignatureStyle()): Bitmap {
        require(width > 0 && height > 0 && width.isFinite() && height.isFinite() && rotation.isFinite())
        val bounds = SignatureTransform(androidx.compose.ui.geometry.Rect(0f, 0f, width, height), rotation).bounds
        val scale = minOf(4f, 4096f / bounds.width, 4096f / bounds.height, sqrt(8_000_000f / (bounds.width * bounds.height)))
        val output = Bitmap.createBitmap(ceil(bounds.width * scale).toInt().coerceAtLeast(1), ceil(bounds.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.translate(output.width / 2f, output.height / 2f)
        canvas.scale(scale, scale)
        draw(canvas, source, SignatureTransform(androidx.compose.ui.geometry.Rect(-width / 2, -height / 2, width / 2, height / 2), rotation), style.paint())
        return output
    }

    fun write(source: File, transform: SignatureTransform, target: File, style: SignatureStyle = SignatureStyle()) {
        val input = decodeSignature(source, 2048) ?: error("无法读取签名")
        val output = try { render(input, transform.rect.width, transform.rect.height, transform.rotation, style) } finally { input.recycle() }
        try {
            target.outputStream().use { stream -> check(output.compress(Bitmap.CompressFormat.PNG, 100, stream)); stream.fd.sync() }
        } finally { output.recycle() }
    }
}
