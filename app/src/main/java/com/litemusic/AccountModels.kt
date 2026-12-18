package com.litemusic

import org.json.JSONArray
import org.json.JSONObject

/** 网易云账号资料里的会员类型。110 为黑胶 SVIP，11 为黑胶 VIP，10 为音乐包。 */
const val VIP_TYPE_SVIP = 110
const val VIP_TYPE_RED = 11
const val VIP_TYPE_MUSIC_PACKAGE = 10

/** 会员等级：0 未开通黑胶会员，1 黑胶 VIP，2 黑胶 SVIP。 */
data class VipMembership(
    val level: Int,
    val expireAt: Long = 0L,
) {
    val isVip: Boolean get() = level >= 1
    val isSvip: Boolean get() = level >= 2

    companion object {
        fun fromProfileVipType(vipType: Int): VipMembership = when (vipType) {
            VIP_TYPE_SVIP -> VipMembership(2)
            VIP_TYPE_RED -> VipMembership(1)
            else -> VipMembership(0)
        }
    }
}

/** 登录设备管理接口（safecenter/vip/device 接口族）返回的一条设备记录。 */
data class LoginDevice(
    /** 删除设备时提交的记录 id；保留原始字符串，避免大整数转换丢失精度。 */
    val recordId: String,
    val deviceId: String,
    val deviceName: String,
    val deviceType: String,
    /** 最近登录时间，毫秒时间戳。 */
    val lastLoginTime: Long,
) {
    /** 官方优先展示 deviceType，其次 deviceName。 */
    val displayName: String
        get() = deviceType.trim().ifEmpty { deviceName.trim() }
}

/**
 * 账号设置相关响应解析。
 *
 * 设备列表的 data 是“JSON 字符串再编码一次”，删除结果在 data.ret；
 * 两者都与网易云音乐 9.6.43 客户端的实际解析逻辑保持一致。
 */
object AccountParsers {

    fun parseLoginDevices(response: JSONObject): List<LoginDevice> {
        val data = response.opt("data")
        val array: JSONArray = when (data) {
            is JSONArray -> data
            is String -> if (data.isBlank() || data.trim().equals("null", ignoreCase = true)) {
                JSONArray()
            } else {
                JSONArray(data)
            }
            is JSONObject -> data.optJSONArray("list")
                ?: data.optJSONArray("devices")
                ?: JSONArray()
            else -> JSONArray()
        }
        val out = ArrayList<LoginDevice>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            out.add(
                LoginDevice(
                    recordId = idText(item.opt("id")),
                    deviceId = item.optString("deviceId").trim(),
                    deviceName = item.optString("deviceName").trim(),
                    deviceType = item.optString("deviceType").trim(),
                    lastLoginTime = toEpochMs(item.opt("lastLoginTime")),
                )
            )
        }
        return out
    }

    /**
     * 解析 music-vip-membership/client/vip/info。
     *
     * 新版字段分三档：redplus（黑胶 SVIP）、associator（黑胶 VIP）、musicPackage（音乐包）。
     * 没有 redplus/associator 时退回读取 vipType；只有 musicPackage 时判为无黑胶会员；
     * 完全无法识别时返回 null，由页面保留本地缓存状态。
     */
    fun parseVipMembership(response: JSONObject): VipMembership? {
        val rawData = response.opt("data")
        val data = when (rawData) {
            is JSONObject -> rawData
            is String -> if (rawData.isBlank() || rawData.trim().equals("null", ignoreCase = true)) {
                null
            } else {
                runCatching { JSONObject(rawData) }.getOrNull()
            }
            else -> null
        }
        val root = data ?: response
        val now = toEpochMs(root.opt("now")).takeIf { it > 0 } ?: System.currentTimeMillis()

        val redplus = root.optJSONObject("redplus")
        val associator = root.optJSONObject("associator")
        val hasBlackTierObjects = root.has("redplus") || root.has("associator")

        if (hasBlackTierObjects) {
            if (isTierActive(redplus, now)) {
                return VipMembership(2, expireTimeOf(redplus))
            }
            if (isTierActive(associator, now)) {
                return VipMembership(1, expireTimeOf(associator))
            }
            // redplus/associator 字段存在但均未生效，说明当前没有有效的黑胶会员（音乐包不等同于黑胶 VIP）。
            return VipMembership(0)
        }

        if (root.has("vipType")) {
            return VipMembership.fromProfileVipType(root.optInt("vipType"))
        }
        // 有些版本把会员资料放在 redVipInfo 下，兼容其中的 vipType。
        val nested = root.optJSONObject("redVipInfo")
        if (nested != null && nested.has("vipType")) {
            return VipMembership.fromProfileVipType(nested.optInt("vipType"))
        }
        // 只有 musicPackage 字段时说明音乐包不等同于黑胶会员。
        if (root.has("musicPackage")) return VipMembership(0)
        return null
    }

    /** 解析删除设备的 data.ret；data 既可能是对象，也可能是对象字符串。 */
    fun parseRemoveResult(response: JSONObject): Boolean {
        val raw = response.opt("data")
        val data = when (raw) {
            is JSONObject -> raw
            is String -> if (raw.isBlank()) null else runCatching { JSONObject(raw) }.getOrNull()
            else -> null
        }
        return data?.optBoolean("ret", false) == true
    }

    private fun isTierActive(tier: JSONObject?, now: Long): Boolean {
        if (tier == null) return false
        // rights=false 明确表示该档权益不可用；部分接口不返回 rights，仅给出 expireTime。
        if (tier.has("rights") && !tier.optBoolean("rights", false)) return false
        val expireAt = expireTimeOf(tier)
        if (expireAt > 0L) return expireAt > now
        return tier.optBoolean("rights", false)
    }

    private fun expireTimeOf(tier: JSONObject?): Long =
        if (tier == null) 0L else toEpochMs(tier.opt("expireTime"))

    private fun idText(value: Any?): String = when (value) {
        null, JSONObject.NULL -> ""
        is Number -> value.toLong().toString()
        else -> value.toString().trim()
    }

    /** 接口约定为毫秒；对少数返回秒级时间戳的兼容响应做一次归一化。 */
    private fun toEpochMs(value: Any?): Long {
        val raw = when (value) {
            is Number -> value.toLong()
            is String -> value.trim().toLongOrNull() ?: 0L
            else -> 0L
        }
        if (raw <= 0L) return 0L
        return if (raw in 1L until 100_000_000_000L) raw * 1000L else raw
    }
}

/**
 * 官方购买页地址：两档都打开网易云音乐官方 H5 收银台，不在第三方客户端内收集支付信息。
 *
 * 官方页面支持 vipType=110 预设「黑胶VIP」；新的「黑胶SVIP」档位没有可用的 URL 预设参数，
 * 旧 mppro=1 会落到「豪华音乐包」，因此 SVIP 使用官方购买页默认地址并由用户切换到 SVIP 档位。
 */
object VipPurchaseLinks {
    const val VIP = "https://music.163.com/prime/m/purchase?vipType=110"
    const val SVIP = "https://music.163.com/prime/m/purchase"

    fun forLevel(level: Int): String = if (level >= 2) SVIP else VIP
}

fun vipLabelRes(vipType: Int): Int = when (vipType) {
    VIP_TYPE_SVIP -> R.string.vip_svip_name
    VIP_TYPE_RED -> R.string.vip_red_name
    VIP_TYPE_MUSIC_PACKAGE -> R.string.vip_music_package
    0 -> R.string.vip_not_open
    else -> if (vipType > 0) R.string.vip_member else R.string.logged_in
}
