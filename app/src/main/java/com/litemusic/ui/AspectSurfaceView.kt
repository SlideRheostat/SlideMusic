package com.litemusic.ui

import android.content.Context
import android.util.AttributeSet
import android.view.SurfaceView

/**
 * 按相机预览的真实宽高比显示的 SurfaceView（居中裁剪铺满父容器）。
 *
 * 相机预览尺寸不一定是屏幕比例（例如 16:9 的 1080p 塞进更"方"的屏幕），
 * 直接 match_parent 会把画面拉长，二维码看起来变成矩形。这里保持比例并裁掉多余部分。
 */
class AspectSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : SurfaceView(context, attrs) {

    /** 期望显示宽高比（宽/高）；<=0 时按父容器铺满 */
    var aspect: Float = 0f
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val pw = MeasureSpec.getSize(widthMeasureSpec)
        val ph = MeasureSpec.getSize(heightMeasureSpec)
        if (aspect <= 0f || pw <= 0 || ph <= 0) {
            setMeasuredDimension(pw, ph)
            return
        }
        // 居中裁剪：保证比例正确的前提下铺满父容器（多出的一边由父容器裁掉）
        if (pw.toFloat() / ph > aspect) {
            // 父容器比画面更"宽"：宽度铺满，高度溢出后上下裁掉
            setMeasuredDimension(pw, (pw / aspect).toInt())
        } else {
            // 父容器更"窄"：高度铺满，宽度溢出后左右裁掉
            setMeasuredDimension((ph * aspect).toInt(), ph)
        }
    }
}
