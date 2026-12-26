package com.litemusic.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.view.animation.PathInterpolatorCompat
import com.google.android.material.button.MaterialButton
import com.litemusic.ImageLoader
import com.litemusic.Prefs
import com.litemusic.R
import java.lang.ref.WeakReference

/**
 * 迷你播放器 → 播放页的「一镜到底」过渡所需的元素位置快照。
 *
 * 所有矩形都是屏幕坐标；播放页与主页面各自把自己的元素位置拍成快照，
 * 由 [PlayerTransition.play] 在两者之间跑同一套幽灵动画（正向放大、反向缩回）。
 *
 * 只有两边都存在的元素（封面、歌名、歌手、上一首/播放/下一首、进度环↔进度条）会做位移插值，
 * 播放页独有的元素由调用方负责淡入；迷你播放条的胶囊背景通过 [card] 淡出/淡入。
 */
data class PlayerTransitionSpec(
    val cover: Rect,
    val title: Rect,
    val artist: Rect,
    /** 三个按钮记录的是图标绘制范围（屏幕坐标）。 */
    val prev: Rect,
    val play: Rect,
    val next: Rect,
    val seek: Rect,
    val titleText: String,
    val artistText: String,
    val coverUrl: String?,
    val titleSize: Float,
    val artistSize: Float,
    val progress: Float,
    val playing: Boolean,
    /** 迷你播放条胶囊的外框（播放页快照里为空矩形） */
    val card: Rect = Rect(),
    /** 歌名/歌手字距，保证幽灵文字与真实文字宽度一致 */
    val titleSpacing: Float = 0f,
    val artistSpacing: Float = 0f,
    /** 进度色与轨道色：环形（迷你）与条形（播放页）两端各自匹配 */
    val progressColor: Int = 0,
    val progressTrackColor: Int = 0,
)

/** 过渡期间需要跨页面操作的元素（隐藏/恢复来源迷你播放条、取它当前的位置） */
object TransitionHandoff {
    private var source: WeakReference<MiniPlayerController>? = null

    fun attachSource(controller: MiniPlayerController) {
        source = WeakReference(controller)
    }

    /** 幽灵首帧出现的同一时刻隐藏来源迷你播放条，避免同屏两份 */
    fun hideSource() {
        source?.get()?.hideForTransition()
    }

    /** 幽灵落位后恢复来源迷你播放条 */
    fun showSource() {
        source?.get()?.showAfterTransition()
    }

    /** 来源迷你播放条此刻的位置（退场倒放用；失效时返回 null） */
    fun captureSourceSpec(): PlayerTransitionSpec? = source?.get()?.captureTransitionSpec()
}

object PlayerTransition {

    private const val EXTRA_PREFIX = "pts_"

    /** 幽灵位移总时长 */
    const val DURATION = 430L

    /** 落位后幽灵再保留的时间（约三帧），等真实控件先画出来再移除 */
    private const val HANDOFF_MS = 48L

    /** 胶囊背景淡出/淡入占用的时间比例（从对应端点开始算） */
    private const val CARD_FADE_FRACTION = 0.45f

    /** M3 emphasized decelerate，与迷你播放条自身的浮入曲线一致 */
    private val EMPHASIZED = PathInterpolatorCompat.create(0.05f, 0.7f, 0.1f, 1f)

    fun write(intent: Intent, spec: PlayerTransitionSpec) {
        intent.putExtra(EXTRA_PREFIX + "cover", spec.cover)
        intent.putExtra(EXTRA_PREFIX + "title", spec.title)
        intent.putExtra(EXTRA_PREFIX + "artist", spec.artist)
        intent.putExtra(EXTRA_PREFIX + "prev", spec.prev)
        intent.putExtra(EXTRA_PREFIX + "play", spec.play)
        intent.putExtra(EXTRA_PREFIX + "next", spec.next)
        intent.putExtra(EXTRA_PREFIX + "seek", spec.seek)
        intent.putExtra(EXTRA_PREFIX + "card", spec.card)
        intent.putExtra(EXTRA_PREFIX + "titleText", spec.titleText)
        intent.putExtra(EXTRA_PREFIX + "artistText", spec.artistText)
        intent.putExtra(EXTRA_PREFIX + "coverUrl", spec.coverUrl)
        intent.putExtra(EXTRA_PREFIX + "titleSize", spec.titleSize)
        intent.putExtra(EXTRA_PREFIX + "artistSize", spec.artistSize)
        intent.putExtra(EXTRA_PREFIX + "titleSpacing", spec.titleSpacing)
        intent.putExtra(EXTRA_PREFIX + "artistSpacing", spec.artistSpacing)
        intent.putExtra(EXTRA_PREFIX + "progress", spec.progress)
        intent.putExtra(EXTRA_PREFIX + "playing", spec.playing)
        intent.putExtra(EXTRA_PREFIX + "progressColor", spec.progressColor)
        intent.putExtra(EXTRA_PREFIX + "progressTrackColor", spec.progressTrackColor)
    }

    fun read(intent: Intent?): PlayerTransitionSpec? {
        intent ?: return null
        @Suppress("DEPRECATION")
        val cover = intent.getParcelableExtra<Rect>(EXTRA_PREFIX + "cover") ?: return null
        @Suppress("DEPRECATION")
        val title = intent.getParcelableExtra<Rect>(EXTRA_PREFIX + "title") ?: return null
        @Suppress("DEPRECATION")
        val artist = intent.getParcelableExtra<Rect>(EXTRA_PREFIX + "artist") ?: return null
        @Suppress("DEPRECATION")
        val prev = intent.getParcelableExtra<Rect>(EXTRA_PREFIX + "prev") ?: return null
        @Suppress("DEPRECATION")
        val play = intent.getParcelableExtra<Rect>(EXTRA_PREFIX + "play") ?: return null
        @Suppress("DEPRECATION")
        val next = intent.getParcelableExtra<Rect>(EXTRA_PREFIX + "next") ?: return null
        @Suppress("DEPRECATION")
        val seek = intent.getParcelableExtra<Rect>(EXTRA_PREFIX + "seek") ?: return null
        @Suppress("DEPRECATION")
        val card = intent.getParcelableExtra<Rect>(EXTRA_PREFIX + "card") ?: Rect()
        return PlayerTransitionSpec(
            cover = cover,
            title = title,
            artist = artist,
            prev = prev,
            play = play,
            next = next,
            seek = seek,
            titleText = intent.getStringExtra(EXTRA_PREFIX + "titleText").orEmpty(),
            artistText = intent.getStringExtra(EXTRA_PREFIX + "artistText").orEmpty(),
            coverUrl = intent.getStringExtra(EXTRA_PREFIX + "coverUrl"),
            titleSize = intent.getFloatExtra(EXTRA_PREFIX + "titleSize", 0f),
            artistSize = intent.getFloatExtra(EXTRA_PREFIX + "artistSize", 0f),
            progress = intent.getFloatExtra(EXTRA_PREFIX + "progress", 0f),
            playing = intent.getBooleanExtra(EXTRA_PREFIX + "playing", false),
            card = card,
            titleSpacing = intent.getFloatExtra(EXTRA_PREFIX + "titleSpacing", 0f),
            artistSpacing = intent.getFloatExtra(EXTRA_PREFIX + "artistSpacing", 0f),
            progressColor = intent.getIntExtra(EXTRA_PREFIX + "progressColor", 0),
            progressTrackColor = intent.getIntExtra(EXTRA_PREFIX + "progressTrackColor", 0),
        )
    }

    /** 元素在屏幕上的可见矩形（被父容器裁剪时取可见部分，避免幽灵视图溢出） */
    fun screenRect(v: View): Rect {
        val visible = Rect()
        if (v.getGlobalVisibleRect(visible) && visible.width() > 0 && visible.height() > 0) {
            // getGlobalVisibleRect 返回根视图坐标，跨窗口交接时统一换算到屏幕坐标。
            val origin = IntArray(2)
            v.rootView.getLocationOnScreen(origin)
            visible.offset(origin[0], origin[1])
            return visible
        }
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }

    /** ImageView 的 drawable 先经过 imageMatrix，再按 padding 偏移。 */
    fun iconRect(button: ImageView): Rect {
        val drawable = button.drawable ?: return screenRect(button)
        val bounds = RectF(drawable.bounds)
        button.imageMatrix.mapRect(bounds)
        bounds.offset(button.paddingLeft.toFloat(), button.paddingTop.toFloat())
        val origin = IntArray(2)
        button.getLocationOnScreen(origin)
        bounds.offset(origin[0].toFloat(), origin[1].toFloat())
        return Rect().also { bounds.round(it) }
    }

    /**
     * TextView 实际绘制文字的矩形。
     *
     * 横屏歌名/歌手的 TextView 被 HorizontalScrollView 的 fillViewport 拉成了整列宽，
     * 但文字仍是居中绘制的；幽灵文字使用 START 对齐，若直接拿 View 的矩形当终点，
     * 文字会贴在列的最左侧，落位后再跳到中间。这里把矩形横向收窄到排版后的文字范围
     * （与可见区域取交集，长歌名仍保持原有的裁剪/省略效果），纵向不变。
     */
    fun textScreenRect(v: TextView): Rect {
        val rect = screenRect(v)
        val layout = v.layout ?: return rect
        if (layout.lineCount <= 0) return rect
        var lineLeft = Float.MAX_VALUE
        var lineRight = -Float.MAX_VALUE
        for (i in 0 until layout.lineCount) {
            lineLeft = minOf(lineLeft, layout.getLineLeft(i))
            lineRight = maxOf(lineRight, layout.getLineRight(i))
        }
        if (lineRight <= lineLeft) return rect
        val origin = IntArray(2)
        v.getLocationOnScreen(origin)
        val textLeft = origin[0] + v.totalPaddingLeft + lineLeft - v.scrollX
        val textRight = origin[0] + v.totalPaddingLeft + lineRight - v.scrollX
        // 向外取整并留 1px 余量，避免幽灵文字因取整后宽度比实际排版少 1px 而被省略号截断。
        rect.left = maxOf(rect.left, kotlin.math.floor(textLeft.toDouble()).toInt())
        rect.right = minOf(rect.right, kotlin.math.ceil(textRight.toDouble()).toInt() + 1)
        if (rect.right <= rect.left) return screenRect(v)
        return rect
    }

    /** MaterialButton 把图标作为 TextView 两侧的 compound drawable 绘制。 */
    fun iconRect(button: MaterialButton): Rect {
        val icon = button.icon ?: return screenRect(button)
        val bounds = Rect(icon.bounds)
        val onLeft = button.compoundDrawables[0] === icon
        val left = if (onLeft) button.paddingLeft else button.width - button.paddingRight - bounds.width()
        val availableHeight = button.height - button.compoundPaddingTop - button.compoundPaddingBottom
        val top = button.compoundPaddingTop + (availableHeight - bounds.height()) / 2
        val origin = IntArray(2)
        button.getLocationOnScreen(origin)
        bounds.offset(origin[0] + left, origin[1] + top)
        return bounds
    }

    /**
     * 在 [parent] 上铺一层幽灵视图，把两边共有的元素从 [from] 的位置位移到 [toProvider] 每帧返回的位置。
     *
     * 目标位置**每帧重新取样**：播放页数据是异步填充的，布局可能在动画期间才最终稳定，
     * 固定一份目标坐标会导致幽灵落点和真实元素对不上。
     *
     * 动画只做位移/缩放（不含透明度），落位那一帧回调 [onLand]（调用方此时把真实页面整页显示出来），
     * 随后同一帧移除幽灵层，因此共享元素不会出现淡入淡出的「跳变」；
     * 播放页独有元素由调用方在 [onLand] 之后自己淡入。
     *
     * @param ringToBar true = 环形进度展开成条形（进入播放页）；false = 条形卷回环形（退回迷你条）
     * @param slideOffsets 横屏从屏幕右侧外滑入（进入）或滑出（退出）的视图及其横向位移距离。
     *        位移与幽灵元素共用本函数里的同一条 [ValueAnimator] 时间轴逐帧写入，
     *        终点严格落在最终布局位置（进入为 translationX = 0），不会在落位帧才被归零。
     */
    fun play(
        parent: ViewGroup,
        from: PlayerTransitionSpec,
        toProvider: () -> PlayerTransitionSpec?,
        ringToBar: Boolean,
        onLand: () -> Unit,
        onEnd: () -> Unit,
        slideOffsets: Map<View, Float> = emptyMap(),
    ) {
        fun slideProgress(f: Float): Float = if (ringToBar) 1f - f else f
        fun applySlide(f: Float) {
            for ((view, distance) in slideOffsets) {
                view.translationX = distance * slideProgress(f)
            }
        }
        if (Prefs.performanceMode) {
            // 性能模式不创建幽灵层、不做位移/缩放/进度形变，直接落位并结束。
            applySlide(1f)
            onLand()
            onEnd()
            return
        }
        val initial = toProvider()
        if (parent.width <= 0 || parent.height <= 0 || initial == null) {
            applySlide(1f)
            onLand()
            onEnd()
            return
        }
        val ctx = parent.context
        val density = ctx.resources.displayMetrics.density
        val origin = IntArray(2)
        parent.getLocationOnScreen(origin)
        fun local(r: Rect) = Rect(
            r.left - origin[0], r.top - origin[1],
            r.right - origin[0], r.bottom - origin[1],
        )
        var target: PlayerTransitionSpec = initial

        val overlay = FrameLayout(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            isClickable = true
            isFocusable = false
        }
        parent.addView(overlay)

        // ---- 迷你播放条胶囊背景：入场时原地淡出，退场时在落位前淡入 ----
        val hasSourceCard = !from.card.isEmpty()
        val hasTargetCard = !initial.card.isEmpty
        val cardGhost = View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16f * density
                setColor(resolveColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerHigh))
            }
            alpha = if (hasSourceCard) 1f else 0f
        }
        if (hasSourceCard || hasTargetCard) {
            val cardRect = local(if (hasSourceCard) from.card else initial.card)
            overlay.addView(
                cardGhost,
                FrameLayout.LayoutParams(
                    cardRect.width().coerceAtLeast(1),
                    cardRect.height().coerceAtLeast(1),
                ).apply {
                    leftMargin = cardRect.left
                    topMargin = cardRect.top
                },
            )
        }

        // ---- 共享元素幽灵：外观与真实控件两端各自对齐 ----
        val coverGhost = CoverGhostView(ctx).apply {
            radiusPx = (if (ringToBar) 8f else 12f) * density
        }
        // 只使用与播放页一致的 600px 清晰封面；拿不到时等待回调，绝不拿迷你条旧缩略图放大。
        val coverBitmap = ImageLoader.cached(from.coverUrl, 600)
        coverGhost.setBitmap(coverBitmap)
        if (coverBitmap == null && !from.coverUrl.isNullOrEmpty()) {
            ImageLoader.bitmap(from.coverUrl, 600) { coverGhost.setBitmap(it) }
        }
        val titleGhost = buildText(
            ctx, from.titleText,
            com.google.android.material.R.attr.colorOnSurface, from.titleSize, from.titleSpacing,
        )
        val artistGhost = buildText(
            ctx, from.artistText,
            com.google.android.material.R.attr.colorOnSurfaceVariant, from.artistSize, from.artistSpacing,
        )
        val prevGhost = buildIcon(ctx, R.drawable.ic_prev)
        val playGhost = buildIcon(ctx, if (from.playing) R.drawable.ic_pause else R.drawable.ic_play)
        val nextGhost = buildIcon(ctx, R.drawable.ic_next)

        val ringSpec = if (ringToBar) from else initial
        val barSpec = if (ringToBar) initial else from
        val morph = MorphProgressView(ctx).apply {
            progress = from.progress
            ringColor = pickColor(ringSpec.progressColor, ThemeAccent.primary(ctx))
            ringTrackColor = pickColor(
                ringSpec.progressTrackColor,
                resolveColor(ctx, com.google.android.material.R.attr.colorSecondaryContainer),
            )
            barColor = pickColor(barSpec.progressColor, ThemeAccent.primary(ctx))
            barTrackColor = pickColor(
                barSpec.progressTrackColor,
                resolveColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerHighest),
            )
        }

        // 环形进度条在展开/卷回的过程中需要保持足够的高度（圆环直径），
        // 否则视图落到 4dp 高的进度条上时圆环会被压扁甚至被裁掉。
        val seekBoxHeight = maxOf(from.seek.height(), initial.seek.height())
        fun shapeRect(r: Rect): Rect =
            if (seekBoxHeight <= 0 || r.height() >= seekBoxHeight) r
            else Rect(
                r.left, r.centerY() - seekBoxHeight / 2,
                r.right, r.centerY() + seekBoxHeight / 2,
            )
        // 播放页进度条的真实颜色/进度可能还在渐变（封面取色是异步的），逐帧跟随
        var liveBarColor = pickColor(initial.progressColor, ThemeAccent.primary(ctx))
        var liveBarTrackColor = pickColor(
            initial.progressTrackColor,
            resolveColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerHighest),
        )

        // 目标矩形每帧从 target 里取（target 会被重新取样）；环形进度条压在其他幽灵之下，
        // 与迷你播放条里「进度环在播放键下面」的层级保持一致。
        val ghosts = listOf(
            Ghost(coverGhost, from.cover) { it.cover },
            Ghost(titleGhost, from.title) { it.title },
            Ghost(artistGhost, from.artist) { it.artist },
            Ghost(morph, shapeRect(from.seek)) { shapeRect(it.seek) },
            Ghost(prevGhost, from.prev) { it.prev },
            Ghost(playGhost, from.play) { it.play },
            Ghost(nextGhost, from.next) { it.next },
        )
        for (g in ghosts) {
            val s = local(g.start)
            overlay.addView(
                g.view,
                FrameLayout.LayoutParams(
                    s.width().coerceAtLeast(1),
                    s.height().coerceAtLeast(1),
                ).apply {
                    leftMargin = s.left
                    topMargin = s.top
                },
            )
        }

        val animator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = DURATION
            interpolator = EMPHASIZED
            addUpdateListener { va ->
                // 播放页/主页面的布局可能在动画期间才最终稳定，逐帧重新取样目标位置，
                // 保证最后一帧幽灵与真实元素完全重合，不会出现"落位后再跳一下"。
                toProvider()?.let { target = it }
                val t = target
                val f = va.animatedValue as Float
                // 歌词列/侧边栏的横向滑动与幽灵元素同一条时间轴、同一个进度，
                // 终点即最终居中的布局位置，不会出现幽灵已落位而歌词仍偏在右侧再瞬移的情况。
                applySlide(f)
                for (g in ghosts) {
                    val s = local(g.start)
                    val e = local(g.end(t))
                    val l = lerp(s.left, e.left, f)
                    val top = lerp(s.top, e.top, f)
                    val r = lerp(s.right, e.right, f)
                    val b = lerp(s.bottom, e.bottom, f)
                    val lp = g.view.layoutParams as FrameLayout.LayoutParams
                    lp.width = (r - l).toInt().coerceAtLeast(1)
                    lp.height = (b - top).toInt().coerceAtLeast(1)
                    lp.leftMargin = l.toInt()
                    lp.topMargin = top.toInt()
                    g.view.layoutParams = lp
                }
                // 文字字号与字距跟着矩形一起长大/缩小（只改字号，不改变透明度）
                val titleSize = lerp(from.titleSize, t.titleSize, f)
                if (titleSize > 0f) titleGhost.setTextSize(TypedValue.COMPLEX_UNIT_PX, titleSize)
                titleGhost.letterSpacing = lerp(from.titleSpacing, t.titleSpacing, f)
                val artistSize = lerp(from.artistSize, t.artistSize, f)
                if (artistSize > 0f) artistGhost.setTextSize(TypedValue.COMPLEX_UNIT_PX, artistSize)
                artistGhost.letterSpacing = lerp(from.artistSpacing, t.artistSpacing, f)
                // 封面圆角：迷你 8dp ↔ 播放页 12dp
                coverGhost.radiusPx = if (ringToBar) {
                    lerp(8f * density, 12f * density, f)
                } else {
                    lerp(12f * density, 8f * density, f)
                }
                // 胶囊背景：入场前 45% 淡出，退场后 45% 淡入
                if (hasSourceCard) {
                    cardGhost.alpha = (1f - f / CARD_FADE_FRACTION).coerceIn(0f, 1f)
                } else if (hasTargetCard) {
                    cardGhost.alpha = ((f - (1f - CARD_FADE_FRACTION)) / CARD_FADE_FRACTION).coerceIn(0f, 1f)
                }
                // 环形 → 条形：与位移动画同一条时间轴（同时开始、同时结束）
                morph.morph = if (ringToBar) f else 1f - f
                // 进度与颜色逐帧跟随真实进度条（封面取色/播放进度都是异步变化的）
                if (t.progress > 0f) morph.progress = t.progress
                if (t.progressColor != 0) liveBarColor = t.progressColor
                if (t.progressTrackColor != 0) liveBarTrackColor = t.progressTrackColor
                morph.barColor = liveBarColor
                morph.barTrackColor = liveBarTrackColor
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    applySlide(1f)
                    if (ringToBar) {
                        // 入场双方在同一窗口，移除转场层和显示真实元素在同一帧完成。
                        parent.removeView(overlay)
                        onLand()
                        onEnd()
                        return
                    }
                    // 退场落在下方窗口，保留转场层直到迷你播放器完成绘制。
                    onLand()
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        parent.removeView(overlay)
                        onEnd()
                    }, HANDOFF_MS)
                }
            })
        }
        morph.morph = if (ringToBar) 0f else 1f
        animator.start()
    }

    private class Ghost(
        val view: View,
        val start: Rect,
        val end: (PlayerTransitionSpec) -> Rect,
    )

    private fun lerp(a: Int, b: Int, f: Float): Float = a + (b - a) * f

    private fun lerp(a: Float, b: Float, f: Float): Float = a + (b - a) * f

    private fun pickColor(color: Int, fallback: Int): Int = if (color != 0) color else fallback

    private fun buildIcon(ctx: Context, res: Int): ImageView =
        AppCompatImageView(ctx).apply {
            setImageResource(res)
            // 外框逐帧插值两端的图标绘制范围，图标随外框平滑缩放。
            scaleType = ImageView.ScaleType.FIT_XY
            setColorFilter(resolveColor(ctx, com.google.android.material.R.attr.colorOnSurface))
        }

    private fun buildText(
        ctx: Context,
        text: String,
        colorAttr: Int,
        sizePx: Float,
        spacing: Float,
    ): TextView =
        TextView(ctx).apply {
            this.text = text
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            letterSpacing = spacing
            setTextColor(resolveColor(ctx, colorAttr))
            if (sizePx > 0f) setTextSize(TypedValue.COMPLEX_UNIT_PX, sizePx)
        }

    fun resolveColor(ctx: Context, attr: Int, extraAlpha: Int = 0): Int {
        val ta = ctx.obtainStyledAttributes(intArrayOf(attr))
        val base = try {
            ta.getColor(0, 0)
        } finally {
            ta.recycle()
        }
        if (extraAlpha == 0) return base
        return (base and 0x00FFFFFF) or (extraAlpha shl 24)
    }
}

/**
 * 封面幽灵：按 fitCenter 绘制位图，圆角半径可随动画插值（迷你 8dp ↔ 播放页 12dp）。
 * 不使用 ShapeableImageView 是因为逐帧改圆角会反复触发布局，这里直接画更稳。
 */
private class CoverGhostView(context: Context) : View(context) {

    private var bitmap: Bitmap? = null

    var radiusPx: Float = 0f
        set(v) {
            field = v
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()
    private val path = Path()

    fun setBitmap(bmp: Bitmap?) {
        if (bitmap === bmp) return
        bitmap = bmp
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap ?: return
        if (width <= 0 || height <= 0 || bmp.width <= 0 || bmp.height <= 0) return
        val scale = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val w = bmp.width * scale
        val h = bmp.height * scale
        val left = (width - w) / 2f
        val top = (height - h) / 2f
        dst.set(left, top, left + w, top + h)
        path.reset()
        path.addRoundRect(dst, radiusPx, radiusPx, Path.Direction.CW)
        val save = canvas.save()
        canvas.clipPath(path)
        canvas.drawBitmap(bmp, null, dst, paint)
        canvas.restoreToCount(save)
    }
}

/**
 * 环形进度 → 线性进度条的 morph 视图。
 *
 * 做法是把圆环上的每个点（从顶部起、顺时针参数 u∈[0,1]）连续地映射到一条水平线段上：
 * u=0（圆环顶部＝进度起点）对应线段左端，u=1 对应线段右端。
 * 中间状态就是"圆环被拉平"的形状，进度弧也跟着一起展开，而不是两个形状交叉淡化。
 *
 * 描边宽度从迷你播放条的 2dp 渐变到播放页进度条的 4dp；颜色在两端分别取实际颜色，
 * 因此落位那一刻的形状、粗细、颜色都与真实控件一致。
 */
class MorphProgressView(context: Context) : View(context) {

    var progress: Float = 0f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }

    /** 0 = 圆环，1 = 直线进度条 */
    var morph: Float = 0f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }

    /** 环形端点颜色（迷你播放条） */
    var ringColor: Int = 0
    /** 环形轨道颜色（迷你播放条） */
    var ringTrackColor: Int = 0
    /** 条形端点颜色（播放页） */
    var barColor: Int = 0
    /** 条形轨道颜色（播放页） */
    var barTrackColor: Int = 0

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackPath = Path()
    private val progressPath = Path()
    private val argb = android.animation.ArgbEvaluator()

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    private fun blend(from: Int, to: Int, f: Float): Int =
        argb.evaluate(f.coerceIn(0f, 1f), from, to) as Int

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val m = morph
        // 描边 2dp（迷你环）→ 4dp（播放页进度条）
        val stroke = dp(2f) + (dp(4f) - dp(2f)) * m
        val half = stroke / 2f
        val cx = w / 2f
        val cy = h / 2f
        // 圆环中心线半径：与 MiniProgressRing 的 48dp 圆环（2dp 描边）完全一致
        val radius = minOf(w, h) * 0.4f - half
        // 线段两端各缩进半个描边，圆头端帽画出来的总宽度正好等于控件宽度
        val left = half
        val right = (w - half).coerceAtLeast(left + 1f)
        val p = progress.coerceIn(0f, 1f)
        // 圆环两端留缺口（14°），展开成直线时缺口归零
        val gapU = (14f / 360f) * (1f - m)
        // 播放页进度条右端有一个 4dp 的停止指示点（真实控件用 indicatorColor 绘制），
        // 这里让它随展开一起长出来，落位时位置/颜色与真实圆点重合，不会突然闪现。
        val dotSize = dp(4f) * m
        val dotGap = dp(1f) * m
        val lineRight = (right - dotSize - dotGap).coerceAtLeast(left + 1f)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        paint.strokeCap = Paint.Cap.ROUND

        // 轨道
        paint.color = blend(ringTrackColor, barTrackColor, m)
        buildPath(trackPath, p + gapU, 1f - gapU, cx, cy, radius, left, lineRight, m)
        canvas.drawPath(trackPath, paint)

        // 进度
        if (p > 0f) {
            paint.color = blend(ringColor, barColor, m)
            buildPath(progressPath, 0f, p, cx, cy, radius, left, lineRight, m)
            canvas.drawPath(progressPath, paint)
        }

        // 停止指示点
        if (dotSize > 0.3f) {
            paint.style = Paint.Style.FILL
            paint.color = blend(ringColor, barColor, m)
            canvas.drawCircle(w - dotSize / 2f, cy, dotSize / 2f, paint)
        }
    }

    /** 把圆环上 u∈[u0,u1] 的一段按 [morph] 映射到水平线段上并写入 [path] */
    private fun buildPath(
        path: Path,
        u0: Float,
        u1: Float,
        cx: Float,
        cy: Float,
        radius: Float,
        left: Float,
        right: Float,
        m: Float,
    ) {
        path.reset()
        val start = u0.coerceIn(0f, 1f)
        val end = u1.coerceIn(0f, 1f)
        if (end <= start) return
        val span = end - start
        val steps = (span * 72f).toInt().coerceIn(3, 72)
        for (i in 0..steps) {
            val u = start + span * i / steps
            val ang = (u * 2f * Math.PI).toFloat()
            val ringX = cx + radius * kotlin.math.sin(ang)
            val ringY = cy - radius * kotlin.math.cos(ang)
            val lineX = left + (right - left) * u
            val x = ringX + (lineX - ringX) * m
            val y = ringY + (cy - ringY) * m
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
    }
}
