package xyz.ggorg.easyspot.service.server

import java.util.UUID

object HotspotProfile {
    val SERVICE_UUID: UUID = UUID.fromString("7baad717-1551-45e1-b852-78d20c7211ec")

    val CHARACTERISTIC_UUID: UUID = UUID.fromString("47436878-5308-40f9-9c29-82c2cb87f595")

    /**
     * Mobile network type and signal strength: read and notify, format in
     * [xyz.ggorg.easyspot.service.network.NetworkInfo].
     */
    val NETWORK_CHARACTERISTIC_UUID: UUID = UUID.fromString("d14b185a-14ad-4470-a3b9-76b2ac5a9822")

    val DESCRIPTOR_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
}
