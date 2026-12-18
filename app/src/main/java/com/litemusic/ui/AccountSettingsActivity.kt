package com.litemusic.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.litemusic.Api
import com.litemusic.ImageLoader
import com.litemusic.Prefs
import com.litemusic.R
import com.litemusic.vipLabelRes

/**
 * 账号设置：登录设备、VIP 充值和退出登录统一收拢在这里。
 * 设置页账号卡只保留“账号设置”入口，不再直接展示退出按钮。
 */
class AccountSettingsActivity : BaseActivity() {

    private lateinit var logoutRow: View
    private lateinit var logoutLabel: TextView
    private lateinit var logoutProgress: ProgressBar
    private var loggingOut = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_account_settings)

        findViewById<ImageButton>(R.id.btn_back).setOnClickListener { finish() }
        logoutRow = findViewById(R.id.row_logout)
        logoutLabel = findViewById(R.id.logout_label)
        logoutProgress = findViewById(R.id.logout_progress)

        findViewById<View>(R.id.row_login_devices).setOnClickListener {
            startActivity(Intent(this, LoginDevicesActivity::class.java))
        }
        findViewById<View>(R.id.row_vip_recharge).setOnClickListener {
            startActivity(Intent(this, VipRechargeActivity::class.java))
        }
        logoutRow.setOnClickListener { confirmLogout() }
    }

    override fun onResume() {
        super.onResume()
        // 从 VIP 充值页返回时会员状态可能已经变化，每次回到本页都重新读取本地资料。
        if (!Prefs.loggedIn) {
            if (!loggingOut) finish()
            return
        }
        bindAccount()
    }

    private fun bindAccount() {
        findViewById<TextView>(R.id.account_settings_nickname).text =
            Prefs.nickname.ifEmpty { getString(R.string.user_default) }
        findViewById<TextView>(R.id.account_settings_status).text =
            getString(vipLabelRes(Prefs.vipType))
        val avatar = findViewById<ImageView>(R.id.account_settings_avatar)
        if (Prefs.avatar.isBlank()) {
            avatar.setImageResource(R.drawable.ic_person)
        } else {
            ImageLoader.load(avatar, Prefs.avatar, 160)
        }
    }

    private fun confirmLogout() {
        if (loggingOut) return
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.logout_confirm_title)
            .setMessage(R.string.logout_confirm_message)
            .setPositiveButton(R.string.logout) { _, _ -> performLogout() }
            .setNegativeButton(R.string.cancel, null)
            .show()
        ThemeAccent.applyDialog(dialog, this)
    }

    private fun performLogout() {
        if (loggingOut) return
        loggingOut = true
        logoutRow.isEnabled = false
        logoutRow.alpha = 0.55f
        logoutLabel.setText(R.string.logout_working)
        logoutProgress.visibility = View.VISIBLE
        Api.logout {
            // Api.logout 无论服务端是否可达都会清掉本地登录态；回调在主线程。
            if (isFinishing || isDestroyed) return@logout
            loggingOut = false
            Toast.makeText(this, R.string.logout_done, Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
