package xyz.ggorg.easyspot.service.server

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import androidx.annotation.RequiresPermission
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import xyz.ggorg.easyspot.service.network.NetworkMonitor
import xyz.ggorg.easyspot.service.softap.HotspotResult
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Serves paired computers over classic Bluetooth (RFCOMM), see
 * [ClassicProtocol].
 *
 * It does the same as the BLE service, for computers that connect over BLE
 * slowly or not at all: a computer reaches a paired phone over classic
 * Bluetooth in about a second, without advertising, private addresses or a
 * cached list of services that may be out of date. The connection is encrypted
 * and open to paired devices only.
 */
class ClassicServer(
    private val context: Context,
    private val status: Flow<PhoneStatus>,
    private val networkMonitor: NetworkMonitor,
    private val switchHotspot: suspend (clientName: String?, enabled: Boolean) -> HotspotResult,
) {
    private companion object {
        const val FIRST_RETRY_MS = 500L
        const val MAX_RETRY_MS = 30_000L
    }

    private var scope: CoroutineScope? = null

    @Volatile
    private var serverSocket: BluetoothServerSocket? = null

    /** The connection of each computer, by address. */
    private val connections = ConcurrentHashMap<String, BluetoothSocket>()

    @Synchronized
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun start() {
        if (scope != null) return
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope
        newScope.launch { listen(newScope) }
    }

    @Synchronized
    fun stop() {
        val oldScope = scope ?: return
        scope = null
        oldScope.cancel()
        // Ends the blocking accept() and read() calls
        serverSocket?.closeQuietly()
        connections.values.forEach { it.closeQuietly() }
        Timber.d("Classic Bluetooth server stopped")
    }

    /** Listens for as long as the scope is active, again after any error. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun listen(scope: CoroutineScope) {
        var retryDelay = FIRST_RETRY_MS
        while (scope.isActive) {
            try {
                val adapter =
                    ContextCompat.getSystemService(context, BluetoothManager::class.java)?.adapter
                        ?: throw IOException("no Bluetooth adapter")
                adapter
                    .listenUsingRfcommWithServiceRecord(
                        ClassicProtocol.SERVICE_NAME,
                        ClassicProtocol.SERVICE_UUID,
                    ).use { server ->
                        serverSocket = server
                        Timber.d("Classic Bluetooth server listening")
                        while (scope.isActive) {
                            val socket = server.accept()
                            retryDelay = FIRST_RETRY_MS
                            scope.launch { serve(socket) }
                        }
                    }
            } catch (e: Exception) {
                // IOException when Bluetooth stops or restarts, or stop() was
                // called; SecurityException without the permission.
                if (!scope.isActive) return
                Timber.w("Classic Bluetooth server: ${e.message}, again in $retryDelay ms")
                delay(retryDelay)
                retryDelay = (retryDelay * 2).coerceAtMost(MAX_RETRY_MS)
            }
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private suspend fun serve(socket: BluetoothSocket) {
        val address = socket.remoteDevice.address
        val name = socket.remoteDevice.name ?: address
        Timber.d("$name connected over classic Bluetooth")
        // A computer has one connection: an older one is dead, just not noticed yet.
        connections.put(address, socket)?.closeQuietly()
        networkMonitor.start(socket)
        try {
            ClassicSession(socket.inputStream, socket.outputStream, status) { enabled ->
                switchHotspot(name, enabled)
            }.run()
        } catch (e: IOException) {
            Timber.w("Connection of $name: ${e.message}")
        } finally {
            networkMonitor.stop(socket)
            connections.remove(address, socket)
            socket.closeQuietly()
            Timber.d("$name disconnected")
        }
    }

    private fun AutoCloseable.closeQuietly() {
        try {
            close()
        } catch (e: IOException) {
            Timber.d("Closing: ${e.message}")
        }
    }
}
