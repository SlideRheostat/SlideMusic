package com.litemusic.ui

import android.app.Activity
import android.os.Build
import android.view.View
import android.widget.TextView
import com.google.android.material.color.MaterialColors
import com.litemusic.R

internal fun Activity.setupDetailCollapse(titleView: TextView, subtitleView: TextView) {
    val appBar = findViewById<com.google.android.material.appbar.AppBarLayout>(R.id.detail_app_bar)
        ?: return
    // A plain surface drawable avoids AppBarLayout's lifted tonal overlay.
    appBar.setLiftOnScroll(false)
    if (Build.VERSION.SDK_INT >= 21) {
        appBar.stateListAnimator = null
        appBar.elevation = 0f
    }
    appBar.setBackgroundColor(MaterialColors.getColor(appBar, com.google.android.material.R.attr.colorSurface))
    val hero = findViewById<View>(R.id.detail_expanded)
    val cover = findViewById<View>(R.id.detail_cover)
    val actions = findViewById<View>(R.id.detail_actions)
    val back = findViewById<View>(R.id.btn_back)
    val description = findViewById<View>(R.id.detail_description)
    val density = resources.displayMetrics.density
    val compactCover = 36f * density
    cover.pivotX = 0f
    cover.pivotY = 0f
    titleView.pivotX = 0f
    titleView.pivotY = 0f
    var offset = 0

    fun applyOffset() {
        val range = appBar.totalScrollRange
        if (range <= 0 || cover.width == 0 || titleView.width == 0 || actions.width == 0) return
        val fraction = (-offset.toFloat() / range).coerceIn(0f, 1f)
        val barCenter = back.top + back.height / 2f
        val coverLeft = back.right + 4f * density
        val titleLeft = coverLeft + compactCover + 12f * density
        val actionsLeft = hero.width - actions.width - 16f * density
        val titleRoom = (actionsLeft - titleLeft - 12f * density).coerceAtLeast(1f)
        val titleScale = minOf(0.68f, titleRoom / titleView.width)

        fun move(view: View, x: Float, y: Float) {
            view.translationX = (x - view.left) * fraction
            view.translationY = (y - view.top) * fraction
        }

        move(cover, coverLeft, barCenter - compactCover / 2f)
        val coverScale = 1f + (compactCover / cover.width - 1f) * fraction
        cover.scaleX = coverScale
        cover.scaleY = coverScale

        move(titleView, titleLeft, barCenter - titleView.height * titleScale / 2f)
        val scale = 1f + (titleScale - 1f) * fraction
        titleView.scaleX = scale
        titleView.scaleY = scale

        move(actions, actionsLeft, barCenter - actions.height / 2f)
        val informationAlpha = (1f - fraction * 2f).coerceAtLeast(0f)
        subtitleView.alpha = informationAlpha
        description?.alpha = informationAlpha
        subtitleView.translationY = offset * 0.4f
        description?.translationY = offset * 0.4f
        description?.isEnabled = informationAlpha > 0f
    }

    hero.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyOffset() }
    appBar.addOnOffsetChangedListener { _, verticalOffset ->
        offset = verticalOffset
        applyOffset()
    }
}

