package xyz.ggorg.easyspot.service.server

import android.net.wifi.WifiManagerHidden
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.ggorg.easyspot.service.network.NetworkInfo
import xyz.ggorg.easyspot.service.softap.HotspotResult
import java.io.BufferedReader
import java.io.PipedInputStream
import java.io.PipedOutputStream

class ClassicSessionTest {
    private val status =
        MutableStateFlow(
            PhoneStatus(WifiManagerHidden.WIFI_AP_STATE_DISABLED, null, NetworkInfo.UNKNOWN),
        )
    private val toPhone = PipedOutputStream()
    private val fromPhone = PipedInputStream()
    private val reader: BufferedReader = fromPhone.bufferedReader()

    private fun withSession(
        setHotspot: suspend (Boolean) -> HotspotResult = { HotspotResult.OK },
        test: suspend () -> Unit,
    ) = runBlocking {
        withTimeout(5_000) {
            val session =
                ClassicSession(
                    PipedInputStream(toPhone),
                    PipedOutputStream(fromPhone),
                    status,
                    setHotspot,
                )
            val running = launch(Dispatchers.IO) { session.run() }
            test()
            toPhone.close()
            // Ends by itself once the client is gone
            running.join()
        }
    }

    private fun send(line: String) {
        toPhone.write(line.toByteArray())
        toPhone.flush()
    }

    private fun receive() = JSONObject(reader.readLine())

    @Test
    fun sendsTheStateAndItsChanges() =
        withSession {
            assertEquals("off", receive().getString("hotspot"))
            status.value = status.value.copy(softApState = WifiManagerHidden.WIFI_AP_STATE_ENABLED)
            assertEquals("on", receive().getString("hotspot"))
        }

    @Test
    fun answersRequestsWithTheirResult() =
        withSession({ if (it) HotspotResult.OK else HotspotResult.FAILED }) {
            receive()
            // Garbage in between and a line in two pieces
            send("nonsense\n{\"type\":\"set\",\"id\":1,")
            delay(50)
            send("\"hotspot\":true}\n")
            assertEquals(mapOf("type" to "result", "id" to 1, "ok" to true), fields(receive()))
            send("{\"type\":\"set\",\"id\":2,\"hotspot\":false}\n")
            assertEquals(
                mapOf("type" to "result", "id" to 2, "ok" to false, "error" to "hotspot-failed"),
                fields(receive()),
            )
        }

    @Test
    fun noticesADisconnectDuringARequest() =
        withSession({
            delay(60_000)
            HotspotResult.OK
        }) {
            receive()
            send("{\"type\":\"set\",\"id\":1,\"hotspot\":true}\n")
        }

    private fun fields(json: JSONObject): Map<String, Any> =
        json.keys().asSequence().associateWith {
            json.get(it)
        }
}
