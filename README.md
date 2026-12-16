# EasySpot

An Android app that allows you to turn on (or off) your hotspot remotely via Bluetooth - think Apple
Continuity, but for everyone!

## Requirements

- An Android phone
    - with Android 12 or higher
    - with Bluetooth Low Energy (BLE) advertising support
    - with [Shizuku](https://shizuku.rikka.app/) or a Shizuku-compatible app (such as
      [Shizako](https://github.com/cr1437/Shizako)) installed and running
- [The client program](./pyclient) on a computer with Bluetooth Low Energy
  or [nRF Connect Mobile](https://www.nordicsemi.com/Products/Development-tools/nRF-Connect-for-mobile)
  on another BLE-capable phone

## Setup

1. Install and set up [Shizuku](https://shizuku.rikka.app/) or a Shizuku-compatible app
2. Install the EasySpot app
   from [GitHub Releases](https://github.com/GGORG0/EasySpot/releases/latest)
3. Open the app and grant all permissions
4. Follow the instructions in [the client's README](./pyclient/README.md) to set up the client
   program

## TODO

- Android 11 and lower support
- More robust, Rust-based client with a system tray icon and WiFi auto-connection
- Android client
- More hotspot control methods for improved reliability on different OS versions
- About menu

## BLE API

This app exposes a BLE GATT service to allow remote control of the hotspot.

- Service UUID: `7baad717-1551-45e1-b852-78d20c7211ec`
- Status characteristic UUID: `47436878-5308-40f9-9c29-82c2cb87f595`
    - Properties: Write, Read, Notify
    - Values: `[0x00]` (hotspot off), `[0x01]` (hotspot on)
- Network characteristic UUID: `d14b185a-14ad-4470-a3b9-76b2ac5a9822`
    - Properties: Read, Notify
    - Value: the phone's mobile network as its status bar shows it, one byte per field:
        1. format version: `0x01`
        2. signal level: `0` (none) to `4` (full)
        3. network type of the mobile data connection, an Android
           [`TelephonyManager.NETWORK_TYPE_*`](https://developer.android.com/reference/android/telephony/TelephonyManager#NETWORK_TYPE_UNKNOWN)
           value: `13` LTE, `20` 5G, `0` unknown or no service
        4. override network type, an Android
           [`TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_*`](https://developer.android.com/reference/android/telephony/TelephonyDisplayInfo#OVERRIDE_NETWORK_TYPE_NONE)
           value: `3` when the phone shows 5G on top of LTE, `0` for none
    - Later versions only append fields: read the ones you know and ignore the rest.
    - The app follows the network only while a client is subscribed to notifications. Clients
      that do not know this characteristic are not affected by it.

The app's settings (gear icon in the top right) allow you to configure the security options (
encryption, MITM protection) - it's set to encrypted (pairing required) without MITM protection by
default.

Implementation details can be found in [
`xyz.ggorg.easyspot.service.server`](./app/src/main/java/xyz/ggorg/easyspot/service/server).

## Classic Bluetooth API

The app also offers the same over classic Bluetooth (RFCOMM), to paired devices only and always
encrypted. Computers connect to a paired phone this way in about a second, while some take long or
fail over BLE. It needs no advertising.

- Service UUID: `b3c1f0a4-6f0e-4d0b-9a53-5b1d6a7c2e10` (look up the channel over SDP on every
  connection, it changes)
- Messages: one JSON object per line, in UTF-8. Ignore types and fields you do not know.
- The phone sends its state on connection and whenever it changes:
    ```json
    {"type":"state","protocol":1,"hotspot":"on","problem":null,"network":{"level":3,"type":13,"override":0}}
    ```
    - `hotspot`: `on`, `off`, `turning-on`, `turning-off`, or `unknown` while there is a problem
    - `problem`: why the hotspot cannot be switched now (`shizuku-not-running`,
      `shizuku-no-permission`), or `null`
    - `network`: the fields of the BLE network characteristic
- To turn the hotspot on or off, send `set` with a number of your choice as the `id`. The phone
  answers once the hotspot is in that state, or with the reason it is not (a `problem`, or
  `hotspot-failed`):
    ```json
    {"type":"set","id":1,"hotspot":true}
    {"type":"result","id":1,"ok":true}
    {"type":"result","id":1,"ok":false,"error":"shizuku-not-running"}
    ```
- A device has one connection at a time: a new one replaces the old one.

Unlike the BLE service, this one also runs while Shizuku does not, so that clients can tell what is
wrong.

## License and Credits

This project is licensed under the [GNU GPL v3](./LICENSE).

Big thanks to [supershadoe's Delta project](https://github.com/supershadoe/delta) (licensed
under [BSD-3-Clause](https://github.com/supershadoe/delta/blob/main/LICENSE))! Some code,
specifically related to hidden API hotspot control, has been adapted from there.

This project also uses:

- [Shizuku](https://github.com/RikkaApps/Shizuku)
- [HiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass)
- [HiddenApiRefine](https://github.com/RikkaApps/HiddenApiRefinePlugin)
- [Timber](https://github.com/JakeWharton/timber/)
