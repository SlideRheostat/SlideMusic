package com.litemusic.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.litemusic.Api
import com.litemusic.Prefs
import com.litemusic.R
import com.litemusic.VIP_TYPE_MUSIC_PACKAGE
import com.litemusic.VIP_TYPE_RED
import com.litemusic.VIP_TYPE_SVIP
import com.litemusic.VipMembership
import com.litemusic.VipPurchaseLinks
import com.litemusic.vipLabelRes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * VIP 充值：展示黑胶 VIP / 黑胶 SVIP 两档，分别跳转网易云音乐官方购买页。
 *
 * 官方支付依赖内嵌网易支付 SDK + RN 收银台，纯协议客户端无法安全完成真实扣款；
 * 因此这里只做档位展示、官方页面跳转和返回后的会员状态刷新，不收集支付信息、不代收款项。
 */
class VipRechargeActivity : BaseActivity() {

    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private var membership = VipMembership(0)
    private var requestGeneration = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_vip_recharge)

        statusTitle = findViewById(R.id.vip_status_title)
        statusDetail = findViewById(R.id.vip_status_detail)
        findViewById<ImageButton>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<android.view.View>(R.id.btn_buy_vip).setOnClickListener {
            openOfficialPage(VipPurchaseLinks.VIP)
        }
        findViewById<android.view.View>(R.id.btn_buy_svip).setOnClickListener {
            showSvipPurchaseTip()
        }
        membership = VipMembership.fromProfileVipType(Prefs.vipType)
        renderStatus(synced = false)
    }

    override fun onResume() {
        super.onResume()
        // 用户从官方购买页返回时会再次触发 onResume，此时刷新会员状态。
        loadMembership()
    }

    private fun loadMembership() {
        if (!Prefs.loggedIn) {
            renderStatus(synced = false)
            return
        }
        val generation = ++requestGeneration
        statusDetail.setText(R.string.vip_status_loading)
        Api.vipMembership { result ->
            if (isFinishing || isDestroyed || generation != requestGeneration) return@vipMembership
            result.onSuccess { latest ->
                membership = latest
                syncProfileVipType(latest)
                renderStatus(synced = true)
            }.onFailure {
                // 网络或风控失败时保留本地资料中的会员标识，不把它误判成未开通。
                renderStatus(synced = false)
            }
        }
    }

    private fun syncProfileVipType(latest: VipMembership) {
        Prefs.vipType = when {
            latest.level >= 2 -> VIP_TYPE_SVIP
            latest.level == 1 -> VIP_TYPE_RED
            Prefs.vipType == VIP_TYPE_SVIP || Prefs.vipType == VIP_TYPE_RED -> 0
            else -> Prefs.vipType
        }
    }

    private fun renderStatus(synced: Boolean) {
        val vipType = Prefs.vipType
        statusTitle.text = getString(vipLabelRes(vipType))
        if (!synced) {
            statusDetail.setText(
                if (vipType == VIP_TYPE_MUSIC_PACKAGE) R.string.vip_status_music_package_hint
                else R.string.vip_status_cached_hint
            )
            return
        }
        statusDetail.text = when {
            membership.isVip && membership.expireAt > 0L -> getString(
                R.string.vip_status_expire,
                SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(membership.expireAt))
            )
            membership.isVip -> getString(R.string.vip_status_active)
            vipType == VIP_TYPE_MUSIC_PACKAGE -> getString(R.string.vip_status_music_package_hint)
            else -> getString(R.string.vip_status_none_hint)
        }
    }

    private fun openOfficialPage(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.vip_open_failed, Toast.LENGTH_LONG).show()
        }
    }

    /** 官方 H5 目前只能预设黑胶VIP；SVIP 先提示用户在官方页顶部切换档位，避免误购。 */
    private fun showSvipPurchaseTip() {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.vip_svip_dialog_title)
            .setMessage(R.string.vip_svip_dialog_message)
            .setPositiveButton(R.string.vip_svip_dialog_confirm) { _, _ ->
                openOfficialPage(VipPurchaseLinks.SVIP)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
        ThemeAccent.applyDialog(dialog, this)
    }
}
