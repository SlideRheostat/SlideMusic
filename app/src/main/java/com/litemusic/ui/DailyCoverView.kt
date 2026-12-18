package com.litemusic.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.widget.ImageView
import androidx.core.view.animation.PathInterpolatorCompat
import com.google.android.material.imageview.ShapeableImageView

/** 在卡片固定的圆角裁剪范围内，缓慢上下移动每日推荐封面。 */
class DailyCoverView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ShapeableImageView(context, attrs, defStyleAttr) {

    private val coverMatrix = Matrix()
    private var scroll: ValueAnimator? = null

    override fun setImageDrawable(drawable: Drawable?) {
        if (drawable === this.drawable) return
        super.setImageDrawable(drawable)
        restartScroll()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        restartScroll()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restartScroll()
    }

    override fun onDetachedFromWindow() {
        stopScroll()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        restartScroll()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        restartScroll()
    }

    private fun restartScroll() {
        stopScroll()
        val cover = drawable ?: return
        if (width <= 0 || height <= 0 || cover.intrinsicWidth <= 0 || cover.intrinsicHeight <= 0) return
        val scale = maxOf(
            width.toFloat() / cover.intrinsicWidth,
            height.toFloat() / cover.intrinsicHeight,
        )
        val imageHeight = cover.intrinsicHeight * scale
        val centerX = (width - cover.intrinsicWidth * scale) / 2f
        val distance = minOf(imageHeight * 0.5f, imageHeight - height).coerceAtLeast(0f)
        scaleType = ImageView.ScaleType.MATRIX
        positionCover(scale, centerX, 0f)
        if (!isAttachedToWindow || !isShown || windowVisibility != View.VISIBLE || distance == 0f) return
        scroll = ValueAnimator.ofFloat(0f, -distance).apply {
            duration = 38_000L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = PathInterpolatorCompat.create(0.25f, 0.1f, 0.25f, 1f)
            addUpdateListener { positionCover(scale, centerX, it.animatedValue as Float) }
            start()
        }
    }

    private fun stopScroll() {
        scroll?.cancel()
        scroll = null
    }

    private fun positionCover(scale: Float, x: Float, y: Float) {
        coverMatrix.setScale(scale, scale)
        coverMatrix.postTranslate(x, y)
        imageMatrix = coverMatrix
    }
}
