package com.litemusic.ui

import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.litemusic.Api
import com.litemusic.ApiException
import com.litemusic.LoginDevice
import com.litemusic.Prefs
import com.litemusic.R

/**
 * 登录设备管理：safecenter/vip/device/list 拉取列表，
 * safecenter/vip/device/remove（id）下线设备。仅在 code==200 且 data.ret==true 时移除本地行。
 */
class LoginDevicesActivity : BaseActivity() {

    private lateinit var list: RecyclerView
    private lateinit var refresh: MaterialButton
    private lateinit var state: View
    private lateinit var progress: ProgressBar
    private lateinit var stateTitle: TextView
    private lateinit var stateDetail: TextView
    private lateinit var retry: MaterialButton
    private lateinit var adapter: LoginDeviceAdapter

    private val removingIds = HashSet<String>()
    private var loading = false
    private var loadGeneration = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login_devices)

        findViewById<ImageButton>(R.id.btn_back).setOnClickListener { finish() }
        list = findViewById(R.id.device_list)
        refresh = findViewById(R.id.btn_refresh)
        state = findViewById(R.id.device_state)
        progress = findViewById(R.id.device_progress)
        stateTitle = findViewById(R.id.device_state_title)
        stateDetail = findViewById(R.id.device_state_detail)
        retry = findViewById(R.id.device_retry)

        adapter = LoginDeviceAdapter { device -> confirmRemove(device) }
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter

        refresh.setOnClickListener { loadDevices() }
        retry.setOnClickListener { loadDevices() }
        loadDevices()
    }

    private fun updateRefreshState() {
        refresh.isEnabled = !loading && removingIds.isEmpty()
    }

    private fun loadDevices() {
        if (loading || removingIds.isNotEmpty()) return
        if (!Prefs.loggedIn) {
            showError(getString(R.string.not_logged_in))
            return
        }
        loading = true
        val generation = ++loadGeneration
        updateRefreshState()
        showLoading()
        Api.loginDevices { result ->
            if (isFinishing || isDestroyed || generation != loadGeneration) return@loginDevices
            loading = false
            updateRefreshState()
            result.onSuccess { devices ->
                adapter.submit(devices)
                if (devices.isEmpty()) showEmpty() else showList()
            }.onFailure { error ->
                val message = friendlyError(error)
                if (adapter.itemCount > 0) {
                    // 刷新失败时保留已有列表，不用错误页覆盖用户正在管理的数据。
                    showList()
                    Toast.makeText(
                        this,
                        getString(R.string.devices_refresh_failed, message),
                        Toast.LENGTH_LONG,
                    ).show()
                } else {
                    showError(message)
                }
            }
        }
    }

    private fun showLoading() {
        list.visibility = View.INVISIBLE
        state.visibility = View.VISIBLE
        progress.visibility = View.VISIBLE
        stateTitle.setText(R.string.devices_loading)
        stateTitle.visibility = View.VISIBLE
        stateDetail.visibility = View.GONE
        retry.visibility = View.GONE
    }

    private fun showList() {
        state.visibility = View.GONE
        list.visibility = View.VISIBLE
    }

    private fun showEmpty() {
        list.visibility = View.INVISIBLE
        state.visibility = View.VISIBLE
        progress.visibility = View.GONE
        stateTitle.setText(R.string.devices_empty_title)
        stateTitle.visibility = View.VISIBLE
        stateDetail.setText(R.string.devices_empty_detail)
        stateDetail.visibility = View.VISIBLE
        retry.visibility = View.GONE
    }

    private fun showError(message: String) {
        list.visibility = View.INVISIBLE
        state.visibility = View.VISIBLE
        progress.visibility = View.GONE
        stateTitle.setText(R.string.devices_error_title)
        stateTitle.visibility = View.VISIBLE
        stateDetail.text = message
        stateDetail.visibility = View.VISIBLE
        retry.visibility = View.VISIBLE
    }

    private fun confirmRemove(device: LoginDevice) {
        if (removingIds.contains(device.recordId)) return
        if (device.recordId.isBlank()) {
            Toast.makeText(this, R.string.device_remove_missing_id, Toast.LENGTH_SHORT).show()
            return
        }
        val name = device.displayName.ifEmpty { getString(R.string.devices_unknown) }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.device_remove_confirm_title)
            .setMessage(getString(R.string.device_remove_confirm_message, name))
            .setPositiveButton(R.string.device_remove) { _, _ -> removeDevice(device, name) }
            .setNegativeButton(R.string.cancel, null)
            .show()
        ThemeAccent.applyDialog(dialog, this)
    }

    private fun removeDevice(device: LoginDevice, name: String) {
        val id = device.recordId
        if (removingIds.contains(id)) return
        removingIds.add(id)
        updateRefreshState()
        adapter.setRemoving(id, true)
        Api.removeLoginDevice(id) { result ->
            if (isFinishing || isDestroyed) return@removeLoginDevice
            removingIds.remove(id)
            updateRefreshState()
            result.onSuccess {
                adapter.removeById(id)
                Toast.makeText(
                    this,
                    getString(R.string.device_remove_success, name),
                    Toast.LENGTH_SHORT,
                ).show()
                if (adapter.itemCount == 0) showEmpty()
            }.onFailure { error ->
                adapter.setRemoving(id, false)
                val reason = friendlyError(error)
                Toast.makeText(
                    this,
                    getString(R.string.device_remove_failed, reason),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun friendlyError(error: Throwable): String {
        val api = error as? ApiException
        if (api != null && (api.code in 301..302 || api.code == 305)) {
            return getString(R.string.login_expired)
        }
        return error.message?.takeIf { it.isNotBlank() } ?: getString(R.string.error_network)
    }
}
