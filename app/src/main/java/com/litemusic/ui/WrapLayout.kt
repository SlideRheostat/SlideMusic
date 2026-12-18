package com.litemusic.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup

/**
 * 简易流式布局：子 View 按自身所需的宽度从左到右排列，一行放不下时自动换行。
 *
 * 横屏设置页用它承载「一设置项一卡片」：每张卡片宽度恰好容纳图标、标题和取值
 * （或开关），整行排满后换到下一行；`MATCH_PARENT` 的子 View（账号卡）独占一整行。
 */
class WrapLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewGroup(context, attrs) {

    private val spacing = (8 * resources.displayMetrics.density).toInt()

    override fun generateDefaultLayoutParams(): LayoutParams =
        MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

    override fun generateLayoutParams(attrs: AttributeSet?): LayoutParams =
        MarginLayoutParams(context, attrs)

    override fun generateLayoutParams(p: LayoutParams?): LayoutParams = MarginLayoutParams(p)

    override fun checkLayoutParams(p: LayoutParams?): Boolean = p is MarginLayoutParams

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val available = (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)
        var lineWidth = 0
        var lineHeight = 0
        var totalHeight = 0
        var maxLineWidth = 0

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.GONE) continue
            val lp = child.layoutParams as MarginLayoutParams
            // MATCH_PARENT 的卡片按整行宽度测量，其余卡片按内容自适应（上限为整行宽度）
            val childWidthSpec = if (lp.width == LayoutParams.MATCH_PARENT) {
                MeasureSpec.makeMeasureSpec(
                    (available - lp.leftMargin - lp.rightMargin).coerceAtLeast(0),
                    MeasureSpec.EXACTLY,
                )
            } else {
                MeasureSpec.makeMeasureSpec(
                    (available - lp.leftMargin - lp.rightMargin).coerceAtLeast(0),
                    MeasureSpec.AT_MOST,
                )
            }
            val childHeightSpec = if (lp.height >= 0) {
                MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY)
            } else {
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            }
            child.measure(childWidthSpec, childHeightSpec)

            val childWidth = child.measuredWidth + lp.leftMargin + lp.rightMargin
            val childHeight = child.measuredHeight + lp.topMargin + lp.bottomMargin
            if (lineWidth > 0 && lineWidth + spacing + childWidth > available) {
                totalHeight += lineHeight + spacing
                maxLineWidth = maxOf(maxLineWidth, lineWidth)
                lineWidth = 0
                lineHeight = 0
            }
            lineWidth = if (lineWidth == 0) childWidth else lineWidth + spacing + childWidth
            lineHeight = maxOf(lineHeight, childHeight)
        }
        totalHeight += lineHeight
        maxLineWidth = maxOf(maxLineWidth, lineWidth)

        setMeasuredDimension(
            resolveSize(maxLineWidth + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(totalHeight + paddingTop + paddingBottom, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val available = (r - l - paddingLeft - paddingRight).coerceAtLeast(0)
        var x = paddingLeft
        var y = paddingTop
        var lineHeight = 0

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.GONE) continue
            val lp = child.layoutParams as MarginLayoutParams
            val childWidth = child.measuredWidth + lp.leftMargin + lp.rightMargin
            val childHeight = child.measuredHeight + lp.topMargin + lp.bottomMargin
            if (x > paddingLeft && x + childWidth > paddingLeft + available) {
                x = paddingLeft
                y += lineHeight + spacing
                lineHeight = 0
            }
            val left = x + lp.leftMargin
            val top = y + lp.topMargin
            child.layout(left, top, left + child.measuredWidth, top + child.measuredHeight)
            x += childWidth + spacing
            lineHeight = maxOf(lineHeight, childHeight)
        }
    }
}
