---
paths:
  - "transport/lora/**"
  - "specs/001-secure-network-gnss-beacons/transport-protocols.md"
---

# LoRa node (transport/lora)

The phone never touches LoRa. `RadioDevice` (one per device; `RadioDevices` holds them all) talks through `LoraNodeLink` (a byte pipe) to
the member's own node, which runs Meshtastic or RadioLib firmware and owns modulation,
addressing, meshing and retries (constitution P3, opaque pipe). Hardware choices below are for
whoever builds or buys a node; app code must not depend on them.

## App side (already in code)

- `BleNodeLink`: Nordic UART Service `6e400001-…`, write-without-response TX, notify RX, MTU
  requested ≥185 B; smaller MTU falls back to 2-byte length-prefix chunking (`specs/001-secure-network-gnss-beacons/plan.md`).
- One GATT connection per node: a second one doubles every notification and scrambles frames longer than
  one packet (seen on a JAD-LX9, 2027-01-02: 28 frames delivered, none decoded).
- `UsbSerialLink`: usb-serial-for-android (CH340, CP210x, FTDI, CDC-ACM), 115200 8N1.
- `StreamFramer`: `0x464D` magic + `[u16be len][frame]`, lets the stream resync after reconnects.
- `RadioDevices.transports()`: one transport per radio kind (`LORA`, `WIFI_LONG`) whichever device carries it;
  `wanted` = the devices the user picked per member (`DevicePicks` in the app).
- `TransportId.WIFI_LONG` is unknown to apps before v0.3.110, which drop a whole beacon naming it: it goes
  only in `LinkCtl.xOffers` / `xSel` / `LinkAck.x` (`forWire`). Any further transport must do the same.
- `NodeControl`: control texts on the same link (magic `0x4643`): settings the node describes itself, and its
  log. Keep the app free of radio knowledge; commands are in `radio_extensions/README.md`.
- Watchdog, backoff reconnect and bounded TX queue: `specs/001-secure-network-gnss-beacons/transport-protocols.md`.

## Node hardware (reference, from a general ESP32 + LoRa guide)

Our nodes run `radio_extensions/lora_bridge` (434.5 MHz SF9 plus Wi-Fi Long Range). The rest is
general advice, not verified on our devices. Check the board's schematic before wiring.

| Module | Chip | Interface | Band | Note |
|---|---|---|---|---|
| RFM95W / HopeRF RFM95 | SX1276 | SPI | 868 / 915 MHz | many examples online |
| Ra-02 | SX1278 | SPI | 433 MHz | cheap, good for sensors |
| E220 / E22 (Ebyte) | SX1262 | UART | 868 / 915 MHz | fewer wires, pricier |
| E32 (Ebyte) | SX1278 | UART | 433 MHz | simplest UART wiring |

- Prefer a ready board (TTGO LoRa32, Heltec WiFi LoRa 32) over a bare WROOM-32: the module is
  already mounted and the 1.27 mm pitch is hard to hand-solder.
- Power: 3.3 V only, never 5 V. The radio draws up to ~120 mA while transmitting; ESP32 Wi-Fi
  can peak near 500 mA. Use a stable 3.3 V rail with decoupling caps at the module. Brown-outs
  cause SPI faults and hangs.
- Antenna: always fitted, 50 Ω, matched to the band. Transmitting without one can damage the PA.
- Pins of our two boards: skills `device-lilygo-ch9102` and `device-esp32-wroom-ra02`. Avoid GPIO 6–11
  (SPI flash), and 16/17 on ESP32-PICO chips.
- Range and rate: roughly 2–5 km urban, 10+ km line of sight with a good antenna; ~0.3–50 kbit/s.
  Suited to telemetry and short chat, not video.
- Regulation: check the rules for the band where it is used. 868 MHz often has a duty-cycle
  limit (e.g. 1 %), which caps how often a node may transmit.
- Alternatives for longer range: Meshtastic or LoRaWAN (ready stacks on ESP32 + LoRa; Meshtastic
  is mesh with no subscription); LTE/NB-IoT modules (SIM7600, SIM7080) need a SIM, a tariff and
  more power; Wi-Fi with a directional antenna gives km range at high current.
