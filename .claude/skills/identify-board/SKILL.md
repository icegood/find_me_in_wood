---
name: identify-board
description: Identify a connected microcontroller board (LILYGO T-Display, TTGO/LILYGO LoRa32, T-Beam, Heltec, bare ESP32 DevKit) and its radio before flashing radio_extensions firmware. Use when a new plate is connected, when asked what board or chip is on USB, or before adding a board to radio_extensions/lora_bridge.
---

# Identify a board

Never flash before the board and radio are identified. Wrong pins keep the radio silent, and
a wrong flash can overwrite a working board.

## 1. Is it on USB, and can we open it?

```sh
lsusb
ls -l /dev/serial/by-id/ /dev/ttyACM* /dev/ttyUSB* 2>/dev/null
dmesg | grep -iE 'usb|tty|cdc_acm|error -71' | tail -20   # or journalctl -k -b
id -nG | tr ' ' '\n' | grep -x dialout                    # must print dialout
```

- `1a86:55d4` "USB Single Serial" is a WCH CH9102 USB-serial bridge (common on ESP32 boards).
  It binds to `cdc_acm` as `/dev/ttyACMn`. Other IDs: `10c4` CP210x, `1a86:7523` CH340, `0403` FTDI.
- `error -71` / "device descriptor read" on a port means a charge-only cable, a bad port or a
  faulty board. Try another cable first.
- No `dialout` membership: add it with `sudo usermod -aG dialout $USER`, then restart.

## 2. Read the chip

`esptool` lives in `~/.venvs/fmiw/bin/` on this machine.

```sh
esptool --port /dev/ttyACM0 chip-id          # chip type (ESP32, ESP32-S3, ESP32-C3...)
esptool --port /dev/ttyACM0 flash-id         # flash size and vendor
```

If the board doesn't reset into the bootloader automatically, hold BOOT while starting the
command. Read-only commands only: no `write-flash`, `erase-flash` or `erase-region` until the
board is identified and the user confirms.

## 3. Identify the board model

- Read the silkscreen on the board: brand plus model, e.g. `LILYGO`, `T-Display`, `TTGO LoRa32`,
  `T-Beam`, `T3 V1.6.1`, `Heltec WiFi LoRa 32`. The version string matters: pins change by revision.
- Find the radio chip: an SX1276/SX1278 (433/868/915 MHz) or SX1262 (E22-type). Its part number is
  printed on the shield or near the antenna connector.
- Known boards have a `device-*` skill. The firmware has one env, `node`, and picks pins by chip model
  (`PINS_T3`, `PINS_RA02` in `main.cpp`): a new board needs its own pin set there.
- Record the result: model, revision, chip, radio, frequency band, and port.
  The user should confirm it before any flashing.

## Sources

- LILYGO's own product pages and GitHub repositories publish schematics and pin maps per revision.
- Pin maps for the radio must come from the board's schematic, or from the
  source that describes this exact board, never from a generic example.

## Power check before the first connection

For a new board, measure with a multimeter that the 5 V and 3.3 V rails are not shorted to GND
before powering up with an external module attached.
