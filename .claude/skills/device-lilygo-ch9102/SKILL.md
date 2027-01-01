---
name: device-lilygo-ch9102
description: The LILYGO T3 v1.6.1 LoRa board (ESP32-PICO-D4, SX1278 433 MHz, OLED) on a CH9102 USB bridge (USB 1a86:55d4, serial 5C8D055551, /dev/ttyACM0). Use when this board is connected, when asked about the LILYGO or the CH9102 plate, before flashing it, or when reading its USB log.
---

# LILYGO T3 v1.6.1

## Identity

- Chip ESP32-PICO-D4, 4 MB embedded flash, MAC `f0:24:f9:b0:20:00`. Node id `62DE`, BLE `FMIW-62DE`.
- USB `1a86:55d4`: `/dev/serial/by-id/usb-1a86_USB_Single_Serial_5C8D055551-if00` (`/dev/ttyACM0`).
- Radio SX1278, run at 434.5 MHz. OLED SSD1306 at 0x3C.

## Pins

LoRa SCK 5, MISO 19, MOSI 27, NSS 18, RST 23, DIO0 26, DIO1 33. OLED SDA 21, SCL 22.
GPIO 16/17 belong to the embedded flash: never drive them.

## Firmware

`radio_extensions/lora_bridge`, env `node` (one binary, the board is detected by chip). Build,
flash and log commands: `radio_extensions/README.md`. Flash backup from before our firmware:
`~/fmiw-flash-backup/` on the user's machine.

## Source

Setup chat (Ukrainian; private, needs the user's login in Chrome):
https://claude.ai/chat/2ed713e1-8dbe-3a31-8173-453d3ef11934. It covers BOTH boards: pins are in its
`main.cpp`, the Wi-Fi Long Range node in `fmiw_node_esp32`.
