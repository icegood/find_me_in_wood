---
name: device-esp32-wroom-ra02
description: The ESP32-WROOM DevKit with a wired Ra-02 (SX1278, 433 MHz) LoRa module, on a CH340 USB bridge (1a86:7523, /dev/ttyUSB0). Use when this board is connected, when asked about the ESP32-WROOM or Ra-02 setup, before flashing it, or when reading its USB log.
---

# ESP32-WROOM DevKit + Ra-02

## Identity

- Chip ESP32-D0WD-V3, 4 MB flash, MAC `1c:69:20:31:6b:5c`. Node id `9BF7`, BLE `FMIW-9BF7`.
- USB `1a86:7523`: `/dev/serial/by-id/usb-1a86_USB_Serial-if00-port0` (`/dev/ttyUSB0`). The CH340 has no
  serial number, so a second CH340 board would look the same: check the MAC.
- Long reads at 230400 baud and above failed with corrupt data (2027-01-01): use 115200 for reads.

## Wiring (from the setup chat's `main.cpp`)

| Ra-02 | GPIO |
|---|---|
| SCK | 4 |
| MISO | 16 |
| MOSI | 17 |
| NSS | 5 |
| RST | 15 |
| DIO0 (yellow wire) | 2 (also the blue LED: lights on a received packet) |

The yellow wire may be connected only when the firmware leaves GPIO2 (D2) an input, as
`lora_bridge` does. Firmware that drives D2 as an LED fights the radio's output: unplug the wire
before flashing such firmware. Without it LoRa cannot receive and every send ends in
`TX error … check the DIO0 wire`; Wi-Fi still works.

3.3 V only. Antenna fitted before power-up. The generic VSPI map (18/19/23/5/14/26) in the
other chat below is NOT how this board is wired.

## Firmware

`radio_extensions/lora_bridge`, env `node` (one binary, the board is detected by chip). Build,
flash and log commands: `radio_extensions/README.md`. Flash backup from before our firmware:
`~/fmiw-flash-backup/` on the user's machine.

## Source

- Pins and firmware: https://claude.ai/chat/2ed713e1-8dbe-3a31-8173-453d3ef11934 (private, Ukrainian).
- General module advice only: https://claude.ai/share/435bb136-d179-4094-8d69-5b4c01037d34
