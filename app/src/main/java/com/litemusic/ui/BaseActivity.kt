package com.litemusic.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.litemusic.Prefs
import com.litemusic.R

/**
 * 所有页面的基类，统一处理「全屏模式」。
 *
 * 开启全屏模式后，**只要是横屏，任意页面**（主页、歌单、歌手、设置、登录…）都隐藏系统状态栏；
 * 竖屏或关闭开关时恢复。屏幕旋转会重建 Activity，因此在 onResume 重新判断即可。
 */
open class BaseActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyWindowMotionMode()
    }

    override fun onResume() {
        super.onResume()
        applyFullscreenMode()
        // 从设置页返回时性能模式可能刚切换，已有 Activity 的窗口过渡也要同步更新。
        applyWindowMotionMode()
        // 已挂接的列表也要按最新性能模式关闭/恢复默认条目动画；之后新增的列表由注入器处理。
        ThemeInjector.applyMotionMode(window.decorView)
    }

    /**
     * 性能模式只保留透明度淡入淡出；普通模式继续使用主题里的 M3 Fade through。
     * 同时覆盖窗口默认动画与手动 startActivity/finish 的过渡，保证所有页面一致。
     */
    protected fun applyWindowMotionMode() {
        window.setWindowAnimations(
            if (Prefs.performanceMode) R.style.Animation_LiteMusic_FadeOnly
            else R.style.Animation_LiteMusic_Activity
        )
    }

    private fun applyPerformanceTransition() {
        if (!Prefs.performanceMode) return
        @Suppress("DEPRECATION")
        overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
    }

    override fun startActivity(intent: Intent) {
        super.startActivity(intent)
        applyPerformanceTransition()
    }

    override fun startActivity(intent: Intent, options: Bundle?) {
        super.startActivity(intent, options)
        applyPerformanceTransition()
    }

    override fun finish() {
        super.finish()
        applyPerformanceTransition()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        // 弹窗关闭后系统会恢复状态栏，而窗口标记不一定变，这里统一重设一次
        applyFullscreenMode()
    }

    /** 按「全屏模式开关 + 当前是否横屏」隐藏或恢复系统状态栏 */
    protected fun applyFullscreenMode() {
        val fullscreen = Prefs.playerFullscreen &&
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (Build.VERSION.SDK_INT < 21) {
            // Android 4.x 没有 WindowInsetsController：窗口标记 + systemUiVisibility 双重控制
            if (fullscreen) {
                window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            }
            window.decorView.systemUiVisibility =
                if (fullscreen) View.SYSTEM_UI_FLAG_FULLSCREEN else View.SYSTEM_UI_FLAG_VISIBLE
        } else {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (fullscreen) {
                controller.hide(WindowInsetsCompat.Type.statusBars())
            } else {
                controller.show(WindowInsetsCompat.Type.statusBars())
            }
        }
    }
}
