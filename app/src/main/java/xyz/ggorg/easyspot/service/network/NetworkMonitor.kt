package xyz.ggorg.easyspot.service.network

import android.annotation.SuppressLint
import android.content.Context
import android.telephony.CellSignalStrengthCdma
import android.telephony.CellSignalStrengthGsm
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.CellSignalStrengthTdscdma
import android.telephony.CellSignalStrengthWcdma
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

/**
 * Follows the signal and network type of the phone's mobile data connection
 * while somebody uses it, for the network characteristic and the classic
 * Bluetooth service.
 *
 * The signal strength needs no permission. The network type comes from the
 * display info (what the status bar shows, including 5G on top of LTE) where
 * Android gives it to this app, else from the data network type
 * (READ_BASIC_PHONE_STATE, Android 13 and later), else from the kinds of cell
 * the phone has a signal from.
 */
class NetworkMonitor(
    private val context: Context,
) {
    private val mutableInfo = MutableStateFlow(NetworkInfo.UNKNOWN)

    /** The network while started, [NetworkInfo.UNKNOWN] while stopped. */
    val info: StateFlow<NetworkInfo> = mutableInfo.asStateFlow()

    /** Who started it and has not stopped it yet. */
    private val users = mutableSetOf<Any>()
    private var telephony: TelephonyManager? = null
    private val callbacks = mutableListOf<TelephonyCallback>()
    private var signalStrength: SignalStrength? = null
    private var displayInfo: TelephonyDisplayInfo? = null

    /** Follows the network until every [user] that started it has stopped it. */
    @Synchronized
    fun start(user: Any) {
        users.add(user)
        if (telephony != null) return
        val manager = dataTelephonyManager() ?: return
        telephony = manager
        signalStrength = manager.signalStrength
        register(manager, SignalListener())
        // Android may give the display info only to apps holding
        // READ_PHONE_STATE: then the type comes from elsewhere.
        register(manager, DisplayInfoListener())
        update()
        Timber.d("Network monitor started")
    }

    @Synchronized
    fun stop(user: Any) {
        users.remove(user)
        if (users.isNotEmpty()) return
        val manager = telephony ?: return
        callbacks.forEach { manager.unregisterTelephonyCallback(it) }
        callbacks.clear()
        telephony = null
        signalStrength = null
        displayInfo = null
        mutableInfo.value = NetworkInfo.UNKNOWN
        Timber.d("Network monitor stopped")
    }

    /** The network now: the followed one while started, else read once. */
    @Synchronized
    fun current(): NetworkInfo {
        if (telephony != null) return mutableInfo.value
        val manager = dataTelephonyManager() ?: return NetworkInfo.UNKNOWN
        return compute(manager, manager.signalStrength, null)
    }

    /** The phone's view of the SIM that carries mobile data, which the hotspot shares. */
    private fun dataTelephonyManager(): TelephonyManager? {
        val manager =
            ContextCompat.getSystemService(context, TelephonyManager::class.java) ?: return null
        val subscription = SubscriptionManager.getDefaultDataSubscriptionId()
        return if (SubscriptionManager.isValidSubscriptionId(subscription)) {
            manager.createForSubscriptionId(subscription)
        } else {
            manager
        }
    }

    private fun register(
        manager: TelephonyManager,
        callback: TelephonyCallback,
    ) {
        try {
            manager.registerTelephonyCallback(context.mainExecutor, callback)
            callbacks.add(callback)
        } catch (e: SecurityException) {
            Timber.d("Not allowed to follow ${callback.javaClass.simpleName}: ${e.message}")
        }
    }

    @Synchronized
    private fun update() {
        val manager = telephony ?: return
        val info = compute(manager, signalStrength, displayInfo)
        if (info != mutableInfo.value) {
            Timber.d("Network: $info (display info: ${displayInfo != null})")
        }
        mutableInfo.value = info
    }

    private fun compute(
        manager: TelephonyManager,
        signal: SignalStrength?,
        display: TelephonyDisplayInfo?,
    ): NetworkInfo {
        val level = signal?.level ?: 0
        if (display != null) {
            return NetworkInfo(level, display.networkType, display.overrideNetworkType)
        }
        val kinds = cellKinds(signal)
        val type =
            dataNetworkType(manager)?.takeIf { isMobileNetworkType(it) }
                ?: networkTypeFromCells(kinds)
        return NetworkInfo(level, type, overrideFromCells(type, kinds))
    }

    // Allowed by READ_BASIC_PHONE_STATE from Android 13; before, only with
    // READ_PHONE_STATE, which this app does not ask for.
    @SuppressLint("MissingPermission")
    private fun dataNetworkType(manager: TelephonyManager): Int? =
        try {
            manager.dataNetworkType
        } catch (_: SecurityException) {
            null
        }

    private fun cellKinds(signal: SignalStrength?): Set<CellKind> =
        signal
            ?.cellSignalStrengths
            .orEmpty()
            .mapNotNull {
                when (it) {
                    is CellSignalStrengthNr -> CellKind.NR
                    is CellSignalStrengthLte -> CellKind.LTE
                    is CellSignalStrengthWcdma -> CellKind.WCDMA
                    is CellSignalStrengthTdscdma -> CellKind.TDSCDMA
                    is CellSignalStrengthCdma -> CellKind.CDMA
                    is CellSignalStrengthGsm -> CellKind.GSM
                    else -> null
                }
            }.toSet()

    private inner class SignalListener :
        TelephonyCallback(),
        TelephonyCallback.SignalStrengthsListener {
        override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
            synchronized(this@NetworkMonitor) {
                // Stopped while this was on its way
                if (telephony == null) return
                this@NetworkMonitor.signalStrength = signalStrength
                update()
            }
        }
    }

    private inner class DisplayInfoListener :
        TelephonyCallback(),
        TelephonyCallback.DisplayInfoListener {
        override fun onDisplayInfoChanged(telephonyDisplayInfo: TelephonyDisplayInfo) {
            synchronized(this@NetworkMonitor) {
                if (telephony == null) return
                displayInfo = telephonyDisplayInfo
                update()
            }
        }
    }
}
