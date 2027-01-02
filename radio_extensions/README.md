# radio_extensions

Firmware for the radio nodes: `phone <-BLE-> node <-LoRa + Wi-Fi Long Range-> node <-BLE-> phone`.
`lora_bridge/` is one PlatformIO project and one binary for both boards (LILYGO T3 v1.6.1, ESP32
DevKit + Ra-02); pins are chosen at boot by chip model. Boards: the `device-*` skills.

## How it works

- **Phone:** Nordic UART Service, as `BleNodeLink` expects. BLE name `FMIW-<node id>`. A zero byte every
  10 s keeps the app's 30 s watchdog quiet. On USB the board prints a text log, until a phone there (`UsbSerialLink`) speaks
  first: then USB carries frames like BLE, until the phone is silent for 90 s.
- **Frames:** never read. The phone sends each for one radio (`0x46 0x4C` LoRa, `0x46 0x57` Wi-Fi) or both (`0x46 0x4D`);
  towards the phone `via LoRa` or `via Wi-Fi` goes before each. Cut into 240-byte parts, sent twice over LoRa (once when
  longer than 960 bytes or when little legal airtime is left) and 4 times over Wi-Fi.
  A node never starts a LoRa packet over one it hears, and after its own
  packet stays quiet for 1.2-2 s, longer than any packet (`ChannelAccess`). First copies go before repeats.
  The receiver joins parts from either radio and delivers each frame once. Limit: 4096 bytes.
- **Discovery:** each node pings over LoRa (~10 s) and Wi-Fi (~1 s). Any packet means found; silence
  means lost (LoRa 45 s, Wi-Fi 10 s).
- **Radio:** LoRa 434.5 MHz, SF9, 125 kHz, sync 0x12, at most 10 % duty cycle. Wi-Fi: ESP-NOW broadcast,
  Espressif Long Range 250 kbit/s, channel 1. The same on every node.
- Power is a setting, kept in flash: LoRa 2-10 dBm (first value `LORA_POWER_DBM` in `platformio.ini`),
  Wi-Fi 2-18 dBm. Change it in the app (Settings -> Radio device) or over USB.
- The same place in the app shows the signal now / how the other node hears us, its average and lowest, and
  the frames in/out of the last `window` minutes (a setting, 10 at first).
- The OLED (LILYGO) turns a page every `page_time` seconds (a setting, 1-60, 5 at first): 1 = this node (phone and its signal, power, nodes heard, frames
  in/out), 2 = its settings, log lines kept and free memory, then one page per node heard within the window (up to 5): which radio reaches it (LoRa, WiFi, both
  or lost), signal now / how it hears us, average and lowest per radio. `screen` in a USB terminal prints
  the pages.
- A ping names one node its sender hears, each in turn, so with several nodes around every one learns how it
  is heard.

## Control channel

Text commands beside the app frames (`0x46 0x43 | u16be length | text`), over BLE or USB; in a USB terminal
type them as plain lines. Code: `Control` in `protocol.h`, `NodeControl.kt` in the app.

| Command | Answer |
|---|---|
| `hello` | `node <id> <firmware> <boot>`, then a `setting` line for each setting |
| `set lora_power 10` | `setting lora_power 10 2 10 dBm` (value, min, max, unit) or `error ...` |
| `hello` and `stats`, too | `radio <name> <ok\|error> <detail>` per radio; the advertising packet lists the working ones (`advertiseRadios`) |
| `stats` | `stats <minutes> <in> <out>`, then `signal <radio> <now> <back> <average> <lowest>` per radio (0 = unknown) |
| `log <boot> <from>` | `line <number> <uptime ms> <text>` ..., `end <next> <newest> <uptime ms> <boot>` |

A new setting needs only a row in `settings[]` and its effect in `runControl`; the app shows it by itself.
BLE has no pairing: anyone near the node can change its settings, within their limits.

Logs: the node keeps its last 48 lines. Debug builds of the app read them every 30 s into the link log
(`Download/FindMeInWood`, event `node`). Members send events and the newest `stat` line to the network's
master every 5 min while they hear it, encrypted and without positions, so the master's log has every node.

## Connect a phone

In the app, not in Android's Bluetooth settings: Settings -> Radio device -> Add device -> `FMIW-<id>`. A
phone can have several; a board serves one phone. Then Peers -> the link menu of the peer -> allow LoRa or
Wi-Fi Long Range on both phones, and with several devices pick there which one carries it; allow nothing
else to be sure the traffic goes through the nodes.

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
