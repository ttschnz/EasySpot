package xyz.ggorg.easyspot.service.softap

import android.net.wifi.WifiManagerHidden
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** How a request to turn the hotspot on or off ended; [code] is sent to clients. */
enum class HotspotResult(
    val code: String,
) {
    OK("ok"),
    SHIZUKU_NOT_RUNNING("shizuku-not-running"),
    SHIZUKU_NO_PERMISSION("shizuku-no-permission"),
    FAILED("hotspot-failed"),
}

/**
 * Turns the hotspot on or off and waits until it is, so a client learns whether
 * it worked. Requests run one after the other.
 *
 * @param state the hotspot's `WIFI_AP_STATE_*`
 * @param problem why the hotspot cannot be switched now; null if it can
 * @param start asks Android to turn the hotspot on; false if it refused
 * @param stop asks Android to turn the hotspot off; false if it refused
 */
class HotspotSwitch(
    private val state: StateFlow<Int>,
    private val problem: () -> HotspotResult?,
    private val start: () -> Boolean,
    private val stop: () -> Boolean,
    private val reactionTimeoutMs: Long = 4_000,
    private val switchTimeoutMs: Long = 15_000,
) {
    private val mutex = Mutex()

    suspend fun set(enabled: Boolean): HotspotResult =
        mutex.withLock {
            repeat(ATTEMPTS) { attempt ->
                problem()?.let { return it }
                if (settledState() == target(enabled)) return HotspotResult.OK
                if (switch(enabled)) return HotspotResult.OK
                Timber.w("Hotspot not ${if (enabled) "on" else "off"} after try ${attempt + 1}")
            }
            problem() ?: HotspotResult.FAILED
        }

    private suspend fun switch(enabled: Boolean): Boolean {
        val before = state.value
        val accepted =
            try {
                if (enabled) start() else stop()
            } catch (e: Exception) {
                // Shizuku's binder throws all kinds when its service goes away.
                Timber.e(e, "Android refused to switch the hotspot")
                false
            }
        if (!accepted) return state.value == target(enabled)

        withTimeoutOrNull(reactionTimeoutMs) { state.first { it != before } }
            ?: return false
        return settledState() == target(enabled)
    }

    /** The state once the hotspot is not turning on or off any more. */
    private suspend fun settledState(): Int =
        withTimeoutOrNull(switchTimeoutMs) {
            state.first {
                it != WifiManagerHidden.WIFI_AP_STATE_ENABLING &&
                    it != WifiManagerHidden.WIFI_AP_STATE_DISABLING
            }
        } ?: state.value

    private fun target(enabled: Boolean): Int =
        if (enabled) {
            WifiManagerHidden.WIFI_AP_STATE_ENABLED
        } else {
            WifiManagerHidden.WIFI_AP_STATE_DISABLED
        }

    private companion object {
        const val ATTEMPTS = 2
    }
}
