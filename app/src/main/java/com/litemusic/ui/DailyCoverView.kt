package com.litemusic.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import androidx.core.view.animation.PathInterpolatorCompat
import com.google.android.material.imageview.ShapeableImageView
import com.litemusic.Prefs

/** 在卡片固定的圆角裁剪范围内，缓慢上下移动每日推荐封面。 */
class DailyCoverView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ShapeableImageView(context, attrs, defStyleAttr) {

    private companion object {
        /** 单程（顶部→底部）时长；往返共 76 秒，与原动画一致。 */
        const val SCROLL_DURATION_MS = 38_000L
    }

    private val coverMatrix = Matrix()
    private var scroll: ValueAnimator? = null
    /** 当前往返时间进度（未套缓动的 raw phase）0..1；由 HomeFragment 保存并回填。 */
    private var progress = 0f
    /** 与原公告对齐的缓动：raw phase → 实际位移比例；保持 raw phase 可无损恢复滚动位置。 */
    private val scrollEase = PathInterpolatorCompat.create(0.25f, 0.1f, 0.25f, 1f)

    /** 实时回调进度，宿主用来跨 ViewHolder/LayoutManager 重建保留滚动位置。 */
    var onProgress: ((Float) -> Unit)? = null
    val scrollProgress: Float get() = progress

    /** 恢复/设置滚动进度（0=顶部，1=底部），后续仍按原速度往返。 */
    fun setScrollProgress(value: Float) {
        progress = value.coerceIn(0f, 1f)
        restartScroll()
    }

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
        val startProgress = progress.coerceIn(0f, 1f)
        // 先按当前进度落位：性能模式/暂不可见时停在当前位置，重新挂载后从该位置继续。
        positionCover(scale, centerX, -distance * scrollEase.getInterpolation(startProgress))
        if (Prefs.performanceMode) return
        if (!isAttachedToWindow || !isShown || windowVisibility != View.VISIBLE || distance <= 0f) return

        var priming = true
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SCROLL_DURATION_MS
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            // 进度值保持线性 raw phase，位移再套 ease；这样 setCurrentPlayTime 恢复的是同一位置。
            interpolator = LinearInterpolator()
            addUpdateListener {
                val p = it.animatedValue as Float
                progress = p
                positionCover(scale, centerX, -distance * scrollEase.getInterpolation(p))
                // start() 会先回调 0；初始定位阶段不向宿主回写，避免把保存的进度误清零。
                if (!priming) onProgress?.invoke(p)
            }
        }
        scroll = anim
        anim.start()
        anim.currentPlayTime = (startProgress * SCROLL_DURATION_MS).toLong()
        priming = false
    }

    /** 从设置页返回后按最新性能模式重新决定是否启动封面慢速滚动 */
    fun syncPerformanceMode() {
        restartScroll()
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
