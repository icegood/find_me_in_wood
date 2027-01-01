# radio_extensions

Firmware for the radio nodes: `phone <-BLE-> node <-LoRa + Wi-Fi Long Range-> node <-BLE-> phone`.
`lora_bridge/` is one PlatformIO project and one binary for both boards (LILYGO T3 v1.6.1, ESP32
DevKit + Ra-02); pins are chosen at boot by chip model. Boards: the `device-*` skills.

## How it works

- **Phone:** Nordic UART Service, as `BleNodeLink` expects. BLE name `FMIW-<node id>`. A zero byte every
  10 s keeps the app's 30 s watchdog quiet. USB carries only the log, so `UsbSerialLink` does not work
  with this firmware.
- **Frames:** never read. Cut into 240-byte parts, sent twice over LoRa (once when
  longer than 960 bytes or when little legal airtime is left) and 4 times over Wi-Fi.
  A node never starts a LoRa packet over one it hears, and after its own
  packet stays quiet for 1.2-2 s, longer than any packet (`ChannelAccess`). First copies go before repeats.
  The receiver joins parts from either radio and delivers each frame once. Limit: 4096 bytes.
- **Discovery:** each node pings over LoRa (~10 s) and Wi-Fi (~1 s). Any packet means found; silence
  means lost (LoRa 45 s, Wi-Fi 10 s).
- **Radio:** LoRa 434.5 MHz, SF9, 125 kHz, sync 0x12, at most 10 % duty cycle. Wi-Fi: ESP-NOW broadcast,
  Espressif Long Range 250 kbit/s, channel 1. The same on every node.
- LoRa power is 2 dBm (`LORA_POWER_DBM` in `platformio.ini`); up to 10 for the field.

## Connect a phone

In the app, not in Android's Bluetooth settings: Settings -> LoRa node -> Choose node -> `FMIW-<id>`, a
different node for each phone ("auto" may put both phones on one node). The choice is read when the
session starts, so restart the app. Then Peers -> the link menu of the peer -> allow LoRa on both phones;
allow nothing else to be sure the traffic goes through the nodes.

## Commands

```sh
cd radio_extensions/lora_bridge && export PATH=$HOME/.venvs/fmiw/bin:$PATH
pio test -e native                                   # protocol tests, no hardware
pio run -e node -t upload --upload-port /dev/ttyACM0
python -m serial.tools.miniterm /dev/ttyACM0 115200  # log, exit with Ctrl+]
```

Self-test: type `w 500`, `l 500` or `b 500` and Enter in the log terminal to send a 500-byte test frame
over Wi-Fi, LoRa or both; the other node logs `TEST OK` or `TEST BAD`. Test frames never reach a phone.

Log: `+++ FOUND 62DE over LoRa`, `--- LOST …`, and every 10 s a summary where `62DE -48/-50` means
"I hear 62DE at -48 dBm, it hears me at -50".
