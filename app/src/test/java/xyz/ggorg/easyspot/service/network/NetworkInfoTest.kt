package xyz.ggorg.easyspot.service.network

import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkInfoTest {
    @Test
    fun encodesVersionLevelTypeAndOverride() {
        // LTE with 5G on top (non-standalone), 3 bars: what a client shows as "5G"
        val info =
            NetworkInfo(
                level = 3,
                networkType = TelephonyManager.NETWORK_TYPE_LTE,
                overrideNetworkType = TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA,
            )
        assertArrayEquals(byteArrayOf(1, 3, 13, 3), info.toBytes())
    }

    @Test
    fun unknownIsNoServiceWithoutBars() {
        assertArrayEquals(byteArrayOf(1, 0, 0, 0), NetworkInfo.UNKNOWN.toBytes())
    }

    @Test
    fun clampsOutOfRangeValues() {
        val bytes = NetworkInfo(level = 7, networkType = -1, overrideNetworkType = 300).toBytes()
        assertArrayEquals(byteArrayOf(1, 4, 0, 255.toByte()), bytes)
    }

    @Test
    fun wifiCallingIsNotAMobileNetwork() {
        assertEquals(true, isMobileNetworkType(TelephonyManager.NETWORK_TYPE_LTE))
        assertEquals(false, isMobileNetworkType(TelephonyManager.NETWORK_TYPE_IWLAN))
        assertEquals(false, isMobileNetworkType(TelephonyManager.NETWORK_TYPE_UNKNOWN))
    }

    @Test
    fun guessesTheTypeFromTheCellsWithASignal() {
        assertEquals(
            TelephonyManager.NETWORK_TYPE_NR,
            networkTypeFromCells(setOf(CellKind.NR)),
        )
        assertEquals(
            TelephonyManager.NETWORK_TYPE_LTE,
            networkTypeFromCells(setOf(CellKind.NR, CellKind.LTE)),
        )
        assertEquals(
            TelephonyManager.NETWORK_TYPE_UMTS,
            networkTypeFromCells(setOf(CellKind.GSM, CellKind.WCDMA)),
        )
        assertEquals(TelephonyManager.NETWORK_TYPE_GSM, networkTypeFromCells(setOf(CellKind.GSM)))
        assertEquals(TelephonyManager.NETWORK_TYPE_UNKNOWN, networkTypeFromCells(emptySet()))
    }

    @Test
    fun lteWithAnNrSignalIsShownAs5g() {
        val cells = setOf(CellKind.NR, CellKind.LTE)
        assertEquals(
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA,
            overrideFromCells(TelephonyManager.NETWORK_TYPE_LTE, cells),
        )
        assertEquals(
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE,
            overrideFromCells(TelephonyManager.NETWORK_TYPE_LTE, setOf(CellKind.LTE)),
        )
        assertEquals(
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE,
            overrideFromCells(TelephonyManager.NETWORK_TYPE_NR, setOf(CellKind.NR)),
        )
    }
}
