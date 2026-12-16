package xyz.ggorg.easyspot.service.server

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import xyz.ggorg.easyspot.service.softap.HotspotResult
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Talks to one client over an open connection, see [ClassicProtocol]. Knows
 * nothing about Bluetooth.
 */
class ClassicSession(
    private val input: InputStream,
    private val output: OutputStream,
    private val status: Flow<PhoneStatus>,
    private val setHotspot: suspend (Boolean) -> HotspotResult,
) {
    private val writing = Mutex()

    /**
     * Runs until the client disconnects. Blocks a thread while it waits for the
     * client: close the connection to end it.
     */
    suspend fun run() =
        withContext(Dispatchers.IO) {
            coroutineScope {
                launch { follow() }
                try {
                    while (true) {
                        val line = readLine() ?: break
                        when (val request = ClassicProtocol.parseRequest(line)) {
                            // In its own coroutine: keep reading, to notice a disconnect.
                            is ClassicProtocol.SetHotspot -> launch { answer(request) }

                            null -> Timber.w("Unknown request: ${line.take(100)}")
                        }
                    }
                } catch (e: IOException) {
                    Timber.d("Connection ended: ${e.message}")
                }
                coroutineContext.cancelChildren()
            }
        }

    private suspend fun follow() =
        status.distinctUntilChanged().collect {
            send(ClassicProtocol.state(it))
        }

    private suspend fun answer(request: ClassicProtocol.SetHotspot) {
        val result = setHotspot(request.enabled)
        send(ClassicProtocol.result(request.id, result))
    }

    private suspend fun send(message: String) {
        writing.withLock {
            try {
                output.write((message + "\n").toByteArray())
                output.flush()
            } catch (e: IOException) {
                // The reader notices too and ends the session.
                Timber.d("Could not send: ${e.message}")
            }
        }
    }

    /** The next line, or null at the end of the stream. */
    private fun readLine(): String? {
        val line = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            when {
                byte == -1 -> return null
                byte == '\n'.code -> return line.toString(Charsets.UTF_8.name())
                line.size() >= ClassicProtocol.MAX_LINE_BYTES -> throw IOException("line too long")
                else -> line.write(byte)
            }
        }
    }
}
