package xyz.ggorg.easyspot.service.server

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.net.wifi.WifiManagerHidden
import android.os.Build
import androidx.annotation.RequiresPermission
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import xyz.ggorg.easyspot.service.network.NetworkMonitor
import xyz.ggorg.easyspot.service.softap.HotspotResult
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class GattServer(
    private val context: Context,
    private val softApState: StateFlow<Int>,
    private val networkMonitor: NetworkMonitor,
    private val switchHotspot: suspend (clientName: String?, enabled: Boolean) -> HotspotResult,
) {
    companion object {
        // How long to wait for the stack to send a notification before the next
        private const val NOTIFICATION_TIMEOUT_MS = 1000L

        // A client gives up on a write after 30 s
        private const val WRITE_RESPONSE_TIMEOUT_MS = 25_000L

        // ATT application error. Not GATT_FAILURE: it does not fit the one byte
        // that is sent and would arrive as "invalid handle".
        private const val WRITE_FAILED = 0x80
    }

    private var gattServer: BluetoothGattServer? = null

    private val bluetoothManager: BluetoothManager? =
        ContextCompat.getSystemService(context, BluetoothManager::class.java)

    // Devices subscribed to notifications, per characteristic
    private val subscribedDevices =
        ConcurrentHashMap<UUID, MutableSet<BluetoothDevice>>().apply {
            put(HotspotProfile.CHARACTERISTIC_UUID, ConcurrentHashMap.newKeySet())
            put(HotspotProfile.NETWORK_CHARACTERISTIC_UUID, ConcurrentHashMap.newKeySet())
        }

    private var coroutineScope: CoroutineScope? = null

    // One notification at a time: the stack refuses another until the last is sent.
    private val notificationMutex = Mutex()

    @Volatile
    private var notificationSent: CompletableDeferred<Int>? = null

    private val callback =
        object : BluetoothGattServerCallback() {
            override fun onConnectionStateChange(
                device: BluetoothDevice?,
                status: Int,
                newState: Int,
            ) {
                val state =
                    when (newState) {
                        BluetoothProfile.STATE_DISCONNECTED -> "STATE_DISCONNECTED"
                        BluetoothProfile.STATE_CONNECTING -> "STATE_CONNECTING"
                        BluetoothProfile.STATE_CONNECTED -> "STATE_CONNECTED"
                        BluetoothProfile.STATE_DISCONNECTING -> "STATE_DISCONNECTING"
                        else -> "STATE_UNKNOWN"
                    }

                Timber.d("Device ${device?.address}: $state")

                if (newState == BluetoothProfile.STATE_DISCONNECTED && device != null) {
                    subscribedDevices.values.forEach { it.remove(device) }
                    updateNetworkMonitor()
                }
            }

            @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
            override fun onCharacteristicWriteRequest(
                device: BluetoothDevice?,
                requestId: Int,
                characteristic: BluetoothGattCharacteristic?,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray?,
            ) {
                if (characteristic?.uuid != HotspotProfile.CHARACTERISTIC_UUID) {
                    Timber.w("Unknown characteristic write request: ${characteristic?.uuid}")
                    return
                }

                val formattedValue =
                    value?.joinToString(
                        separator = " ",
                    ) { String.format("%02X", it) }

                Timber.d(
                    "Characteristic ${characteristic.uuid} write $formattedValue by ${device?.address} (${device?.name})",
                )

                val newHotspotState =
                    when (value?.firstOrNull()) {
                        0x00.toByte() -> false
                        0x01.toByte() -> true
                        else -> null
                    }

                if (newHotspotState == null) {
                    if (responseNeeded) respondToWrite(device, requestId, WRITE_FAILED)
                    return
                }

                // Answers once the hotspot switched: not on this thread, which
                // delivers all other requests too.
                coroutineScope?.launch {
                    val switching =
                        async { switchHotspot(device?.name ?: device?.address, newHotspotState) }
                    val result = withTimeoutOrNull(WRITE_RESPONSE_TIMEOUT_MS) { switching.await() }
                    if (responseNeeded) {
                        respondToWrite(
                            device,
                            requestId,
                            if (result ==
                                HotspotResult.OK
                            ) {
                                BluetoothGatt.GATT_SUCCESS
                            } else {
                                WRITE_FAILED
                            },
                        )
                    }
                }
            }

            @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
            override fun onCharacteristicReadRequest(
                device: BluetoothDevice?,
                requestId: Int,
                offset: Int,
                characteristic: BluetoothGattCharacteristic?,
            ) {
                val value =
                    when (characteristic?.uuid) {
                        HotspotProfile.CHARACTERISTIC_UUID -> {
                            hotspotValue(softApState.value)
                        }

                        HotspotProfile.NETWORK_CHARACTERISTIC_UUID -> {
                            networkMonitor.current().toBytes()
                        }

                        else -> {
                            null
                        }
                    }

                if (value == null) {
                    Timber.w("Unknown characteristic read request: ${characteristic?.uuid}")
                } else {
                    Timber.d(
                        "Characteristic ${characteristic?.uuid} read by ${device?.address} (${device?.name})",
                    )
                }

                sendReadResponse(device, requestId, offset, value)
            }

            @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
            override fun onDescriptorReadRequest(
                device: BluetoothDevice?,
                requestId: Int,
                offset: Int,
                descriptor: BluetoothGattDescriptor?,
            ) {
                // Some clients (Windows) read the client configuration before
                // they use a characteristic; without an answer they time out.
                val subscribers = subscribersOf(descriptor)
                val value =
                    when {
                        subscribers == null -> null
                        device in subscribers -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        else -> BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                    }

                if (value == null) {
                    Timber.w("Unknown descriptor read request: ${descriptor?.uuid}")
                }

                sendReadResponse(device, requestId, offset, value)
            }

            @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
            override fun onDescriptorWriteRequest(
                device: BluetoothDevice?,
                requestId: Int,
                descriptor: BluetoothGattDescriptor?,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray?,
            ) {
                val subscribers = subscribersOf(descriptor)
                if (subscribers == null) {
                    Timber.w("Unknown descriptor write request: ${descriptor?.uuid}")
                    if (responseNeeded) {
                        gattServer?.sendResponse(
                            device,
                            requestId,
                            BluetoothGatt.GATT_WRITE_NOT_PERMITTED,
                            0,
                            null,
                        )
                    }
                    return
                }

                val characteristicUuid = descriptor?.characteristic?.uuid
                when {
                    value?.contentEquals(
                        BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE,
                    ) == true -> {
                        Timber.d(
                            "Device ${device?.address} subscribed to notifications of $characteristicUuid",
                        )
                        device?.let { subscribers.add(it) }
                    }

                    value?.contentEquals(
                        BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE,
                    ) == true -> {
                        Timber.d(
                            "Device ${device?.address} unsubscribed from notifications of $characteristicUuid",
                        )
                        device?.let { subscribers.remove(it) }
                    }

                    else -> {
                        Timber.w("Unknown descriptor value: ${value?.joinToString()}")
                    }
                }

                updateNetworkMonitor()

                if (responseNeeded) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                }
            }

            override fun onNotificationSent(
                device: BluetoothDevice?,
                status: Int,
            ) {
                notificationSent?.complete(status)
            }
        }

    /** The subscribers of the characteristic whose client configuration this is. */
    private fun subscribersOf(descriptor: BluetoothGattDescriptor?): MutableSet<BluetoothDevice>? {
        if (descriptor?.uuid != HotspotProfile.DESCRIPTOR_UUID) return null
        return subscribedDevices[descriptor.characteristic?.uuid]
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun respondToWrite(
        device: BluetoothDevice?,
        requestId: Int,
        status: Int,
    ) {
        gattServer?.sendResponse(device, requestId, status, 0, null)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun sendReadResponse(
        device: BluetoothDevice?,
        requestId: Int,
        offset: Int,
        value: ByteArray?,
    ) {
        val server = gattServer ?: return
        when {
            value == null -> {
                server.sendResponse(
                    device,
                    requestId,
                    BluetoothGatt.GATT_READ_NOT_PERMITTED,
                    0,
                    null,
                )
            }

            offset > value.size -> {
                server.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, 0, null)
            }

            else -> {
                server.sendResponse(
                    device,
                    requestId,
                    BluetoothGatt.GATT_SUCCESS,
                    offset,
                    value.copyOfRange(offset, value.size),
                )
            }
        }
    }

    /** Follows the mobile network only while somebody subscribed to it. */
    private fun updateNetworkMonitor() {
        if (subscribedDevices[HotspotProfile.NETWORK_CHARACTERISTIC_UUID].isNullOrEmpty()) {
            networkMonitor.stop(this)
        } else {
            networkMonitor.start(this)
        }
    }

    private fun hotspotValue(state: Int): ByteArray =
        byteArrayOf(if (state == WifiManagerHidden.WIFI_AP_STATE_ENABLED) 0x01 else 0x00)

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun notifySubscribers(
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
    ) {
        for (device in subscribedDevices[characteristic.uuid].orEmpty()) {
            notificationMutex.withLock {
                val server = gattServer ?: return
                val sent = CompletableDeferred<Int>()
                notificationSent = sent
                val started =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        server.notifyCharacteristicChanged(device, characteristic, false, value) ==
                            BluetoothStatusCodes.SUCCESS
                    } else {
                        notifyCharacteristicChangedLegacy(server, device, characteristic, value)
                    }
                if (started) {
                    withTimeoutOrNull(NOTIFICATION_TIMEOUT_MS) { sent.await() }
                } else {
                    Timber.w("Could not notify ${device.address} of ${characteristic.uuid}")
                }
                notificationSent = null
            }
        }
    }

    // Android 12 and 12L: the value goes through the characteristic.
    @Suppress("DEPRECATION")
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun notifyCharacteristicChangedLegacy(
        server: BluetoothGattServer,
        device: BluetoothDevice,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
    ): Boolean {
        characteristic.value = value
        return server.notifyCharacteristicChanged(device, characteristic, false)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun start(
        encryption: Boolean,
        mitmProtection: Boolean,
    ) {
        gattServer = bluetoothManager?.openGattServer(context, callback)

        val permissions =
            when {
                encryption && mitmProtection -> {
                    BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED_MITM or
                        BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED_MITM
                }

                encryption && !mitmProtection -> {
                    BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED or
                        BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED
                }

                else -> {
                    BluetoothGattCharacteristic.PERMISSION_WRITE or
                        BluetoothGattCharacteristic.PERMISSION_READ
                }
            }

        val readPermission =
            when {
                encryption && mitmProtection -> {
                    BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED_MITM
                }

                encryption -> {
                    BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED
                }

                else -> {
                    BluetoothGattCharacteristic.PERMISSION_READ
                }
            }

        val characteristic =
            BluetoothGattCharacteristic(
                HotspotProfile.CHARACTERISTIC_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ or
                    BluetoothGattCharacteristic.PROPERTY_WRITE or
                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or
                    BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                permissions,
            ).apply {
                addDescriptor(BluetoothGattDescriptor(HotspotProfile.DESCRIPTOR_UUID, permissions))
            }

        val networkCharacteristic =
            BluetoothGattCharacteristic(
                HotspotProfile.NETWORK_CHARACTERISTIC_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ or
                    BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                readPermission,
            ).apply {
                addDescriptor(BluetoothGattDescriptor(HotspotProfile.DESCRIPTOR_UUID, permissions))
            }

        val service =
            BluetoothGattService(
                HotspotProfile.SERVICE_UUID,
                BluetoothGattService.SERVICE_TYPE_PRIMARY,
            ).apply {
                addCharacteristic(characteristic)
                addCharacteristic(networkCharacteristic)
            }

        gattServer?.addService(service)

        // A new scope for each start: stop() cancels the previous one.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        coroutineScope = scope

        scope.launch {
            softApState.collectLatest { state ->
                Timber.d("Notifying subscribers of hotspot state: $state")
                notifySubscribers(characteristic, hotspotValue(state))
            }
        }

        scope.launch {
            networkMonitor.info.collect { info ->
                notifySubscribers(networkCharacteristic, info.toBytes())
            }
        }

        Timber.d("GATT Server started with encryption=$encryption mitmProtection=$mitmProtection")
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun stop() {
        if (gattServer == null) return

        coroutineScope?.cancel()
        coroutineScope = null
        subscribedDevices.values.forEach { it.clear() }
        networkMonitor.stop(this)
        gattServer?.close()
        gattServer = null

        Timber.d("GATT Server stopped")
    }
}
