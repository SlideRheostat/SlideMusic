package com.litemusic.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.text.InputType
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.Interpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.animation.PathInterpolatorCompat
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.litemusic.Api
import com.litemusic.CoverPalette
import com.litemusic.ImageLoader
import com.litemusic.LyricLine
import com.litemusic.Prefs
import com.litemusic.R
import com.litemusic.Song
import com.litemusic.player.PlayerService
import com.litemusic.player.PlayerWidget

class PlayerActivity : BaseActivity(), PlayerService.Listener {

    companion object {
        /** 带「一镜到底」元素快照启动播放页 */
        fun intentWithTransition(ctx: android.content.Context, spec: PlayerTransitionSpec): Intent =
            Intent(ctx, PlayerActivity::class.java).also { PlayerTransition.write(it, spec) }

        /** 歌词内存缓存（LRU，最多 50 首；线程安全），旋转屏幕/重进播放页免重复请求 */
        private val lyricCache = object : LruCache<Long, List<LyricLine>>(50) {}

        private const val REQ_WRITE_STORAGE = 21

        /** 封面色渐变的时长：与展开动画同量级，衔接自然 */
        private const val ACCENT_FADE_MS = 400L

        // ---- 歌词行动画（逐行对照 YesPlayMusic 官方 src/views/lyrics.vue） ----
        /** 官方 .content / span 的 transition: all 0.35s cubic-bezier(0.25,0.46,0.45,0.94) */
        private const val LYRIC_ANIM_MS = 350L
        /** 官方 .line .content 默认 scale(0.95)，高亮时放大到 1.05 */
        private const val LYRIC_SCALE_INACTIVE = 0.95f
        private const val LYRIC_SCALE_ACTIVE = 1.05f
        /** 原文与译文使用同一亮度档位，二者之间不再有透明度差 */
        private const val LYRIC_MAIN_INACTIVE = 0.28f
        private const val LYRIC_MAIN_ACTIVE = 0.98f
        private const val LYRIC_TRANS_INACTIVE = LYRIC_MAIN_INACTIVE
        private const val LYRIC_TRANS_ACTIVE = LYRIC_MAIN_ACTIVE

        // ---- 横屏封面“卡片堆叠”切换（参考 YesPlayMusic 3.x _deckSwitcher） ----
        /** 抽走/飞回时相对封面宽度的水平位移 */
        private const val DECK_AWAY_X = 0.35f
        /** 抽走/飞回时相对封面宽度的垂直位移 */
        private const val DECK_AWAY_Y = 0.70f
        /** 抽走/飞回时额外旋转的角度（度） */
        private const val DECK_AWAY_TURN = 14f
        /** 新封面从下方出现时的起始缩放 */
        private const val DECK_UNDER_SCALE = 0.88f
        /** 下一首：新封面入场总时长（毫秒） */
        private const val DECK_NEXT_MS = 680L
        /** 下一首：旧封面离场占用的时间比例（400 / 760） */
        private const val DECK_NEXT_OUT_RATIO = 400f / 760f
        /** 上一首：总时长（毫秒） */
        private const val DECK_PREV_MS = 540L
        /** 上一首：新封面飞回落位占用的时间比例（520 / 600） */
        private const val DECK_PREV_IN_RATIO = 520f / 600f

        /** 封面取色作为前景色时与页面背景的最低对比度（WCAG AA 正文标准 4.5:1） */
        private const val COVER_ACCENT_CONTRAST = 4.5f
    }

    private lateinit var cover: ImageView
    private lateinit var lyricScroll: ScrollView
    private lateinit var lyricContainer: LinearLayout
    private lateinit var songName: TextView
    private lateinit var songArtist: TextView
    private lateinit var seek: LinearProgressIndicator
    private lateinit var seekTouch: View
    private lateinit var timeCurrent: TextView
    private lateinit var timeTotal: TextView
    private lateinit var btnPlay: ImageButton
    private lateinit var btnMode: ImageButton
    private lateinit var btnLike: ImageButton
    private lateinit var btnAdd: ImageButton
    private lateinit var btnQueue: ImageButton
    private lateinit var btnTrans: View
    private lateinit var playerBottom: View
    private lateinit var songInfo: ViewGroup
    private lateinit var artistScroll: ViewGroup
    private lateinit var coverContainer: ViewGroup
    private lateinit var coverIncoming: ImageView
    private var controlTopSpace: View? = null
    private var controlSpacerFull = 0
    private var lastCoverSize = 0
    private var coverSwapAnimator: ValueAnimator? = null
    private var coverSwapToken = 0
    private var pendingCoverDir = 0
    /** 横屏卡片堆叠：新封面弹起时带轻微回弹 */
    private val deckOvershoot = OvershootInterpolator(0.12f)
    /** 竖屏跟手拖动切歌时封面的横向位移，用于切歌动画从此处继续滑出 */
    private var coverDragOffsetX = 0f

    private var lyrics: List<LyricLine> = emptyList()
    private val lyricRows = ArrayList<LinearLayout>()
    private var lyricScrollAnim: ValueAnimator? = null
    private var seekAnim: ValueAnimator? = null
    private var lyricShown = false
    private var lyricTransition: ValueAnimator? = null
    /** 性能模式下封面↔歌词交叉淡化的令牌，取消/重建时让旧回调失效 */
    private var lyricFadeToken = 0
    /** 性能模式歌词切换：已改完目标布局，正等待控制区/歌词边距完成 layout，再开始淡入 */
    private var lyricFadePending = false
    private var artistFullViewHeight = 0
    private var artistFullMarginTop = 0
    private var artistFullMarginBottom = 0
    private var artistAreaFull = 0
    private var currentLyricIndex = -1
    private var userSeeking = false
    private var songId: Long = -1
    private var playIconState: Boolean? = null
    private var lyricLoading = false
    private lateinit var lyricEmpty: TextView

    /** 自定义主题色：当前歌词行强调色；其余歌词行使用 onSurface */
    private var accentColor = 0
    private var lyricMainColor = 0

    /** 封面取色：进度条与当前歌词行使用，取不到封面或解析失败时回落主题色 */
    private var coverAccentColor = 0
    private var coverAccentToken = 0
    /** 强调色渐变（封面色是异步算出来的，直接跳变太突兀） */
    private var accentAnimator: ValueAnimator? = null

    /** 从小组件进入时服务可能已被回收：等待服务拉起的重试次数 */
    private var waitingRestore = 0

    /** 由迷你播放器进入时的元素快照；非空表示需要跑一镜到底动画 */
    private var transitionEnter: PlayerTransitionSpec? = null
    /** 入场动画是否已经真正播放过（未播放完就退出时不做事先录好的倒放） */
    private var transitionPlayed = false
    /** 歌词回调和封面重置仍可更新布局，共享元素在交接前由转场层绘制。 */
    private var transitionEntering = false
    private val sharedContentAlpha: Float
        get() = if (transitionEntering || transitionExiting) 0f else 1f
    /** 退场倒放是否正在进行（防止连按返回重复触发） */
    private var transitionExiting = false
    /** 整页背景层：窗口是半透明的，背景靠这一层淡入淡出与下方页面交叉淡化 */
    private var playerBg: View? = null
    /** 播放页独有（迷你播放器里没有）的元素：只让它们淡入/淡出，共享元素保持纯位移 */
    private var uniqueViews: List<View> = emptyList()

    private val emphasizedDecelerate: Interpolator
        get() = PathInterpolatorCompat.create(0.05f, 0.7f, 0.1f, 1f)

    /**
     * 播放页窗口是半透明的（见 Theme.LiteMusic.Player.Base），页面背景改由一层独立的全屏 View 提供，
     * 这样才能做到「播放页背景淡入、迷你播放器背景淡出」的交叉淡化，而不是整窗瞬间切换。
     */
    private fun setupTransitionLayers() {
        // 根布局原本自带不透明背景，会挡住下方页面；改为透明，交给背景层
        findViewById<View>(R.id.player_root).setBackgroundColor(android.graphics.Color.TRANSPARENT)
        val bg = View(this).apply {
            setBackgroundColor(themeColor(com.google.android.material.R.attr.colorSurface))
        }
        findViewById<ViewGroup>(android.R.id.content).addView(
            bg,
            0,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        playerBg = bg
        val ids = intArrayOf(
            R.id.btn_back, R.id.btn_trans_toggle, R.id.btn_queue, R.id.btn_add_to_playlist,
            R.id.time_current, R.id.time_total, R.id.btn_mode, R.id.btn_like,
            R.id.lyric_scroll, R.id.lyric_empty, R.id.player_rail,
        )
        uniqueViews = ids.toList().mapNotNull { findViewById<View>(it) }
    }

    /** 横屏入场/退场参与左右滑动的视图：右侧竖向侧边栏与歌词列 */
    private fun slideInViews(): List<View> {
        if (!isLand) return emptyList()
        val rail = findViewById<View>(R.id.player_rail) ?: return emptyList()
        val list = ArrayList<View>(2)
        list.add(rail)
        if (lyricScroll.visibility == View.VISIBLE) list.add(lyricScroll)
        return list
    }

    /** 把视图完全移出屏幕右侧所需的水平位移（按未位移时的左边界计算） */
    private fun offRightDistance(v: View): Float {
        val root = findViewById<View>(R.id.player_root) ?: return 0f
        if (root.width <= 0) return 0f
        val rootLoc = IntArray(2)
        root.getLocationOnScreen(rootLoc)
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val left = loc[0] - v.translationX
        return (rootLoc[0] + root.width - left).toFloat().coerceAtLeast(0f)
    }

    /**
     * 横屏左列垂直居中校正。
     *
     * 封面区域原本用 weight 占满剩余高度、封面在其中居中，导致顶部余量
     * （padding + 封面区域剩余空间的一半）与控制区底部余量（padding）不相等。
     * 首次布局后把封面区域固定为实际封面尺寸（取列宽与可用高度较小者，
     * 矮屏仍自适应缩小封面），并去掉 weight，让整列（封面+歌名+进度+控制区）
     * 由 gravity 垂直居中，上下距离因此严格相等。
     */
    private fun centerLandscapeCoverColumn() {
        val col = playerBottom as? LinearLayout ?: return
        val coverArea = col.getChildAt(0) ?: return
        if (coverArea.width <= 0 || col.height <= 0) return
        var others = 0
        for (i in 1 until col.childCount) {
            val c = col.getChildAt(i)
            val lp = c.layoutParams as? LinearLayout.LayoutParams ?: continue
            others += c.height + lp.topMargin + lp.bottomMargin
        }
        val avail = col.height - col.paddingTop - col.paddingBottom - others
        val target = minOf(coverArea.width, avail)
        if (target <= 0) return
        val lp = coverArea.layoutParams as? LinearLayout.LayoutParams ?: return
        if (lp.weight <= 0f && lp.height == target) return
        lp.weight = 0f
        lp.height = target
        coverArea.requestLayout()
    }

    /** 迷你播放器里也有的元素（封面/歌名/歌手/上一首/播放/下一首/进度） */
    private fun sharedViews(): List<View> = listOf(
        cover, songName, songArtist,
        findViewById(R.id.btn_prev), btnPlay, findViewById(R.id.btn_next), seek,
    )

    /**
     * 入场：等本页把歌曲数据填进控件、布局稳定后再启动幽灵动画。
     * 目标位置在动画期间逐帧重新取样，保证最后一帧幽灵与真实元素完全重合。
     *
     * 共享元素只做位移（幽灵落位那一帧整页显示并同时移除幽灵，没有淡入淡出）；
     * 播放页独有元素在落位后再淡入。
     */
    private fun startEnterTransition(root: View, attempt: Int = 0) {
        if (Prefs.performanceMode) {
            abortEnterTransition()
            return
        }
        root.post {
            val spec = transitionEnter ?: return@post
            if (isFinishing || isDestroyed) return@post
            // 数据还没填进控件时元素尺寸为 0，此时取到的目标坐标会让幽灵乱飞
            val ready = songId > 0 && songName.text.isNotEmpty() &&
                seek.width > 0 && seek.height > 0 && cover.width > 0 && songName.width > 0
            if (!ready) {
                if (attempt < 40) {
                    root.postDelayed({ startEnterTransition(root, attempt + 1) }, 32)
                } else {
                    abortEnterTransition()
                }
                return@post
            }
            // 此刻才隐藏来源迷你播放条：在此之前下方页面保持原样，不会出现空白等待
            TransitionHandoff.hideSource()
            // 共享元素由幽灵接管，真实控件先隐藏
            for (v in sharedViews()) v.alpha = 0f
            // 与幽灵首帧同一帧把整页显示出来（此时独有元素仍是 0，不会闪出内容）
            root.alpha = 1f
            // 背景淡入、独有元素淡入、幽灵位移动画三者同时开始、同时结束
            playerBg?.animate()
                ?.alpha(1f)
                ?.setDuration(PlayerTransition.DURATION)
                ?.setInterpolator(emphasizedDecelerate)
                ?.start()
            // 横屏：侧边栏与歌词列从屏幕右侧外滑入，与淡入共用同一条时间轴
            val slideViews = slideInViews()
            val slideOffsets = LinkedHashMap<View, Float>()
            for (v in slideViews) {
                val distance = offRightDistance(v)
                slideOffsets[v] = distance
                v.translationX = distance
            }
            for (v in uniqueViews) {
                val a = v.animate().alpha(1f)
                a.setDuration(PlayerTransition.DURATION)
                    .setInterpolator(emphasizedDecelerate)
                    .start()
            }
            PlayerTransition.play(
                findViewById(android.R.id.content),
                from = spec,
                toProvider = { captureTransitionSpec() },
                ringToBar = true,
                onLand = {
                    transitionEntering = false
                    for (v in sharedViews()) v.alpha = 1f
                },
                onEnd = { transitionPlayed = true },
                slideOffsets = slideOffsets,
            )
        }
    }

    /** 过渡无法播放时的兜底：直接把页面与来源迷你播放条恢复成正常状态 */
    private fun abortEnterTransition() {
        transitionEntering = false
        findViewById<View>(R.id.player_root)?.alpha = 1f
        playerBg?.alpha = 1f
        for (v in uniqueViews) {
            v.animate().cancel()
            v.alpha = 1f
            v.translationX = 0f
        }
        for (v in sharedViews()) v.alpha = 1f
        TransitionHandoff.showSource()
    }

    /** 抓取本页各元素的屏幕位置，用于退场时倒放回迷你播放条 */
    private fun captureTransitionSpec(): PlayerTransitionSpec? {
        val svc = PlayerService.instance ?: return null
        val song = svc.currentSong ?: return null
        return PlayerTransitionSpec(
            cover = PlayerTransition.screenRect(cover),
            title = PlayerTransition.textScreenRect(songName),
            artist = PlayerTransition.textScreenRect(songArtist),
            prev = PlayerTransition.iconRect(findViewById<ImageButton>(R.id.btn_prev)),
            play = PlayerTransition.iconRect(btnPlay),
            next = PlayerTransition.iconRect(findViewById<ImageButton>(R.id.btn_next)),
            seek = PlayerTransition.screenRect(seek),
            titleText = songName.text?.toString().orEmpty(),
            artistText = songArtist.text?.toString().orEmpty(),
            coverUrl = song.cover,
            titleSize = songName.textSize,
            artistSize = songArtist.textSize,
            progress = if (svc.duration > 0) svc.position.toFloat() / svc.duration else 0f,
            playing = svc.playing,
            titleSpacing = songName.letterSpacing,
            artistSpacing = songArtist.letterSpacing,
            progressColor = coverAccentColor,
            progressTrackColor = themeColor(com.google.android.material.R.attr.colorSurfaceContainerHighest),
        )
    }

    /**
     * 退出：先在本页内倒放（共享元素缩回迷你播放条、背景淡出露出下方页面），
     * 动画结束后才真正 finish，因此不会出现「先黑一下/页面瞬间消失」的突变。
     */
    override fun finish() {
        // 退场动画进行中忽略重复的返回，等动画结束再真正关闭
        if (transitionExiting) return
        if (canPlayExitTransition()) {
            startExitTransition()
            return
        }
        if (transitionEnter != null) {
            // 入场没播完或无法倒放：直接关闭，并确保来源迷你播放条恢复可见
            TransitionHandoff.showSource()
        }
        finishNow(disableTransition = transitionEnter != null)
    }

    private fun finishNow(disableTransition: Boolean) {
        super.finish()
        if (disableTransition) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun canPlayExitTransition(): Boolean =
        transitionEnter != null && transitionPlayed && !transitionExiting && !isFinishing && !isDestroyed &&
            !Prefs.performanceMode

    private fun startExitTransition() {
        val from = captureTransitionSpec()
        // 迷你播放条此刻的真实位置（没有则退回入场时的快照）
        val to = TransitionHandoff.captureSourceSpec() ?: transitionEnter
        val parent = findViewById<ViewGroup>(android.R.id.content)
        // 歌词模式封面是 GONE，没有可位移的共享元素：只把背景淡出，同样不会整页瞬间消失
        if (from == null || to == null || parent.width <= 0 || cover.width <= 0) {
            fadeOutAndFinish()
            return
        }
        transitionExiting = true
        btnPlay.animate().cancel()
        // 共享元素由幽灵在同一帧接管（位置完全一致），真实控件立即隐藏，避免同屏两份
        for (v in sharedViews()) v.alpha = 0f
        // 独有元素与背景跟随同一条时间轴淡出（入场动画的倒放）；横屏侧边栏与歌词同步滑出屏幕右侧
        val slideViews = slideInViews()
        val slideOffsets = LinkedHashMap<View, Float>()
        for (v in slideViews) slideOffsets[v] = offRightDistance(v)
        for (v in uniqueViews) {
            val a = v.animate().alpha(0f)
            a.setDuration(PlayerTransition.DURATION)
                .setInterpolator(emphasizedDecelerate)
                .start()
        }
        playerBg?.animate()
            ?.alpha(0f)
            ?.setDuration(PlayerTransition.DURATION)
            ?.setInterpolator(emphasizedDecelerate)
            ?.start()
        PlayerTransition.play(
            parent,
            from = from,
            // 迷你播放条的位置每帧重新取样：动画期间换歌/改布局时幽灵也能跟着落位
            toProvider = { TransitionHandoff.captureSourceSpec() ?: to },
            ringToBar = false,
            onLand = { TransitionHandoff.showSource() },
            onEnd = { finishNow(disableTransition = true) },
            slideOffsets = slideOffsets,
        )
    }

    /** 无法做元素位移时的退场：页面与背景一起淡出后再关闭 */
    private fun fadeOutAndFinish() {
        transitionExiting = true
        for (v in uniqueViews) v.alpha = 0f
        playerBg?.animate()
            ?.alpha(0f)
            ?.setDuration(PlayerTransition.DURATION)
            ?.setInterpolator(emphasizedDecelerate)
            ?.start()
        findViewById<View>(R.id.player_root)
            ?.animate()
            ?.alpha(0f)
            ?.setDuration(PlayerTransition.DURATION)
            ?.setInterpolator(emphasizedDecelerate)
            ?.withEndAction {
                TransitionHandoff.showSource()
                finishNow(disableTransition = true)
            }
            ?.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)

        accentColor = ThemeAccent.primary(this)
        lyricMainColor = themeColor(com.google.android.material.R.attr.colorOnSurface)
        coverAccentColor = accentColor

        cover = findViewById(R.id.cover)
        lyricScroll = findViewById(R.id.lyric_scroll)
        lyricContainer = findViewById(R.id.lyric_container)
        lyricEmpty = findViewById(R.id.lyric_empty)
        songName = findViewById(R.id.song_name)
        songArtist = findViewById(R.id.song_artist)
        seek = findViewById(R.id.seek)
        seekTouch = findViewById(R.id.seek_touch)
        timeCurrent = findViewById(R.id.time_current)
        timeTotal = findViewById(R.id.time_total)
        btnPlay = findViewById(R.id.btn_play)
        btnMode = findViewById(R.id.btn_mode)
        btnLike = findViewById(R.id.btn_like)
        btnAdd = findViewById(R.id.btn_add_to_playlist)
        btnQueue = findViewById(R.id.btn_queue)
        btnTrans = findViewById(R.id.btn_trans_toggle)
        playerBottom = findViewById(R.id.player_bottom)
        songInfo = findViewById(R.id.song_info)
        artistScroll = findViewById(R.id.song_artist_scroll)
        coverContainer = findViewById(R.id.cover_container)
        coverIncoming = findViewById(R.id.cover_incoming)
        controlTopSpace = findViewById(R.id.control_top_space)
        controlSpacerFull = if (controlTopSpace != null) dp(18) else 0
        pinTimeLabelWidth()
        if (isLand) {
            // 横屏封面旋转可能越出原封面区域，关闭整条父链裁剪，允许完整绘制
            var p: android.view.ViewParent? = coverContainer.parent
            while (p is ViewGroup) {
                p.clipChildren = false
                p.clipToPadding = false
                p = p.parent
            }
            // 左列（含封面与控制区）置于歌词之上，封面越界时可完整显示
            // 不能用 bringToFront：LinearLayout 会按子 View 顺序重新布局，左右两列会被对调
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                playerBottom.translationZ = 1f
            }
            // 首次布局稳定后把左列整体垂直居中，使封面顶部与屏幕顶部的距离
            // 和控制区底部与屏幕底部的距离相等（见 centerLandscapeCoverColumn）
            playerBottom.doOnNextLayout { centerLandscapeCoverColumn() }
        }
        // 作者行收起时按高度裁剪，避免文字溢出到进度条区域
        artistScroll.clipChildren = true
        (artistScroll.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            artistFullMarginTop = it.topMargin
            artistFullMarginBottom = it.bottomMargin
        }

        findViewById<ImageButton>(R.id.btn_back).setOnClickListener { finish() }
        btnPlay.setOnClickListener { PlayerService.instance?.togglePlay() }
        findViewById<ImageButton>(R.id.btn_prev).setOnClickListener { requestSongStep(-1) }
        findViewById<ImageButton>(R.id.btn_next).setOnClickListener { requestSongStep(1) }

        // ---- 迷你播放器 → 播放页「一镜到底」入场动画 ----
        setupTransitionLayers()
        // 旋转屏幕重建时不再重放（快照是旧方向的位置）
        transitionEnter = if (savedInstanceState == null && !Prefs.performanceMode) {
            PlayerTransition.read(intent)
        } else null
        if (transitionEnter != null) {
            transitionEntering = true
            val root = findViewById<View>(R.id.player_root)
            // 整页先隐藏：绑定歌曲时有多处会把封面/歌名的 alpha 重新设回 1，
            // 若只逐个隐藏元素，首帧到动画启动之间会闪出一个完整的播放页。
            root.alpha = 0f
            playerBg?.alpha = 0f
            for (v in uniqueViews) v.alpha = 0f
            for (v in sharedViews()) v.alpha = 0f
            startEnterTransition(root)
        }
        // 竖屏：在封面上左滑下一首、右滑上一首，滑动过程封面跟手位移；轻点切换歌词；长按下载封面
        // 自行消费触摸事件，否则 View 自带的长按判定会与手势冲突（误弹下载封面）
        val coverTouchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val coverLongPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var downX = 0f
        var downY = 0f
        var downAt = 0L
        var moved = false
        var longFired = false
        var swapping = false
        val longPressAction = Runnable {
            longFired = true
            promptDownloadCover()
        }
        cover.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // 用屏幕坐标记录起点：封面平移后 e.x 会随自身位移反向变化，
                    // 若用它计算位移会形成反馈回路，表现为拖动过程中左右抖动。
                    downX = e.rawX
                    downY = e.rawY
                    downAt = SystemClock.uptimeMillis()
                    moved = false
                    longFired = false
                    // 切歌动画进行中不响应拖动，避免与动画同时写 translationX 造成抖动
                    swapping = coverSwapAnimator != null
                    // 上一次回弹/切歌动画可能仍有残余位移，清掉以免本次拖动从偏移处开始
                    v.animate().cancel()
                    if (!swapping) cover.translationX = 0f
                    v.removeCallbacks(longPressAction)
                    v.postDelayed(longPressAction, coverLongPressTimeout)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && (kotlin.math.abs(dx) > coverTouchSlop ||
                            kotlin.math.abs(dy) > coverTouchSlop)
                    ) {
                        moved = true
                        v.removeCallbacks(longPressAction)
                    }
                    // 跟手：横滑时封面按手指位移实时平移，用户滑多少走多少
                    if (!swapping && moved && !longFired && !isLand &&
                        !Prefs.performanceMode && kotlin.math.abs(dx) > kotlin.math.abs(dy)
                    ) {
                        val limit = if (cover.width > 0) cover.width.toFloat() else Float.MAX_VALUE
                        cover.translationX = dx.coerceIn(-limit, limit)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(longPressAction)
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    val horizontalSwitch = !swapping && !longFired && !isLand &&
                        kotlin.math.abs(dx) > dp(48) &&
                        kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.4f
                    if (horizontalSwitch) {
                        // 保留当前位移，切歌后由 startCoverSwap 从这里继续滑出
                        requestSongStep(if (dx < 0) 1 else -1)
                    } else {
                        // 未达到切歌阈值：回弹归位
                        if (!swapping && cover.translationX != 0f) {
                            v.animate().cancel()
                            v.animate().translationX(0f).setDuration(160)
                                .setInterpolator(emphasizedDecelerate()).start()
                        }
                        if (!longFired && !moved &&
                            SystemClock.uptimeMillis() - downAt < coverLongPressTimeout
                        ) {
                            v.performClick()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(longPressAction)
                    if (!swapping && cover.translationX != 0f) {
                        v.animate().translationX(0f).setDuration(160)
                            .setInterpolator(emphasizedDecelerate()).start()
                    }
                    true
                }
                else -> true
            }
        }
        // 点击封面切换歌词界面（仅竖屏）；长按下载封面由上面的 OnTouchListener 内的
        // longPressAction 处理（该监听恒消费事件，View 自身的长按回调不会触发）
        cover.setOnClickListener { if (!isLand) toggleLyric() }
        // 歌词不足一屏时，上下空白区域也可点击返回封面
        lyricScroll.setOnClickListener { if (!isLand) toggleLyric() }
        btnTrans.setOnClickListener { onTransClick() }
        updateTransBtn()
        syncLyricVisibility()
        setupLyricArea()
        // 点击歌手名进入歌手主页（多歌手时弹出选择）
        songArtist.setOnClickListener {
            PlayerService.instance?.currentSong?.let { ArtistActivity.openFromSong(this, it) }
        }
        btnMode.setOnClickListener {
            val s = PlayerService.instance ?: return@setOnClickListener
            updateModeIcon(s.cycleMode())
            bounce(btnMode)
        }
        btnLike.setOnClickListener { toggleLike() }
        btnAdd.setOnClickListener { showAddToPlaylist() }
        btnQueue.setOnClickListener { showQueue() }

        // M3 进展指标 + 透明触摸层：拖动时实时预览进度与时间文案，松手后跳转播放位置
        seekTouch.setOnTouchListener { v, e ->
            val max = seek.max.coerceAtLeast(1)
            val frac = (e.x / v.width.coerceAtLeast(1)).coerceIn(0f, 1f)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    userSeeking = true
                    seekAnim?.cancel()
                    seek.setProgressCompat((frac * max).toInt(), false)
                    val dur = PlayerService.instance?.duration ?: 0
                    timeCurrent.text = formatTime((frac * dur).toLong())
                    true
                }
                MotionEvent.ACTION_UP -> {
                    seek.setProgressCompat((frac * max).toInt(), false)
                    userSeeking = false
                    PlayerService.instance?.let { s -> s.seekTo((frac * s.duration).toInt()) }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    userSeeking = false
                    true
                }
                else -> false
            }
        }
    }

    override fun onStart() {
        super.onStart()
        applyKeepScreenOn()
        PlayerService.addListener(this)
        val s = PlayerService.instance
        if (s == null) {
            // 没有播放会话时不必拉起服务，直接退出
            if (Prefs.session.isEmpty()) {
                finish()
                return
            }
            // 从桌面小组件直接进入时服务可能已被系统回收：拉起服务并短暂等待
            waitingRestore = 3
            PlayerService.startWithAction(this, PlayerService.ACTION_RESUME)
            bindWhenServiceReady()
            return
        }
        bindFromService(s)
    }

    private fun bindFromService(s: PlayerService) {
        bindSong(s.currentSong, animateCover = false)
        syncPlaybackPosition(s)
        setPlayIcon(s.playing, animate = false)
        updateModeIcon(s.mode)
    }

    /** 服务尚未就绪时的短轮询；仍然拿不到当前歌曲则退出播放页 */
    private fun bindWhenServiceReady() {
        if (waitingRestore <= 0) {
            if (PlayerService.instance?.currentSong == null) finish()
            return
        }
        waitingRestore--
        window.decorView.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            val s = PlayerService.instance
            if (s?.currentSong != null) bindFromService(s) else bindWhenServiceReady()
        }, 250)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        // 基类在这里按「全屏模式 + 横屏」重设状态栏（弹窗关闭后系统会恢复状态栏）
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        applyKeepScreenOn()
        if (Build.VERSION.SDK_INT < 21) {
            // 旧版本窗口标记不会随弹窗变化，addFlags/clearFlags 每次都触发窗口属性重新下发，
            // 这是旧版本能可靠恢复全屏的关键
            window.decorView.postDelayed({ if (hasWindowFocus()) applyFullscreenMode() }, 120)
        }
    }

    override fun onStop() {
        PlayerService.removeListener(this)
        super.onStop()
    }

    /** 播放页防熄屏（全屏由 [BaseActivity] 统一按“横屏 + 全屏模式”处理） */
    private fun applyKeepScreenOn() {
        if (Prefs.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /** 暂停时没有进度回调，进入页面需要主动同步一次已缓存的播放位置 */
    private fun syncPlaybackPosition(s: PlayerService) {
        val pos = s.position
        timeCurrent.text = formatTime(pos.toLong())
        if (s.duration > 0) {
            val max = seek.max.coerceAtLeast(1)
            val target = (pos.toLong() * max / s.duration).toInt().coerceIn(0, max)
            seek.setProgressCompat(target, false)
        }
    }

    private fun bindSong(song: Song?, animateCover: Boolean = false, direction: Int = 1) {
        if (song == null) return
        val oldId = songId
        songName.text = song.name
        songArtist.text = song.artists
        if (animateCover && !transitionEntering && !transitionExiting &&
            song.id != oldId && coverContainer.visibility == View.VISIBLE
        ) {
            loadCoverAnimated(song, direction)
        } else {
            cancelCoverSwap()
            ImageLoader.load(cover, song.cover, 600)
        }
        seekAnim?.cancel()
        seek.setProgressCompat(0, false)
        timeTotal.text = formatTime(song.duration)
        btnLike.setImageResource(
            if (LikedStore.contains(song.id)) R.drawable.ic_heart_filled else R.drawable.ic_heart
        )
        if (song.id != songId) {
            songId = song.id
            loadLyric(song.id)
        }
        updateCoverAccent(song)
    }

    // ---------- 封面取色（进度条 / 当前歌词行） ----------

    /**
     * 用当前歌曲封面的主色替代主题色：
     * 进度条与正在播放的歌词行改用封面色，并按当前背景明暗做提亮/压暗保证可读性。
     */
    private fun updateCoverAccent(song: Song) {
        val token = ++coverAccentToken
        val url = song.cover
        if (url.isNullOrEmpty()) {
            applyCoverAccent(null)
            return
        }
        // 与封面显示共用 600px 缓存，通常直接命中内存缓存，不产生额外请求
        ImageLoader.bitmap(url, 600) { bmp ->
            if (token != coverAccentToken) return@bitmap
            if (isFinishing || isDestroyed) return@bitmap
            // 服务实例可能在重建中短暂为 null，此时不要丢弃取色结果，只在明确换了歌时丢弃
            PlayerService.instance?.currentSong?.let { if (it.id != song.id) return@bitmap }
            if (bmp == null) {
                applyCoverAccent(null)
                return@bitmap
            }
            // 取色需要遍历像素，放到后台线程，避免切歌时阻塞主线程
            Thread({
                val color = extractCoverColor(bmp)
                runOnUiThread {
                    if (token != coverAccentToken || isFinishing || isDestroyed) return@runOnUiThread
                    applyCoverAccent(color)
                }
            }, "CoverAccent").start()
        }
    }

    /** 封面降采样后取主色（每 4 像素取一点，避免整图遍历拖慢切歌） */
    private fun extractCoverColor(bmp: Bitmap): Int? {
        val step = 4
        val w = (bmp.width + step - 1) / step
        val h = (bmp.height + step - 1) / step
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        var i = 0
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                pixels[i++] = bmp.getPixel(x, y)
                x += step
            }
            y += step
        }
        return CoverPalette.extractAccent(pixels, w, h)
    }

    private fun applyCoverAccent(raw: Int?) {
        val surface = themeColor(com.google.android.material.R.attr.colorSurface)
        val target = if (raw == null) {
            accentColor
        } else {
            CoverPalette.ensureForegroundContrast(raw, surface, COVER_ACCENT_CONTRAST)
        }
        val from = if (coverAccentColor == 0) target else coverAccentColor
        accentAnimator?.cancel()
        if (from == target) {
            setAccentColor(target)
            return
        }
        // 封面色是异步算出来的：颜色直接跳变会很突兀（尤其在展开动画里），这里做渐变过渡
        accentAnimator = ValueAnimator.ofObject(ArgbEvaluator(), from, target).apply {
            duration = ACCENT_FADE_MS
            interpolator = LinearInterpolator()
            addUpdateListener { setAccentColor(it.animatedValue as Int) }
            start()
        }
    }

    /** 应用进度条/当前歌词行的强调色（过渡动画逐帧调用，因此只改进色不改其它状态） */
    private fun setAccentColor(color: Int) {
        coverAccentColor = color
        seek.setTag(R.id.tag_custom_indicator, color)
        seek.setIndicatorColor(color)
        // 歌词可能已构建并高亮，直接同步当前行的颜色（不重播动画）
        val row = lyricRows.getOrNull(currentLyricIndex) ?: return
        (row.getChildAt(0) as? TextView)?.setTextColor(color)
        (row.getChildAt(1) as? TextView)?.setTextColor(color)
    }

    /**
     * 封面切换动画的图片加载入口：等新封面解码完成后再开始动画，
     * 避免出现“空封面滑动”的观感。
     */
    private fun loadCoverAnimated(song: Song, direction: Int) {
        if (lyricTransition?.isRunning == true) {
            coverDragOffsetX = 0f
            cover.translationX = 0f
            ImageLoader.load(cover, song.cover, 600)
            return
        }
        // 记下跟手拖动到的位置：cancelCoverSwap 会重置位移，这里在同一帧内恢复，
        // 保证切歌动画从手指松开处继续，而不是瞬间跳回原位。
        val dragX = cover.translationX
        cancelCoverSwap()
        coverDragOffsetX = dragX
        cover.translationX = dragX
        val token = ++coverSwapToken
        ImageLoader.bitmap(song.cover, 600) { bmp ->
            if (token != coverSwapToken) return@bitmap
            if (PlayerService.instance?.currentSong?.id != song.id) return@bitmap
            if (bmp == null || cover.width <= 0) {
                coverDragOffsetX = 0f
                cover.translationX = 0f
                ImageLoader.load(cover, song.cover, 600)
                return@bitmap
            }
            startCoverSwap(bmp, direction, token)
        }
    }

    private fun startCoverSwap(bmp: Bitmap, direction: Int, token: Int) {
        val w = cover.width.toFloat()
        val h = cover.height.toFloat()
        if (w <= 0f || h <= 0f) {
            coverDragOffsetX = 0f
            cover.setImageBitmap(bmp)
            return
        }
        if (Prefs.performanceMode) {
            startCoverFadeSwap(bmp, token)
            return
        }
        coverContainer.visibility = View.VISIBLE
        cover.visibility = View.VISIBLE
        // 竖屏跟手切歌：封面可能已被拖到某个偏移，动画从这里继续滑出，避免瞬间跳回 0
        val startX = coverDragOffsetX
        coverDragOffsetX = 0f
        cover.alpha = sharedContentAlpha
        cover.translationY = 0f
        cover.rotation = 0f
        cover.scaleX = 1f
        cover.scaleY = 1f
        coverIncoming.setImageBitmap(bmp)
        coverIncoming.visibility = View.VISIBLE
        coverIncoming.alpha = 1f
        coverIncoming.translationX = 0f
        coverIncoming.translationY = 0f
        coverIncoming.rotation = 0f
        coverIncoming.scaleX = 1f
        coverIncoming.scaleY = 1f

        if (isLand) {
            // 参考 YesPlayMusic 3.x 的卡片堆叠切换：
            // 下一首——旧封面从堆顶被抽向右下并淡出，新封面延迟出现后从下方弹起；
            // 上一首——新封面从右下飞回并压在最上层，旧封面下沉淡出。
            // 两封面均以中心为旋转 / 缩放轴。
            cover.translationX = 0f
            cover.pivotX = w / 2f
            cover.pivotY = h / 2f
            coverIncoming.pivotX = w / 2f
            coverIncoming.pivotY = h / 2f
            if (direction > 0) {
                // 旧封面在上层，新封面藏在下方
                cover.bringToFront()
                coverIncoming.alpha = 0f
                coverIncoming.translationX = 0f
                coverIncoming.translationY = 0f
                coverIncoming.rotation = 0f
                coverIncoming.scaleX = DECK_UNDER_SCALE
                coverIncoming.scaleY = DECK_UNDER_SCALE
            } else {
                // 新封面从右下飞回，位于最上层
                coverIncoming.bringToFront()
                coverIncoming.alpha = 0f
                coverIncoming.translationX = w * DECK_AWAY_X
                coverIncoming.translationY = w * DECK_AWAY_Y
                coverIncoming.rotation = DECK_AWAY_TURN
                coverIncoming.scaleX = 1f
                coverIncoming.scaleY = 1f
            }
        } else {
            // 竖屏：新封面从屏幕右侧滑入，旧封面同向左滑直至完全移出屏幕；旧封面保持在上层
            cover.translationX = startX
            coverIncoming.translationX = direction * w
            cover.bringToFront()
        }

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = when {
                isLand && direction > 0 -> DECK_NEXT_MS
                isLand -> DECK_PREV_MS
                else -> 420L
            }
            // 横屏按各自时间轴驱动新旧封面（曲线在计算中应用）；竖屏保持原缓动
            interpolator = if (isLand) LinearInterpolator() else emphasizedDecelerate()
            addUpdateListener {
                val p = it.animatedValue as Float
                if (isLand) {
                    if (direction > 0) applyDeckNext(w, p) else applyDeckPrev(w, p)
                } else {
                    // 旧封面从拖动偏移继续滑出（子视图左右留白），避免动画起始瞬间跳位
                    val target = -direction * (w + dp(20))
                    cover.translationX = startX + (target - startX) * p
                    coverIncoming.translationX = direction * w * (1f - p)
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (token != coverSwapToken) return
                    coverSwapAnimator = null
                    cover.setImageBitmap(bmp)
                    coverIncoming.visibility = View.GONE
                    coverIncoming.setImageDrawable(null)
                    resetCoverTransform()
                }
            })
        }
        coverSwapAnimator = anim
        anim.start()
    }

    /** 性能模式切歌：旧封面保持不动，新封面原地简单淡入，不做滑动/旋转/缩放。 */
    private fun startCoverFadeSwap(bmp: Bitmap, token: Int) {
        coverContainer.visibility = View.VISIBLE
        cover.visibility = View.VISIBLE
        cover.alpha = sharedContentAlpha
        coverIncoming.setImageBitmap(bmp)
        coverIncoming.visibility = View.VISIBLE
        coverIncoming.alpha = 0f
        coverIncoming.bringToFront()
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            interpolator = emphasizedDecelerate()
            addUpdateListener { coverIncoming.alpha = (it.animatedValue as Float) * sharedContentAlpha }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (token != coverSwapToken) return
                    coverSwapAnimator = null
                    cover.setImageBitmap(bmp)
                    coverIncoming.visibility = View.GONE
                    coverIncoming.setImageDrawable(null)
                    resetCoverTransform()
                }
            })
        }
        coverSwapAnimator = anim
        anim.start()
    }

    /**
     * 下一首：旧封面被抽向右下、逐渐倾斜并淡出（400ms）；
     * 新封面延迟到 40% 后从下方以 0.88 弹性放大到原尺寸并淡入（760ms）。
     * 旧封面始终在上层，两封面只在末段短暂重叠。
     */
    private fun applyDeckNext(w: Float, p: Float) {
        val awayX = w * DECK_AWAY_X
        val awayY = w * DECK_AWAY_Y
        // 旧封面（离场）：按自身 400ms 时间轴推进
        val outP = (p / DECK_NEXT_OUT_RATIO).coerceIn(0f, 1f)
        cover.alpha = 1f - ((outP - 0.3f) / 0.6f).coerceIn(0f, 1f)
        cover.translationX = awayX * outP
        cover.translationY = awayY * outP
        cover.rotation = DECK_AWAY_TURN * outP
        cover.scaleX = 1f
        cover.scaleY = 1f
        // 新封面（入场）：延迟出现，从下方弹起
        val inW = ((p - 0.4f) / 0.6f).coerceIn(0f, 1f)
        val spring = deckOvershoot.getInterpolation(inW)
        val s = DECK_UNDER_SCALE + (1f - DECK_UNDER_SCALE) * spring
        coverIncoming.scaleX = s
        coverIncoming.scaleY = s
        coverIncoming.alpha = easeOutCubic((inW / 0.35f).coerceIn(0f, 1f))
        coverIncoming.rotation = 0f
        coverIncoming.translationX = 0f
        coverIncoming.translationY = 0f
    }

    /**
     * 上一首：新封面从右下飞回堆顶并快速淡入（520/600）；
     * 旧封面下沉到 0.88 并淡出（10% 后开始，60% 前消失）。
     */
    private fun applyDeckPrev(w: Float, p: Float) {
        val awayX = w * DECK_AWAY_X
        val awayY = w * DECK_AWAY_Y
        // 旧封面（下沉）
        val outW = easeInCubic(((p - 0.1f) / 0.5f).coerceIn(0f, 1f))
        cover.scaleX = 1f - (1f - DECK_UNDER_SCALE) * outW
        cover.scaleY = 1f - (1f - DECK_UNDER_SCALE) * outW
        cover.alpha = 1f - outW
        cover.rotation = 0f
        cover.translationX = 0f
        cover.translationY = 0f
        // 新封面（飞回）：从右下弹回原位
        val f = (p / DECK_PREV_IN_RATIO).coerceIn(0f, 1f)
        val t = easeOutCubic(f)
        coverIncoming.translationX = awayX * (1f - t)
        coverIncoming.translationY = awayY * (1f - t)
        coverIncoming.rotation = DECK_AWAY_TURN * (1f - t)
        coverIncoming.scaleX = 1f
        coverIncoming.scaleY = 1f
        coverIncoming.alpha = easeOutCubic((f / 0.25f).coerceIn(0f, 1f))
    }

    private fun easeOutCubic(x: Float): Float {
        val t = 1f - x.coerceIn(0f, 1f)
        return 1f - t * t * t
    }

    private fun easeInCubic(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * t
    }

    private fun cancelCoverSwap() {
        coverSwapToken++
        coverSwapAnimator?.cancel()
        coverSwapAnimator = null
        coverDragOffsetX = 0f
        coverIncoming.visibility = View.GONE
        coverIncoming.setImageDrawable(null)
        resetCoverTransform()
    }

    private fun resetCoverTransform() {
        cover.alpha = sharedContentAlpha
        cover.translationX = 0f
        cover.translationY = 0f
        cover.rotation = 0f
        cover.scaleX = 1f
        cover.scaleY = 1f
        cover.pivotX = cover.width / 2f
        cover.pivotY = cover.height / 2f
        coverIncoming.alpha = 1f
        coverIncoming.translationX = 0f
        coverIncoming.translationY = 0f
        coverIncoming.rotation = 0f
        coverIncoming.scaleX = 1f
        coverIncoming.scaleY = 1f
        coverIncoming.pivotX = coverIncoming.width / 2f
        coverIncoming.pivotY = coverIncoming.height / 2f
    }

    private fun loadLyric(id: Long) {
        lyrics = emptyList()
        currentLyricIndex = -1
        lyricLoading = true
        buildLyricRows()
        updateLyricEmpty()
        // 命中内存缓存：旋转屏幕/重进播放页不再重复请求
        lyricCache.get(id)?.let {
            lyricLoading = false
            applyLyrics(it)
            return
        }
        Api.lyric(id) { r ->
            if (isFinishing || isDestroyed) return@lyric
            lyricLoading = false
            r.onSuccess {
                lyricCache.put(id, it)
                applyLyrics(it)
            }.onFailure {
                syncLyricVisibility()
            }
        }
    }

    private fun applyLyrics(list: List<LyricLine>) {
        lyrics = list
        buildLyricRows()
        applyTransFlags()
        syncLyricVisibility()
    }

    /** 整表构建歌词行（源码 lyrics.vue 同款结构：行=原文+译文，active 放大、其余缩小） */
    private fun buildLyricRows() {
        lyricScrollAnim?.cancel()
        lyricContainer.removeAllViews()
        lyricRows.clear()
        // 去掉首尾留白：首行贴顶、末行贴底（触顶/触底），横竖屏行为一致
        lyricContainer.setPadding(0, 0, 0, 0)
        currentLyricIndex = -1
        val density = resources.displayMetrics.density
        val padH = (18 * density).toInt()
        val padV = (12 * density).toInt()
        val mainColor = lyricMainColor
        // 译文与原文使用同一文字颜色，未选中时不再比原文暗
        val transColor = mainColor
        for (line in lyrics) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.VERTICAL
            row.gravity = Gravity.CENTER_HORIZONTAL
            row.setPadding(padH, padV, padH, padV)
            val lyricScale = if (Prefs.performanceMode) 1f else LYRIC_SCALE_INACTIVE
            row.scaleX = lyricScale
            row.scaleY = lyricScale
            val main = TextView(this)
            main.gravity = Gravity.CENTER
            main.maxLines = 2
            main.ellipsize = android.text.TextUtils.TruncateAt.END
            main.textSize = Prefs.lyricSize.toFloat()
            main.setTextColor(mainColor)
            main.alpha = LYRIC_MAIN_INACTIVE
            main.text = line.text
            val trans = TextView(this)
            trans.gravity = Gravity.CENTER
            trans.maxLines = 2
            trans.textSize = Prefs.lyricSize * 0.925f
            trans.setTextColor(transColor)
            trans.alpha = LYRIC_TRANS_INACTIVE
            row.addView(main, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(trans, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            val seekListener = View.OnClickListener {
                PlayerService.instance?.seekTo(line.time.toInt())
            }
            main.setOnClickListener(seekListener)
            trans.setOnClickListener(seekListener)
            // 行内空白（文字两侧）点击返回封面
            row.setOnClickListener { if (!isLand && lyricShown) toggleLyric() }
            lyricRows.add(row)
            lyricContainer.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    private val isLand: Boolean
        get() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    private fun updateLyricEmpty() {
        // 歌词模式下无歌词才提示；此时 lyricScroll 因无内容而 GONE，不能以它是否可见为判据
        val lyricMode = isLand || lyricShown
        lyricEmpty.visibility =
            if (lyricMode && !lyricLoading && lyrics.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun toggleLyric() {
        if (isLand) return
        // 动画期间忽略重复点击，避免中途反转造成跳变
        if (lyricTransition?.isRunning == true || lyricFadePending) return
        lyricShown = !lyricShown
        if (Prefs.performanceMode) {
            fadeLyricMode()
        } else if (lyricShown) {
            animateShowLyrics()
        } else {
            animateHideLyrics()
        }
    }

    private fun hasAuxLyric(): Boolean = lyrics.any { it.trans != null || it.roma != null }

    /** 竖屏：封面/歌词二选一；横屏：封面、歌词、进度同屏。无翻译/注音的歌曲隐藏"译" */
    private fun syncLyricVisibility() {
        // 若恰好在性能模式歌词淡入的等待间隙触发了同步（歌词回调/翻译切换），不能把内容留在 alpha=0。
        if (lyricFadePending) {
            lyricFadePending = false
            lyricFadeToken++
            (coverContainer.parent as? View)?.alpha = 1f
        }
        val hasAux = hasAuxLyric()
        lyricFadeToken++
        lyricTransition?.cancel()
        lyricTransition = null
        if (isLand) {
            coverContainer.visibility = View.VISIBLE
            cover.visibility = View.VISIBLE
            cover.alpha = sharedContentAlpha
            expandArtist()
            lyricScroll.visibility = if (lyrics.isNotEmpty()) View.VISIBLE else View.GONE
            lyricScroll.alpha = 1f
            lyricEmpty.alpha = 1f
            songName.visibility = View.VISIBLE
            songArtist.visibility = View.VISIBLE
            songName.alpha = sharedContentAlpha
            songArtist.alpha = sharedContentAlpha
            btnTrans.visibility = if (hasAux) View.VISIBLE else View.GONE
            btnTrans.alpha = 1f
            playerBottom.translationY = 0f
            updateLyricEmpty()
            applyLyricMargins()
            return
        }
        playerBottom.translationY = 0f
        cover.alpha = sharedContentAlpha
        lyricScroll.alpha = 1f
        lyricEmpty.alpha = 1f
        songName.alpha = sharedContentAlpha
        songArtist.alpha = sharedContentAlpha
        if (lyricShown) {
            cancelCoverSwap()
            captureArtistMetrics()
            coverContainer.visibility = View.GONE
            collapseArtist()
            setControlTopSpaceHeight(dp(6))
            lyricScroll.visibility = if (lyrics.isNotEmpty()) View.VISIBLE else View.GONE
            btnTrans.visibility = if (hasAux) View.VISIBLE else View.GONE
            btnTrans.alpha = 1f
            playerBottom.post { applyLyricMargins() }
        } else {
            coverContainer.visibility = View.VISIBLE
            expandArtist()
            if (controlSpacerFull <= 0) {
                controlSpacerFull = controlTopSpace?.height?.takeIf { it > 0 } ?: dp(18)
            }
            setControlTopSpaceHeight(controlSpacerFull)
            if (cover.width > 0) lastCoverSize = cover.width
            lyricScroll.visibility = View.GONE
            btnTrans.visibility = View.GONE
            btnTrans.alpha = 1f
            applyLyricMargins()
            playerBottom.post { captureArtistMetrics() }
        }
        updateLyricEmpty()
    }

    /**
     * 性能模式的封面↔歌词切换：不做控制区位移、作者行高度滚动与封面缩放，
     * 内容区先简单淡出，即时落到目标布局，再淡入。
     */
    private fun fadeLyricMode() {
        val content = coverContainer.parent as? View
        lyricTransition?.cancel()
        lyricTransition = null
        lyricFadePending = false
        cancelCoverSwap()
        captureArtistMetrics()
        if (content == null) {
            lyricFadeToken++
            syncLyricVisibility()
            return
        }
        val outToken = ++lyricFadeToken
        val outFrom = content.alpha.coerceIn(0f, 1f)
        val fadeOut = ValueAnimator.ofFloat(outFrom, 0f).apply {
            duration = 100L
            interpolator = linearInterpolator()
            addUpdateListener { content.alpha = it.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (outToken != lyricFadeToken) return
                    lyricTransition = null
                    // syncLyricVisibility 会把目标态一次落定（封面显隐、作者行收放、控制区贴底）。
                    syncLyricVisibility()
                    val inToken = ++lyricFadeToken
                    lyricFadePending = true
                    content.alpha = 0f
                    // 歌词页需要先给 ScrollView 让出底部控制区高度；此时刚改完 visibility，
                    // playerBottom 仍是旧的测量高度。先立即留足安全边距（避免任何一帧叠在歌词上），
                    // 等目标布局完成后改成精确高度，再等下一帧布局生效后才开始淡入。
                    setLyricBottomMargin(if (lyricShown) playerBottom.height else 0)
                    playerBottom.doOnNextLayout {
                        if (inToken != lyricFadeToken || !lyricFadePending) return@doOnNextLayout
                        setLyricBottomMargin(if (lyricShown) playerBottom.height else 0)
                        lyricScroll.postOnAnimation {
                            if (inToken != lyricFadeToken || !lyricFadePending) return@postOnAnimation
                            lyricFadePending = false
                            val fadeIn = ValueAnimator.ofFloat(0f, 1f).apply {
                                duration = 150L
                                interpolator = emphasizedDecelerate()
                                addUpdateListener { content.alpha = it.animatedValue as Float }
                                addListener(object : AnimatorListenerAdapter() {
                                    override fun onAnimationEnd(animation: Animator) {
                                        if (inToken != lyricFadeToken) return
                                        lyricTransition = null
                                        content.alpha = 1f
                                        // 兜底同步一次最终边距（正常此时已经由 layout 阶段写好）。
                                        applyLyricMargins()
                                    }
                                })
                            }
                            lyricTransition = fadeIn
                            fadeIn.start()
                        }
                    }
                }
            })
        }
        lyricTransition = fadeOut
        fadeOut.start()
    }

    private fun captureArtistMetrics() {
        // 反向动画过程中作者高度正在变化，此时捕获会把动画中间值当成完整高度
        if (lyricTransition?.isRunning == true) return
        if (artistScroll.height <= 0) return
        val lp = artistScroll.layoutParams as? ViewGroup.MarginLayoutParams
        artistFullViewHeight = artistScroll.height
        if (lp != null) {
            artistFullMarginTop = lp.topMargin
            artistFullMarginBottom = lp.bottomMargin
        }
        artistAreaFull = artistFullViewHeight + artistFullMarginTop + artistFullMarginBottom
    }

    private fun setArtistArea(viewHeight: Int, topMargin: Int, bottomMargin: Int) {
        val lp = artistScroll.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val h = viewHeight.coerceAtLeast(0)
        if (lp.height != h || lp.topMargin != topMargin || lp.bottomMargin != bottomMargin) {
            lp.height = h
            lp.topMargin = topMargin
            lp.bottomMargin = bottomMargin
            artistScroll.layoutParams = lp
        }
    }

    private fun collapseArtist() {
        setArtistArea(0, 0, 0)
        artistScroll.visibility = View.GONE
        artistScroll.alpha = 1f
        songArtist.alpha = sharedContentAlpha
    }

    private fun expandArtist() {
        val lp = artistScroll.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        lp.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        lp.topMargin = artistFullMarginTop
        lp.bottomMargin = artistFullMarginBottom
        artistScroll.layoutParams = lp
        artistScroll.visibility = View.VISIBLE
        artistScroll.alpha = 1f
        songArtist.alpha = sharedContentAlpha
    }

    /**
     * 反向动画结束时不要切回 WRAP_CONTENT：直接沿用动画中已经预留好的精确高度，
     * 避免最后一次重新测量造成控制区高度跳变。
     */
    private fun finishExpandArtist() {
        setArtistArea(artistFullViewHeight, artistFullMarginTop, artistFullMarginBottom)
        artistScroll.visibility = View.VISIBLE
        artistScroll.alpha = 1f
        songArtist.alpha = sharedContentAlpha
    }

    private fun topRowHeight(): Float = (songInfo.parent as? View)?.height?.toFloat() ?: 0f

    private fun nameAreaHeight(): Float {
        val v = songName.parent as? View ?: return 0f
        val lp = v.layoutParams as? ViewGroup.MarginLayoutParams
        return (v.height + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)).toFloat()
    }

    private fun rightButtonsHeight(): Float {
        val queue = findViewById<View>(R.id.btn_queue).height
        val add = findViewById<View>(R.id.btn_add_to_playlist).height
        return maxOf(queue, add, 0).toFloat()
    }

    /**
     * 封面 → 歌词：封面淡出、歌词淡入，仅作者行收起（歌名保留），
     * 控制区边下滑边缩短，最终贴到内容区底部；播放列表/添加歌单按钮仍在右侧。
     */
    private fun animateShowLyrics() {
        val parent = playerBottom.parent as? View
        if (parent == null || playerBottom.height <= 0 || topRowHeight() <= 0f) {
            syncLyricVisibility()
            return
        }
        cancelCoverSwap()
        captureArtistMetrics()
        if (artistAreaFull <= 0) {
            syncLyricVisibility()
            return
        }
        val artistViewFull = artistFullViewHeight.toFloat()
        val artistTopFull = artistFullMarginTop.toFloat()
        val artistBottomFull = artistFullMarginBottom.toFloat()
        val artistArea = artistAreaFull.toFloat()
        val nameArea = nameAreaHeight()
        val rightButtons = rightButtonsHeight()
        val spacerFull = (controlTopSpace?.height ?: 0).toFloat()
        controlSpacerFull = spacerFull.toInt()
        val spacerCompact = dp(6)
        val otherRows = (playerBottom.height - spacerFull - topRowHeight()).coerceAtLeast(0f)

        coverContainer.visibility = View.VISIBLE
        cover.visibility = View.VISIBLE
        cover.alpha = sharedContentAlpha
        if (cover.width > 0) lastCoverSize = cover.width
        artistScroll.visibility = View.VISIBLE
        artistScroll.alpha = 1f
        songName.alpha = sharedContentAlpha
        songArtist.alpha = sharedContentAlpha
        lyricScroll.visibility = if (lyrics.isNotEmpty()) View.VISIBLE else View.GONE
        lyricScroll.alpha = 0f
        lyricEmpty.visibility = if (lyrics.isEmpty() && !lyricLoading) View.VISIBLE else View.GONE
        lyricEmpty.alpha = 0f
        btnTrans.visibility = if (hasAuxLyric()) View.VISIBLE else View.GONE
        btnTrans.alpha = 0f

        val h1 = playerBottom.height.toFloat()
        val h2 = spacerCompact + maxOf(nameArea, rightButtons) + otherRows
        setLyricBottomMargin(h2.toInt())

        val containerH = parent.height.toFloat()
        val padTop = parent.paddingTop.toFloat()
        val padBottom = parent.paddingBottom.toFloat()
        val coverSize = cover.width.toFloat().coerceAtLeast(lastCoverSize.toFloat()).coerceAtLeast(0f)
        val l0 = playerBottom.top.toFloat()
        val e0 = l0 + h1
        val bottomEdge = containerH - padBottom

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380
            interpolator = emphasizedDecelerate()
            addUpdateListener {
                val p = it.animatedValue as Float
                val area = artistArea * (1f - p)
                val spacerH = spacerFull + (spacerCompact - spacerFull) * p
                setControlTopSpaceHeight(spacerH.toInt())
                setArtistArea(
                    (artistViewFull * (1f - p)).toInt(),
                    (artistTopFull * (1f - p)).toInt(),
                    (artistBottomFull * (1f - p)).toInt()
                )
                artistScroll.alpha = 1f - p
                songArtist.alpha = 1f - p
                val h = spacerH + maxOf(nameArea + area, rightButtons) + otherRows
                val edge = e0 + (bottomEdge - e0) * p
                val layoutTop = padTop +
                    ((containerH - padTop - padBottom - h - coverSize) / 2f).coerceAtLeast(0f) +
                    coverSize
                playerBottom.translationY = (edge - h) - layoutTop
                cover.alpha = 1f - p
                lyricScroll.alpha = p
                lyricEmpty.alpha = p
                btnTrans.alpha = p
                playerBottom.requestLayout()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    lyricTransition = null
                    coverContainer.visibility = View.GONE
                    cover.alpha = sharedContentAlpha
                    collapseArtist()
                    setControlTopSpaceHeight(spacerCompact)
                    playerBottom.translationY = 0f
                    lyricScroll.alpha = 1f
                    lyricEmpty.alpha = 1f
                    btnTrans.alpha = 1f
                    updateLyricEmpty()
                    playerBottom.post { applyLyricMargins() }
                }
            })
        }
        lyricTransition = anim
        anim.start()
    }

    /** 歌词 → 封面：反向动画，作者行展开，控制区回到封面正下方 */
    private fun animateHideLyrics() {
        val parent = playerBottom.parent as? View
        if (parent == null || artistAreaFull <= 0 || topRowHeight() <= 0f) {
            syncLyricVisibility()
            return
        }
        // 当前处于歌词终态：只收起了作者行
        val h2 = playerBottom.height.toFloat()
        val nameArea = nameAreaHeight()
        val rightButtons = rightButtonsHeight()
        val spacerCompact = (controlTopSpace?.height ?: 0).toFloat()
        val spacerFull = (if (controlSpacerFull > 0) controlSpacerFull else dp(18)).toFloat()
        controlSpacerFull = spacerFull.toInt()
        val otherRows = (h2 - spacerCompact - topRowHeight()).coerceAtLeast(0f)
        val h1 = spacerFull + maxOf(nameArea + artistAreaFull, rightButtons) + otherRows
        val containerH = parent.height.toFloat()
        val padTop = parent.paddingTop.toFloat()
        val padBottom = parent.paddingBottom.toFloat()
        val coverSize = (if (cover.width > 0) cover.width else lastCoverSize).toFloat().coerceAtLeast(0f)
        val l0 = padTop +
            ((containerH - padTop - padBottom - h1 - coverSize) / 2f).coerceAtLeast(0f) + coverSize
        val e0 = l0 + h1
        val bottomEdge = containerH - padBottom
        val layoutTop2 = padTop +
            ((containerH - padTop - padBottom - h2 - coverSize) / 2f).coerceAtLeast(0f) + coverSize

        coverContainer.visibility = View.VISIBLE
        cover.visibility = View.VISIBLE
        cover.alpha = 0f
        artistScroll.visibility = View.VISIBLE
        setArtistArea(0, 0, 0)
        artistScroll.alpha = 0f
        songName.alpha = sharedContentAlpha
        songArtist.alpha = 0f
        lyricScroll.alpha = 1f
        lyricEmpty.alpha = 1f
        if (btnTrans.visibility == View.VISIBLE) btnTrans.alpha = 1f
        playerBottom.translationY = (bottomEdge - h2) - layoutTop2

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380
            interpolator = emphasizedDecelerate()
            addUpdateListener {
                val p = it.animatedValue as Float
                val area = artistAreaFull * p
                val spacerH = spacerCompact + (spacerFull - spacerCompact) * p
                setControlTopSpaceHeight(spacerH.toInt())
                setArtistArea(
                    (artistFullViewHeight * p).toInt(),
                    (artistFullMarginTop * p).toInt(),
                    (artistFullMarginBottom * p).toInt()
                )
                artistScroll.alpha = p
                songArtist.alpha = p
                val h = spacerH + maxOf(nameArea + area, rightButtons) + otherRows
                val edge = bottomEdge + (e0 - bottomEdge) * p
                val layoutTop = padTop +
                    ((containerH - padTop - padBottom - h - coverSize) / 2f).coerceAtLeast(0f) +
                    coverSize
                playerBottom.translationY = (edge - h) - layoutTop
                cover.alpha = p
                lyricScroll.alpha = 1f - p
                lyricEmpty.alpha = 1f - p
                btnTrans.alpha = 1f - p
                playerBottom.requestLayout()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    lyricTransition = null
                    playerBottom.translationY = 0f
                    cover.alpha = sharedContentAlpha
                    finishExpandArtist()
                    setControlTopSpaceHeight(spacerFull.toInt())
                    lyricScroll.visibility = View.GONE
                    lyricScroll.alpha = 1f
                    lyricEmpty.visibility = View.GONE
                    lyricEmpty.alpha = 1f
                    btnTrans.visibility = View.GONE
                    btnTrans.alpha = 1f
                    setLyricBottomMargin(0)
                    playerBottom.post { applyLyricMargins() }
                }
            })
        }
        lyricTransition = anim
        anim.start()
    }

    /**
     * 竖屏播放页把控制区移到了封面正下方，歌词因此需要让出底部控制区的高度，
     * 否则最后几行会滚到按钮下面。
     */
    private fun setupLyricArea() {
        playerBottom.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!isLand && !lyricShown && lyricTransition?.isRunning != true) {
                captureArtistMetrics()
                controlTopSpace?.height?.takeIf { it > 0 }?.let { controlSpacerFull = it }
                if (cover.width > 0) lastCoverSize = cover.width
            }
            applyLyricMargins()
        }
    }

    private fun applyLyricMargins() {
        if (isLand) return
        // 动画期间由动画自行控制；结束/直接切态时再落到最终值
        if (lyricTransition?.isRunning == true) return
        val margin = if (lyricShown) playerBottom.height else 0
        bindBottomMargin(lyricScroll, margin)
        bindBottomMargin(lyricEmpty, margin)
    }

    private fun setLyricBottomMargin(margin: Int) {
        bindBottomMargin(lyricScroll, margin)
        bindBottomMargin(lyricEmpty, margin)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /**
     * 固定进度条起止位置：时间文案按同一字号测量「00:00」与三位分钟「000:00」中较宽的宽度定宽，
     * 起点（当前时间右对齐）与终点（总时长左对齐）不再随数字位数变化而移动。
     */
    private fun pinTimeLabelWidth() {
        val paint = android.text.TextPaint(timeCurrent.paint)
        val width = maxOf(paint.measureText("00:00"), paint.measureText("000:00")).toInt() + dp(2)
        for (v in arrayOf(timeCurrent, timeTotal)) {
            val lp = v.layoutParams
            if (lp.width != width) {
                lp.width = width
                v.layoutParams = lp
            }
            v.maxLines = 1
        }
        timeCurrent.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        timeTotal.gravity = Gravity.START or Gravity.CENTER_VERTICAL
    }

    private fun setControlTopSpaceHeight(height: Int) {
        val v = controlTopSpace ?: return
        val lp = v.layoutParams
        val h = height.coerceAtLeast(0)
        if (lp.height != h) {
            lp.height = h
            v.layoutParams = lp
        }
    }

    private fun bindBottomMargin(v: View, margin: Int) {
        val lp = v.layoutParams as? android.view.ViewGroup.MarginLayoutParams ?: return
        if (lp.bottomMargin == margin) return
        lp.bottomMargin = margin
        v.layoutParams = lp
    }

    /** 日语歌：翻译与注音二选一；非日语歌：直接切换中文翻译显示 */
    private fun onTransClick() {
        val hasTrans = lyrics.any { it.trans != null }
        val hasRoma = lyrics.any { it.roma != null }
        if (!hasRoma) {
            if (!hasTrans) return
            Prefs.auxMode =
                if (Prefs.auxMode == Prefs.AUX_TRANS) Prefs.AUX_NONE else Prefs.AUX_TRANS
            applyTransFlags()
            return
        }

        val modes = ArrayList<Int>(3)
        val labels = ArrayList<String>(3)
        modes.add(Prefs.AUX_NONE)
        labels.add(getString(R.string.opt_none))
        if (hasTrans) {
            modes.add(Prefs.AUX_TRANS)
            labels.add(getString(R.string.opt_trans))
        }
        if (hasRoma) {
            modes.add(Prefs.AUX_ROMA)
            labels.add(getString(R.string.opt_roma))
        }
        if (labels.size <= 1) return

        val current = modes.indexOf(Prefs.auxMode).coerceAtLeast(0)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.trans_dialog_title)
            .setSingleChoiceItems(labels.toTypedArray(), current) { dialog, which ->
                Prefs.auxMode = modes[which]
                applyTransFlags()
                dialog.dismiss()
            }
            .show()
        ThemeAccent.applyDialog(dialog, this)
    }

    private fun applyTransFlags() {
        val mode = Prefs.auxMode
        for (i in lyrics.indices) {
            val line = lyrics[i]
            val row = lyricRows.getOrNull(i) ?: continue
            val trans = row.getChildAt(1) as TextView
            val text = when (mode) {
                Prefs.AUX_TRANS -> line.trans
                Prefs.AUX_ROMA -> line.roma
                else -> null
            }
            if (text.isNullOrEmpty()) {
                trans.visibility = View.GONE
            } else {
                trans.visibility = View.VISIBLE
                trans.text = text
            }
        }
        updateTransBtn()
    }

    private fun updateTransBtn() {
        val hasTrans = lyrics.any { it.trans != null }
        val hasRoma = lyrics.any { it.roma != null }
        val on = when (Prefs.auxMode) {
            Prefs.AUX_TRANS -> hasTrans
            Prefs.AUX_ROMA -> hasRoma
            else -> false
        }
        btnTrans.alpha = if (on) 1f else 0.45f
    }

    private fun toggleLike() {
        val s = PlayerService.instance ?: return
        val song = s.currentSong ?: return
        if (!Prefs.loggedIn) {
            Toast.makeText(this, R.string.not_logged_in, Toast.LENGTH_SHORT).show()
            return
        }
        val now = !LikedStore.contains(song.id)
        Api.like(song.id, now) { r ->
            if (r.isSuccess) {
                LikedStore.setLiked(song.id, now)
                // 同步桌面小组件的红心状态
                PlayerWidget.update(this)
                // 回调期间可能已切歌/退出，只有仍展示这首歌时才更新按钮状态
                val s2 = PlayerService.instance
                if (!isFinishing && !isDestroyed && s2?.currentSong?.id == song.id) {
                    btnLike.setImageResource(if (now) R.drawable.ic_heart_filled else R.drawable.ic_heart)
                    bounce(btnLike)
                }
            } else {
                Toast.makeText(this, r.exceptionOrNull()?.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ---------- 封面下载 ----------

    private var pendingCoverSong: Song? = null

    private fun promptDownloadCover() {
        val song = PlayerService.instance?.currentSong ?: return
        // 长按手势反馈：识别成功即轻震一次，提示长按已生效
        cover.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (song.cover.isNullOrEmpty()) {
            Toast.makeText(this, R.string.no_cover, Toast.LENGTH_SHORT).show()
            return
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.download_cover)
            .setMessage(R.string.download_cover_message)
            .setPositiveButton(R.string.download) { _, _ -> startCoverDownload(song) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        // 与进度条、当前歌词行共用封面取色，取色失败时回落自定义主题色
        val dialogAccent = if (coverAccentColor != 0) coverAccentColor else ThemeAccent.primary(this)
        ThemeAccent.applyDialog(dialog, this, dialogAccent)
    }

    private fun startCoverDownload(song: Song) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingCoverSong = song
            ActivityCompat.requestPermissions(
                this, arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_WRITE_STORAGE
            )
            return
        }
        ImageLoader.bitmap(song.cover, 1200) { bmp ->
            if (bmp == null) {
                runOnUiThread {
                    if (!isFinishing) {
                        Toast.makeText(this, R.string.cover_save_failed, Toast.LENGTH_SHORT).show()
                    }
                }
                return@bitmap
            }
            runOnUiThread { if (!isFinishing) saveCoverBitmap(bmp, song.id) }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_WRITE_STORAGE) {
            val song = pendingCoverSong
            pendingCoverSong = null
            if (song != null && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                startCoverDownload(song)
            }
        }
    }

    private fun saveCoverBitmap(bmp: Bitmap, songId: Long) {
        Thread {
            val name = "SlideMusic_${songId}_${System.currentTimeMillis()}.jpg"
            var ok = false
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(
                            MediaStore.Images.Media.RELATIVE_PATH,
                            Environment.DIRECTORY_PICTURES + "/SlideMusic"
                        )
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val uri = contentResolver.insert(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                    )
                    if (uri != null) {
                        contentResolver.openOutputStream(uri)?.use {
                            bmp.compress(Bitmap.CompressFormat.JPEG, 95, it)
                        }
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        contentResolver.update(uri, values, null, null)
                        ok = true
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val dir = java.io.File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                        "SlideMusic",
                    )
                    if (dir.exists() || dir.mkdirs()) {
                        java.io.FileOutputStream(java.io.File(dir, name)).use {
                            bmp.compress(Bitmap.CompressFormat.JPEG, 95, it)
                        }
                        ok = true
                    }
                }
            } catch (_: Exception) {
            }
            runOnUiThread {
                if (!isFinishing) {
                    Toast.makeText(
                        this,
                        if (ok) R.string.cover_saved else R.string.cover_save_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }.start()
    }

    /** 播放列表面板：包含当前歌曲，按真实播放顺序展示，当前歌曲用封面取色强调 */
    private fun showQueue() {
        val s = PlayerService.instance ?: return
        val entries = s.queueWindow(1, 8)
        if (entries.isEmpty()) return
        val labels = entries.map { "${it.song.name} - ${it.song.artists}" }
        // 与进度条、当前歌词行使用同一封面取色；取色未完成/失败时 coverAccentColor 已回落主题色
        val activeColor = if (coverAccentColor != 0) coverAccentColor else ThemeAccent.primary(this)
        val normalColor = com.google.android.material.color.MaterialColors.getColor(
            btnQueue, com.google.android.material.R.attr.colorOnSurface, 0
        )
        val adapter = object : android.widget.ArrayAdapter<String>(
            this, android.R.layout.simple_list_item_1, labels
        ) {
            override fun getView(
                position: Int,
                convertView: View?,
                parent: android.view.ViewGroup,
            ): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(if (entries[position].current) activeColor else normalColor)
                return v
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.player_queue)
            .setAdapter(adapter) { _, which ->
                PlayerService.instance?.playAt(entries[which].index)
            }
            .show()
    }

    /** 加号：列出我的自建歌单，并支持先新建再把当前歌曲加入 */
    private fun showAddToPlaylist() {
        val song = PlayerService.instance?.currentSong ?: return
        if (!Prefs.loggedIn) {
            Toast.makeText(this, R.string.not_logged_in, Toast.LENGTH_SHORT).show()
            return
        }
        Api.myCreatedPlaylists { r ->
            if (isFinishing || isDestroyed) return@myCreatedPlaylists
            if (r.isFailure) {
                Toast.makeText(this, r.exceptionOrNull()?.message, Toast.LENGTH_SHORT).show()
                return@myCreatedPlaylists
            }
            val list = r.getOrNull().orEmpty()
            val labels = ArrayList<String>(list.size + 1)
            labels.add(getString(R.string.playlist_create_new))
            for (p in list) labels.add(p.name)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.add_to_playlist)
                .setItems(labels.toTypedArray()) { _, which ->
                    if (which == 0) showCreatePlaylist(song)
                    else addToPlaylist(list[which - 1].id, song)
                }
                .show()
        }
    }

    private fun showCreatePlaylist(song: Song) {
        val input = EditText(this).apply {
            hint = getString(R.string.playlist_name_hint)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = android.widget.FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.playlist_create_new)
            .setView(container)
            .setPositiveButton(R.string.playlist_create) { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    Toast.makeText(this, R.string.playlist_name_empty, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Api.createPlaylist(name) { r ->
                    if (isFinishing || isDestroyed) return@createPlaylist
                    r.onSuccess { id -> addToPlaylist(id, song) }
                        .onFailure {
                            Toast.makeText(this, R.string.playlist_create_failed, Toast.LENGTH_SHORT).show()
                        }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        // 弹窗内输入框、光标与取消/确定按钮统一使用当前歌曲封面取色（与进度条一致）
        val dialogAccent = if (coverAccentColor != 0) coverAccentColor else ThemeAccent.primary(this)
        ThemeAccent.applyDialog(dialog, this, dialogAccent)
    }

    private fun addToPlaylist(pid: Long, song: Song) {
        Api.addSongToPlaylist(pid, song.id) { r ->
            if (isFinishing || isDestroyed) return@addSongToPlaylist
            Toast.makeText(
                this,
                if (r.isSuccess) R.string.playlist_added else R.string.playlist_add_failed,
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun updateModeIcon(mode: Int) {
        btnMode.setImageResource(
            when (mode) {
                PlayerService.MODE_LOOP_ONE -> R.drawable.ic_repeat_one
                PlayerService.MODE_SHUFFLE -> R.drawable.ic_shuffle
                else -> R.drawable.ic_repeat
            }
        )
    }

    // ---------- Listener ----------

    override fun onSongChanged(song: Song?) {
        val dir = if (pendingCoverDir != 0) pendingCoverDir else 1
        pendingCoverDir = 0
        runOnUiThread { bindSong(song, animateCover = true, direction = dir) }
    }

    private fun requestSongStep(direction: Int) {
        pendingCoverDir = direction
        cover.postDelayed({ pendingCoverDir = 0 }, 1500)
        if (direction > 0) {
            PlayerService.instance?.next()
        } else {
            PlayerService.instance?.prev()
        }
    }

    override fun onPlayStateChanged(playing: Boolean) {
        runOnUiThread {
            setPlayIcon(playing, animate = true)
            if (!playing) PlayerService.instance?.let { syncPlaybackPosition(it) }
        }
    }

    /** M3 图标切换：先 90ms 加速淡出，换图后 180ms 减速淡入 */
    private fun setPlayIcon(playing: Boolean, animate: Boolean) {
        if (playIconState == playing) return
        playIconState = playing
        val res = if (playing) R.drawable.ic_pause else R.drawable.ic_play
        btnPlay.animate().cancel()
        if (!animate) {
            btnPlay.setImageResource(res)
            btnPlay.alpha = sharedContentAlpha
            return
        }
        btnPlay.animate().alpha(0f).setDuration(90)
            .setInterpolator(emphasizedAccelerate())
            .withEndAction {
                btnPlay.setImageResource(res)
                btnPlay.animate().alpha(sharedContentAlpha).setDuration(180)
                    .setInterpolator(emphasizedDecelerate()).start()
            }.start()
    }

    /** M3 按压反馈：控件自 0.82 缩放回弹到原尺寸 */
    private fun bounce(v: View) {
        v.animate().cancel()
        if (Prefs.performanceMode) {
            // 性能模式不做缩放回弹，改为一次轻量透明度脉冲。
            val endAlpha = if (v === btnLike || v === btnMode) 1f else v.alpha
            v.animate()
                .alpha(endAlpha * 0.55f)
                .setDuration(70L)
                .withEndAction {
                    v.animate().alpha(endAlpha).setDuration(130L).start()
                }
                .start()
            return
        }
        v.scaleX = 0.82f
        v.scaleY = 0.82f
        v.animate().scaleX(1f).scaleY(1f).setDuration(250)
            .setInterpolator(emphasizedDecelerate()).start()
    }

    override fun onProgress(positionMs: Int, durationMs: Int) {
        runOnUiThread {
            if (userSeeking) return@runOnUiThread
            timeCurrent.text = formatTime(positionMs.toLong())
            if (durationMs > 0) {
                val max = seek.max.coerceAtLeast(1)
                val target = (positionMs.toLong() * max / durationMs).toInt().coerceIn(0, max)
                animateSeek(target)
            }
            // 自动起播不一定回调 onPlayStateChanged，随进度兜底同步图标
            PlayerService.instance?.let { if (it.playing != playIconState) setPlayIcon(it.playing, false) }
            // 横屏歌词常显，同样需要追踪高亮
            if (lyricShown || isLand) updateLyricPosition(positionMs)
        }
    }

    /** 进度条连贯前进：在两次 500ms 进度回调之间做线性补间，避免"一节一节"的段落感 */
    private fun animateSeek(target: Int) {
        val from = seek.progress
        if (from == target) return
        seekAnim?.cancel()
        if (Prefs.performanceMode) {
            // 性能模式不做 500ms 连续进度补间，直接落到最新进度。
            seekAnim = null
            seek.setProgressCompat(target, false)
            return
        }
        seekAnim = ValueAnimator.ofInt(from, target).apply {
            duration = 500
            interpolator = linearInterpolator()
            addUpdateListener { seek.setProgressCompat(it.animatedValue as Int, false) }
            start()
        }
    }

    private fun updateLyricPosition(pos: Int) {
        if (lyrics.isEmpty()) return
        var lo = 0
        var hi = lyrics.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (lyrics[mid].time <= pos) {
                idx = mid
                lo = mid + 1
            } else hi = mid - 1
        }
        if (idx != currentLyricIndex) {
            val prev = currentLyricIndex
            currentLyricIndex = idx
            setLineActive(prev, false)
            setLineActive(idx, true)
            scrollToLine(idx)
        }
    }

    /**
     * 高亮：内容缩放 0.95→1.05，原文与译文使用同一亮度（0.28→0.98），
     * 时长 350ms、cubic-bezier(0.25,0.46,0.45,0.94)，保证缩放过渡连贯。
     * 颜色渐变沿用自定义主题色强调，与缩放/透明度同一动画同步。
     */
    private fun setLineActive(idx: Int, active: Boolean) {
        val row = lyricRows.getOrNull(idx) ?: return
        animateLyricRow(row, active)
    }

    private fun animateLyricRow(row: LinearLayout, active: Boolean) {
        val main = row.getChildAt(0) as? TextView ?: return
        val trans = row.getChildAt(1) as? TextView
        // 同一行被连续触发时（快速切歌/拖动进度）先取消上一次动画
        (row.getTag(R.id.tag_lyric_anim) as? ValueAnimator)?.cancel()

        val scaleFrom = row.scaleX
        val scaleTo = if (active) LYRIC_SCALE_ACTIVE else LYRIC_SCALE_INACTIVE
        val mainAlphaFrom = main.alpha
        val mainAlphaTo = if (active) LYRIC_MAIN_ACTIVE else LYRIC_MAIN_INACTIVE
        val transAlphaFrom = trans?.alpha ?: 0f
        val transAlphaTo = if (active) LYRIC_TRANS_ACTIVE else LYRIC_TRANS_INACTIVE
        val mainFrom = main.currentTextColor
        val transFrom = trans?.currentTextColor ?: 0
        val evaluator = ArgbEvaluator()
        val perf = Prefs.performanceMode
        if (perf) {
            row.scaleX = 1f
            row.scaleY = 1f
        }

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = LYRIC_ANIM_MS
            interpolator = lyricInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                if (!perf) {
                    val scale = scaleFrom + (scaleTo - scaleFrom) * f
                    row.scaleX = scale
                    row.scaleY = scale
                }
                main.alpha = mainAlphaFrom + (mainAlphaTo - mainAlphaFrom) * f
                trans?.alpha = transAlphaFrom + (transAlphaTo - transAlphaFrom) * f
                // 目标色每帧重新读取：封面取色可能在动画过程中才到达（如重启后第一句歌词），
                // 若沿用动画开始时的旧主题色，本行会一直停留在主题色上
                val target = if (active) coverAccentColor else lyricMainColor
                main.setTextColor(evaluator.evaluate(f, mainFrom, target) as Int)
                if (trans != null) {
                    trans.setTextColor(evaluator.evaluate(f, transFrom, target) as Int)
                }
            }
        }
        row.setTag(R.id.tag_lyric_anim, anim)
        anim.start()
    }

    /** 当前行滚动到视口中央；目标限制在 [0, 最大可滚距离]，横竖屏一致的触顶/触底行为 */
    private fun scrollToLine(idx: Int) {
        val row = lyricRows.getOrNull(idx) ?: return
        if (lyricScroll.height <= 0 || lyricContainer.height <= 0) return
        val target = row.top + row.height / 2 - lyricScroll.height / 2
        val maxScroll = (lyricContainer.height - lyricScroll.height).coerceAtLeast(0)
        val clamped = target.coerceIn(0, maxScroll)
        val from = lyricScroll.scrollY
        if (Math.abs(clamped - from) < 2) return
        lyricScrollAnim?.cancel()
        lyricScrollAnim = null
        // 歌词自动滚动是阅读定位所必需的动效：即使开启性能模式也保留正常滚动。
        lyricScrollAnim = ValueAnimator.ofInt(from, clamped).apply {
            // 距离越远时长略长，避免长段跳转显得突兀
            duration = LyricMotion.scrollDuration(clamped - from, row.height)
            interpolator = lyricInterpolator()
            addUpdateListener { lyricScroll.scrollTo(0, it.animatedValue as Int) }
            start()
        }
    }

    /** 官方歌词内容过渡曲线：cubic-bezier(0.25,0.46,0.45,0.94) */
    private fun lyricInterpolator(): Interpolator =
        PathInterpolatorCompat.create(0.25f, 0.46f, 0.45f, 0.94f)

    /** 线性插值（匀速，用于进度条连贯补间） */
    private fun linearInterpolator(): Interpolator =
        PathInterpolatorCompat.create(0f, 0f, 1f, 1f)

    /** M3 Emphasized decelerate（长时动效入场曲线） */
    private fun emphasizedDecelerate(): Interpolator =
        PathInterpolatorCompat.create(0.05f, 0.7f, 0.1f, 1f)

    /** M3 Emphasized accelerate（长时动效退场曲线） */
    private fun emphasizedAccelerate(): Interpolator =
        PathInterpolatorCompat.create(0.3f, 0f, 0.8f, 0.15f)

    private fun themeColor(attr: Int): Int {
        val tv = TypedValue()
        theme.resolveAttribute(attr, tv, true)
        return tv.data
    }

    private fun formatTime(ms: Long): String {
        val total = ms / 1000
        return String.format("%02d:%02d", total / 60, total % 60)
    }
}
