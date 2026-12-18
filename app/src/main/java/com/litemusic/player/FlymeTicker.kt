package com.litemusic.player

import android.app.Notification
import android.os.Build
import com.litemusic.R

internal object FlymeTicker {
    private data class Flags(val show: Int, val updateOnly: Int)

    private val flags by lazy {
        if (!Build.BRAND.equals("meizu", ignoreCase = true) &&
            !Build.MANUFACTURER.equals("meizu", ignoreCase = true)
        ) return@lazy null

        try {
            val type = Notification::class.java
            val show = type.getField("FLAG_ALWAYS_SHOW_TICKER").getInt(null)
            val updateOnly = type.getField("FLAG_ONLY_UPDATE_TICKER").getInt(null)
            if (show != 0 && updateOnly != 0) Flags(show, updateOnly) else null
        } catch (_: Exception) {
            null
        }
    }

    val supported: Boolean get() = flags != null

    fun apply(notification: Notification, line: String, updateOnly: Boolean) {
        val flags = flags ?: return
        notification.tickerText = line
        notification.flags = notification.flags or flags.show or Notification.FLAG_NO_CLEAR
        if (updateOnly) notification.flags = notification.flags or flags.updateOnly
        notification.extras.putBoolean("ticker_icon_switch", false)
        notification.extras.putInt("ticker_icon", R.drawable.ic_flyme_motion_play)
    }
}
