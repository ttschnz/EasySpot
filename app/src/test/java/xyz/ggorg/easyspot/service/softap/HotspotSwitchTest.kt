package xyz.ggorg.easyspot.service.softap

import android.net.wifi.WifiManagerHidden.WIFI_AP_STATE_DISABLED
import android.net.wifi.WifiManagerHidden.WIFI_AP_STATE_DISABLING
import android.net.wifi.WifiManagerHidden.WIFI_AP_STATE_ENABLED
import android.net.wifi.WifiManagerHidden.WIFI_AP_STATE_ENABLING
import android.net.wifi.WifiManagerHidden.WIFI_AP_STATE_FAILED
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class HotspotSwitchTest {
    private val state = MutableStateFlow(WIFI_AP_STATE_DISABLED)
    private var problem: HotspotResult? = null
    private var starts = 0
    private var stops = 0

    private fun CoroutineScope.hotspotSwitch(onStart: suspend (attempt: Int) -> Unit) =
        HotspotSwitch(
            state,
            problem = { problem },
            start = {
                val attempt = ++starts
                launch { onStart(attempt) }
                true
            },
            stop = {
                stops++
                launch {
                    state.value = WIFI_AP_STATE_DISABLING
                    delay(20)
                    state.value = WIFI_AP_STATE_DISABLED
                }
                true
            },
            reactionTimeoutMs = 100,
            switchTimeoutMs = 300,
        )

    private suspend fun turnOn() {
        state.value = WIFI_AP_STATE_ENABLING
        delay(20)
        state.value = WIFI_AP_STATE_ENABLED
    }

    @Test
    fun answersOnceTheHotspotIsOn() =
        runBlocking {
            val switch = hotspotSwitch { turnOn() }
            assertEquals(HotspotResult.OK, switch.set(true))
            assertEquals(WIFI_AP_STATE_ENABLED, state.value)
            assertEquals(1, starts)
        }

    @Test
    fun turnsOff() =
        runBlocking {
            state.value = WIFI_AP_STATE_ENABLED
            assertEquals(HotspotResult.OK, hotspotSwitch { }.set(false))
            assertEquals(1, stops)
        }

    @Test
    fun doesNothingWhenAlreadyOn() =
        runBlocking {
            state.value = WIFI_AP_STATE_ENABLED
            assertEquals(HotspotResult.OK, hotspotSwitch { }.set(true))
            assertEquals(0, starts)
        }

    @Test
    fun waitsForAChangeUnderWay() =
        runBlocking {
            state.value = WIFI_AP_STATE_DISABLING
            launch {
                delay(50)
                state.value = WIFI_AP_STATE_DISABLED
            }
            assertEquals(HotspotResult.OK, hotspotSwitch { turnOn() }.set(true))
            assertEquals(1, starts)
        }

    @Test
    fun triesAgainAfterAFailure() =
        runBlocking {
            val switch =
                hotspotSwitch { attempt ->
                    if (attempt == 1) {
                        state.value = WIFI_AP_STATE_ENABLING
                        delay(20)
                        state.value = WIFI_AP_STATE_FAILED
                    } else {
                        turnOn()
                    }
                }
            assertEquals(HotspotResult.OK, switch.set(true))
            assertEquals(2, starts)
        }

    @Test
    fun reportsAHotspotThatNeverComesUp() =
        runBlocking {
            assertEquals(HotspotResult.FAILED, hotspotSwitch { }.set(true))
            assertEquals(2, starts)
        }

    @Test
    fun reportsShizukuBeforeTrying() =
        runBlocking {
            problem = HotspotResult.SHIZUKU_NOT_RUNNING
            assertEquals(HotspotResult.SHIZUKU_NOT_RUNNING, hotspotSwitch { }.set(true))
            assertEquals(0, starts)
        }

    @Test
    fun reportsShizukuGoingAwayInTheMiddle() =
        runBlocking {
            val switch =
                HotspotSwitch(
                    state,
                    problem = { problem },
                    start = {
                        problem = HotspotResult.SHIZUKU_NOT_RUNNING
                        throw IllegalStateException("binder haven't been received")
                    },
                    stop = { true },
                    reactionTimeoutMs = 100,
                    switchTimeoutMs = 300,
                )
            assertEquals(HotspotResult.SHIZUKU_NOT_RUNNING, switch.set(true))
        }

    @Test
    fun runsRequestsOneAfterTheOther() =
        runBlocking {
            val switch = hotspotSwitch { turnOn() }
            val results = listOf(true, false, true).map { async { switch.set(it) } }.awaitAll()
            assertEquals(List(3) { HotspotResult.OK }, results)
            assertEquals(WIFI_AP_STATE_ENABLED, state.value)
            assertEquals(2, starts)
            assertEquals(1, stops)
        }
}
