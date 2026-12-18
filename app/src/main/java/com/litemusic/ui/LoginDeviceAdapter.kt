package com.litemusic.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.litemusic.LoginDevice
import com.litemusic.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 登录设备列表：设备名优先取 deviceType，其次 deviceName；行内按钮下线对应记录。 */
class LoginDeviceAdapter(
    private val onRemove: (LoginDevice) -> Unit,
) : RecyclerView.Adapter<LoginDeviceAdapter.Holder>() {

    private val items = ArrayList<LoginDevice>()
    private val removing = HashSet<String>()

    fun submit(list: List<LoginDevice>) {
        items.clear()
        items.addAll(list)
        removing.retainAll(items.map { it.recordId }.toSet())
        notifyDataSetChanged()
    }

    fun setRemoving(recordId: String, busy: Boolean) {
        if (busy) removing.add(recordId) else removing.remove(recordId)
        val index = items.indexOfFirst { it.recordId == recordId }
        if (index >= 0) notifyItemChanged(index)
    }

    fun removeById(recordId: String): Boolean {
        val index = items.indexOfFirst { it.recordId == recordId }
        if (index < 0) return false
        items.removeAt(index)
        removing.remove(recordId)
        notifyItemRemoved(index)
        return true
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_login_device, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val device = items[position]
        val ctx = holder.itemView.context
        val name = device.displayName.ifEmpty { ctx.getString(R.string.devices_unknown) }
        holder.name.text = name
        holder.lastLogin.text = lastLoginLabel(ctx.getString(R.string.device_last_login_unknown), device.lastLoginTime, ctx)
        val busy = removing.contains(device.recordId)
        holder.remove.text = ctx.getString(if (busy) R.string.device_removing else R.string.device_remove)
        holder.remove.isEnabled = !busy && device.recordId.isNotBlank()
        holder.remove.setOnClickListener { onRemove(device) }
    }

    private fun lastLoginLabel(unknown: String, timeMs: Long, ctx: android.content.Context): String {
        if (timeMs <= 0L) return unknown
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return ctx.getString(R.string.device_last_login, format.format(Date(timeMs)))
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val name: TextView = view.findViewById(R.id.device_name)
        val lastLogin: TextView = view.findViewById(R.id.device_last_login)
        val remove: MaterialButton = view.findViewById(R.id.btn_remove_device)
    }
}
