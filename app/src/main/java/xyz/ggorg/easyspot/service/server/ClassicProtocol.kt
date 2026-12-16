package xyz.ggorg.easyspot.service.server

import android.net.wifi.WifiManagerHidden
import org.json.JSONException
import org.json.JSONObject
import xyz.ggorg.easyspot.service.network.NetworkInfo
import xyz.ggorg.easyspot.service.softap.HotspotResult
import java.util.UUID

/**
 * Messages of the classic Bluetooth service: one JSON object per line, UTF-8,
 * with a "type". Both sides ignore types and fields they do not know.
 *
 * The phone sends its state when a client connects and whenever it changes:
 *
 *     {"type":"state","protocol":1,"hotspot":"on","problem":null,
 *      "network":{"level":3,"type":13,"override":0}}
 *
 * - hotspot: "on", "off", "turning-on", "turning-off", or "unknown"
 * - problem: why the hotspot cannot be switched now ([HotspotResult.code]), or
 *   null
 * - network: as in [NetworkInfo]
 *
 * A client switches the hotspot, and gets one answer once it is done:
 *
 *     {"type":"set","id":7,"hotspot":true}
 *     {"type":"result","id":7,"ok":true}
 *     {"type":"result","id":7,"ok":false,"error":"shizuku-not-running"}
 */
object ClassicProtocol {
    val SERVICE_UUID: UUID = UUID.fromString("b3c1f0a4-6f0e-4d0b-9a53-5b1d6a7c2e10")
    const val SERVICE_NAME = "EasySpot"
    const val VERSION = 1

    /** Longest line accepted from a client. */
    const val MAX_LINE_BYTES = 4096

    sealed interface Request

    data class SetHotspot(
        val id: Long,
        val enabled: Boolean,
    ) : Request

    /** The request on a line, or null if it is none this version knows. */
    fun parseRequest(line: String): Request? =
        try {
            val json = JSONObject(line)
            when (json.optString("type")) {
                "set" -> SetHotspot(json.getLong("id"), json.getBoolean("hotspot"))
                else -> null
            }
        } catch (_: JSONException) {
            null
        }

    fun state(status: PhoneStatus): String =
        JSONObject()
            .put("type", "state")
            .put("protocol", VERSION)
            .put("hotspot", hotspotName(status))
            .put("problem", status.problem?.code ?: JSONObject.NULL)
            .put(
                "network",
                JSONObject()
                    .put("level", status.network.level)
                    .put("type", status.network.networkType)
                    .put("override", status.network.overrideNetworkType),
            ).toString()

    fun result(
        id: Long,
        result: HotspotResult,
    ): String =
        JSONObject()
            .put("type", "result")
            .put("id", id)
            .put("ok", result == HotspotResult.OK)
            .apply { if (result != HotspotResult.OK) put("error", result.code) }
            .toString()

    private fun hotspotName(status: PhoneStatus): String =
        when {
            // Android tells the hotspot's state only through Shizuku.
            status.problem != null -> "unknown"

            status.softApState == WifiManagerHidden.WIFI_AP_STATE_ENABLED -> "on"

            status.softApState == WifiManagerHidden.WIFI_AP_STATE_ENABLING -> "turning-on"

            status.softApState == WifiManagerHidden.WIFI_AP_STATE_DISABLING -> "turning-off"

            else -> "off"
        }
}

/** What clients of the classic Bluetooth service are told about the phone. */
data class PhoneStatus(
    val softApState: Int,
    val problem: HotspotResult?,
    val network: NetworkInfo,
)
