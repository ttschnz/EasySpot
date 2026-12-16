package xyz.ggorg.easyspot.service.network

import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager

/**
 * The phone's mobile network as its status bar shows it, as sent by the network
 * characteristic ([xyz.ggorg.easyspot.service.server.HotspotProfile.NETWORK_CHARACTERISTIC_UUID]).
 *
 * The value is one byte per field. Fields are only ever appended, so a client
 * reads the ones it knows and ignores any further bytes:
 *
 * 0. format version, 1
 * 1. signal level, from 0 (none) to 4 (great), as the status bar's bars
 *    ([android.telephony.SignalStrength.getLevel])
 * 2. network type of the data connection, a `TelephonyManager.NETWORK_TYPE_*`
 *    value: 13 is LTE, 20 is 5G (NR), 0 is unknown or no service
 * 3. override network type, a `TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_*`
 *    value: 0 is none, 3 is 5G shown while the data network type is LTE
 *    (non-standalone 5G)
 */
data class NetworkInfo(
    val level: Int = 0,
    val networkType: Int = TelephonyManager.NETWORK_TYPE_UNKNOWN,
    val overrideNetworkType: Int = TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE,
) {
    fun toBytes(): ByteArray =
        byteArrayOf(
            FORMAT_VERSION,
            level.coerceIn(0, MAX_LEVEL).toByte(),
            networkType.coerceIn(0, 255).toByte(),
            overrideNetworkType.coerceIn(0, 255).toByte(),
        )

    companion object {
        const val FORMAT_VERSION: Byte = 1
        const val MAX_LEVEL = 4

        val UNKNOWN = NetworkInfo()
    }
}

/**
 * Whether a data network type is a mobile network. IWLAN (Wi-Fi calling and
 * data through the carrier over Wi-Fi) is not one, and the status bar does not
 * show it.
 */
fun isMobileNetworkType(networkType: Int): Boolean =
    networkType != TelephonyManager.NETWORK_TYPE_UNKNOWN &&
        networkType != TelephonyManager.NETWORK_TYPE_IWLAN

/** Radio technologies the phone reports a signal for (`CellSignalStrength*` classes). */
enum class CellKind { NR, LTE, WCDMA, TDSCDMA, CDMA, GSM }

/**
 * The network type to send when Android does not tell it to this app (no display
 * info and no data network type): guessed from the cells the phone has a signal
 * from, the most advanced first.
 */
fun networkTypeFromCells(kinds: Collection<CellKind>): Int =
    when {
        // Only an NR signal: standalone 5G. With LTE next to it, LTE carries the
        // connection and NR is added on top (see overrideFromCells).
        CellKind.NR in kinds && CellKind.LTE !in kinds -> TelephonyManager.NETWORK_TYPE_NR

        CellKind.LTE in kinds -> TelephonyManager.NETWORK_TYPE_LTE

        CellKind.WCDMA in kinds -> TelephonyManager.NETWORK_TYPE_UMTS

        CellKind.TDSCDMA in kinds -> TelephonyManager.NETWORK_TYPE_TD_SCDMA

        CellKind.CDMA in kinds -> TelephonyManager.NETWORK_TYPE_CDMA

        CellKind.GSM in kinds -> TelephonyManager.NETWORK_TYPE_GSM

        else -> TelephonyManager.NETWORK_TYPE_UNKNOWN
    }

/**
 * The override network type to send without display info: an LTE connection
 * with an NR signal next to it is non-standalone 5G, which the status bar shows
 * as "5G".
 */
fun overrideFromCells(
    networkType: Int,
    kinds: Collection<CellKind>,
): Int =
    if (networkType == TelephonyManager.NETWORK_TYPE_LTE && CellKind.NR in kinds) {
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA
    } else {
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE
    }
