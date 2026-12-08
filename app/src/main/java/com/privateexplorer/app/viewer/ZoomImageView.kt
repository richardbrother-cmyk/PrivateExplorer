package com.privateexplorer.app.viewer

import android.content.Context
import android.graphics.Matrix
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

/** Imagen con zoom por pellizco, arrastre y doble toque. */
class ZoomImageView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : AppCompatImageView(context, attrs) {
    private val m = Matrix()
    private var base = 1f
    private var scale = 1f
    private var tx = 0f
    private var ty = 0f

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoomTo((scale * d.scaleFactor).coerceIn(1f, 8f), d.focusX, d.focusY)
            return true
        }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scale > 1f) { tx -= dx; ty -= dy; apply() }
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoomTo(if (scale > 1.01f) 1f else 3f, e.x, e.y)
            return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean = performClick()
    })

    init { scaleType = ScaleType.MATRIX }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); reset() }
    override fun setImageBitmap(bm: android.graphics.Bitmap?) { super.setImageBitmap(bm); reset() }

    private fun reset() {
        val d = drawable ?: return
        if (width == 0 || height == 0 || d.intrinsicWidth <= 0) return
        base = minOf(width.toFloat() / d.intrinsicWidth, height.toFloat() / d.intrinsicHeight)
        scale = 1f; tx = 0f; ty = 0f
        apply()
    }

    private fun zoomTo(newScale: Float, fx: Float, fy: Float) {
        val d = drawable ?: return
        val cx = (width - d.intrinsicWidth * base * scale) / 2f + tx
        val cy = (height - d.intrinsicHeight * base * scale) / 2f + ty
        val ratio = newScale / scale
        val nx = fx - (fx - cx) * ratio
        val ny = fy - (fy - cy) * ratio
        scale = newScale
        tx = nx - (width - d.intrinsicWidth * base * scale) / 2f
        ty = ny - (height - d.intrinsicHeight * base * scale) / 2f
        apply()
    }

    private fun apply() {
        val d = drawable ?: return
        val w = d.intrinsicWidth * base * scale
        val h = d.intrinsicHeight * base * scale
        val maxX = ((w - width) / 2f).coerceAtLeast(0f)
        val maxY = ((h - height) / 2f).coerceAtLeast(0f)
        tx = tx.coerceIn(-maxX, maxX)
        ty = ty.coerceIn(-maxY, maxY)
        m.reset()
        m.postScale(base * scale, base * scale)
        m.postTranslate((width - w) / 2f + tx, (height - h) / 2f + ty)
        imageMatrix = m
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaler.onTouchEvent(event)
        if (!scaler.isInProgress) gestures.onTouchEvent(event)
        parent?.requestDisallowInterceptTouchEvent(scale > 1f)
        return true
    }
}
