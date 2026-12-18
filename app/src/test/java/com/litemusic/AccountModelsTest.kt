package com.litemusic

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 账号设置接口解析：对齐网易云音乐 9.6.43 文档中的二次编码 data / data.ret / vip/info。 */
class AccountModelsTest {

    private val now = 1_700_000_000_000L

    @Test
    fun devices_dataIsJsonString_prefersDeviceTypeAndKeepsLargeId() {
        val list = JSONArray()
            .put(
                JSONObject()
                    .put("id", 9_007_199_254_740_993L)
                    .put("deviceId", "did-1")
                    .put("deviceName", "Mate 手机")
                    .put("deviceType", "HUAWEI Mate 60")
                    .put("lastLoginTime", now)
            )
            .put(
                JSONObject()
                    .put("id", "opaque-id-2")
                    .put("deviceName", "客厅音箱")
                    .put("deviceType", "")
                    .put("lastLoginTime", now / 1000L)
            )
        val response = JSONObject().put("code", 200).put("data", list.toString())

        val devices = AccountParsers.parseLoginDevices(response)

        assertEquals(2, devices.size)
        assertEquals("9007199254740993", devices[0].recordId)
        assertEquals("HUAWEI Mate 60", devices[0].displayName)
        assertEquals(now, devices[0].lastLoginTime)
        assertEquals("opaque-id-2", devices[1].recordId)
        assertEquals("客厅音箱", devices[1].displayName)
        assertEquals(now, devices[1].lastLoginTime)
    }

    @Test
    fun devices_acceptsArrayObjectListAndNullData() {
        val arrayResponse = JSONObject().put(
            "data",
            JSONArray().put(JSONObject().put("id", 1).put("deviceType", "电视"))
        )
        assertEquals("电视", AccountParsers.parseLoginDevices(arrayResponse).single().displayName)

        val objectResponse = JSONObject().put(
            "data",
            JSONObject().put("list", JSONArray().put(JSONObject().put("id", 2).put("deviceName", "平板")))
        )
        assertEquals("平板", AccountParsers.parseLoginDevices(objectResponse).single().displayName)

        assertTrue(AccountParsers.parseLoginDevices(JSONObject().put("data", "null")).isEmpty())
        assertTrue(AccountParsers.parseLoginDevices(JSONObject().put("data", JSONObject.NULL)).isEmpty())
    }

    @Test
    fun remove_requiresDataRetTrue() {
        assertTrue(AccountParsers.parseRemoveResult(JSONObject().put("code", 200).put("data", "{\"ret\":true}")))
        assertTrue(
            AccountParsers.parseRemoveResult(
                JSONObject().put("code", 200).put("data", JSONObject().put("ret", true))
            )
        )
        assertFalse(AccountParsers.parseRemoveResult(JSONObject().put("code", 200).put("data", "{\"ret\":false}")))
        assertFalse(AccountParsers.parseRemoveResult(JSONObject().put("code", 200).put("data", JSONObject.NULL)))
    }

    @Test
    fun vip_activeRedplusWinsOverAssociator() {
        val response = vipResponse(
            JSONObject().put("expireTime", now + 1000L).put("rights", true),
            JSONObject().put("expireTime", now + 2000L).put("rights", true),
        )
        assertEquals(VipMembership(2, now + 1000L), AccountParsers.parseVipMembership(response))
    }

    @Test
    fun vip_redplusExpired_fallsBackToActiveAssociator() {
        val response = vipResponse(
            JSONObject().put("expireTime", now - 1L).put("rights", true),
            JSONObject().put("expireTime", now + 2000L),
        )
        assertEquals(VipMembership(1, now + 2000L), AccountParsers.parseVipMembership(response))
    }

    @Test
    fun vip_rightsFalseIsNotActive_andAllExpiredIsNone() {
        val rightsFalse = vipResponse(
            JSONObject().put("expireTime", now + 1000L).put("rights", false),
            JSONObject().put("expireTime", now + 2000L).put("rights", false),
        )
        assertEquals(VipMembership(0), AccountParsers.parseVipMembership(rightsFalse))

        val expired = vipResponse(
            JSONObject().put("expireTime", now - 1L).put("rights", true),
            JSONObject().put("expireTime", now - 2L).put("rights", true),
        )
        assertEquals(VipMembership(0), AccountParsers.parseVipMembership(expired))
    }

    @Test
    fun vip_fallsBackToProfileVipTypeAndRejectsUnknownShape() {
        assertEquals(
            VipMembership(2),
            AccountParsers.parseVipMembership(JSONObject().put("data", JSONObject().put("vipType", 110)))
        )
        assertEquals(
            VipMembership(1),
            AccountParsers.parseVipMembership(JSONObject().put("data", JSONObject().put("vipType", 11)))
        )
        assertEquals(
            VipMembership(0),
            AccountParsers.parseVipMembership(JSONObject().put("data", JSONObject().put("vipType", 0)))
        )
        // 音乐包不等同于黑胶会员；若响应只带音乐包字段，则判为无黑胶会员。
        assertEquals(
            VipMembership(0),
            AccountParsers.parseVipMembership(
                JSONObject().put("data", JSONObject().put("musicPackage", JSONObject().put("rights", true)))
            )
        )
        assertNull(AccountParsers.parseVipMembership(JSONObject().put("code", 200).put("data", "not-json")))
    }

    @Test
    fun purchaseLinks_areDistinctOfficialTierPages() {
        assertEquals("https://music.163.com/prime/m/purchase?vipType=110", VipPurchaseLinks.forLevel(1))
        // 官方 H5 没有 SVIP 直达参数；旧 mppro=1 会打开「豪华音乐包」，SVIP 应回落到通用购买页让用户切档。
        assertEquals("https://music.163.com/prime/m/purchase", VipPurchaseLinks.forLevel(2))
        assertNotEquals(VipPurchaseLinks.VIP, VipPurchaseLinks.SVIP)
        assertTrue(VipPurchaseLinks.SVIP.startsWith("https://music.163.com/"))
    }

    private fun vipResponse(redplus: JSONObject, associator: JSONObject): JSONObject {
        val data = JSONObject()
            .put("now", now)
            .put("redplus", redplus)
            .put("associator", associator)
            .put("musicPackage", JSONObject().put("expireTime", now + 3000L).put("rights", true))
        return JSONObject().put("code", 200).put("data", data)
    }
}
