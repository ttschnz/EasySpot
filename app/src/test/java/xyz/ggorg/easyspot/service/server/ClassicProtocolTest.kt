package xyz.ggorg.easyspot.service.server

import android.net.wifi.WifiManagerHidden
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.ggorg.easyspot.service.network.NetworkInfo
import xyz.ggorg.easyspot.service.softap.HotspotResult

class ClassicProtocolTest {
    private fun state(
        softApState: Int,
        problem: HotspotResult? = null,
    ) = JSONObject(ClassicProtocol.state(PhoneStatus(softApState, problem, NetworkInfo(3, 13, 2))))

    @Test
    fun parsesRequests() {
        assertEquals(
            ClassicProtocol.SetHotspot(7, true),
            ClassicProtocol.parseRequest("""{"type":"set","id":7,"hotspot":true,"new":1}"""),
        )
    }

    @Test
    fun ignoresWhatItDoesNotKnow() {
        listOf("", "x", "[]", "{}", """{"type":"later"}""", """{"type":"set","id":7}""").forEach {
            assertNull(it, ClassicProtocol.parseRequest(it))
        }
    }

    @Test
    fun describesTheState() {
        val json = state(WifiManagerHidden.WIFI_AP_STATE_ENABLED)
        assertEquals("state", json.getString("type"))
        assertEquals(1, json.getInt("protocol"))
        assertEquals("on", json.getString("hotspot"))
        assertTrue(json.isNull("problem"))
        val network = json.getJSONObject("network")
        assertEquals(
            listOf(3, 13, 2),
            listOf("level", "type", "override").map { network.getInt(it) },
        )
        assertEquals(
            "turning-on",
            state(WifiManagerHidden.WIFI_AP_STATE_ENABLING).getString("hotspot"),
        )
        assertEquals(
            "turning-off",
            state(WifiManagerHidden.WIFI_AP_STATE_DISABLING).getString("hotspot"),
        )
        assertEquals("off", state(WifiManagerHidden.WIFI_AP_STATE_FAILED).getString("hotspot"))
    }

    @Test
    fun doesNotClaimAHotspotStateWithoutShizuku() {
        val json =
            state(WifiManagerHidden.WIFI_AP_STATE_DISABLED, HotspotResult.SHIZUKU_NOT_RUNNING)
        assertEquals("unknown", json.getString("hotspot"))
        assertEquals("shizuku-not-running", json.getString("problem"))
    }

    @Test
    fun describesResults() {
        val ok = JSONObject(ClassicProtocol.result(7, HotspotResult.OK))
        assertEquals(7, ok.getInt("id"))
        assertTrue(ok.getBoolean("ok") && !ok.has("error"))
        val failed = JSONObject(ClassicProtocol.result(8, HotspotResult.FAILED))
        assertEquals("hotspot-failed", failed.getString("error"))
        assertTrue(!failed.getBoolean("ok"))
    }
}
