---
paths:
  - "app/**"
---

# app/

- `FmiwApp` plugs `DebugLog` into `Log.d` only when `BuildConfig.DEBUG`.
- Settings → Diagnostics → Show logs (`LogDialog`, debug builds): node, link and app log live on
  screen, from `LogBook` (the last 500 lines of each, 3000 of the app's, in memory). Its member filter finds
  lines by the member's 8-digit id: write that id in every log line about a member.
- `SessionService` owns the running session (foreground service, constitution P7);
  `SessionBus` carries its state to the UI. `MainActivity` hosts the tabs (Map, Networks,
  Chat, Peers, Discover, Settings); the Peers tab is `feature.map.PeerList`.
- Version: `versionCode` = commit count, `versionName` = `0.3.<count>` (`build.gradle.kts`).
- Signing: release config from repo-root `keystore.properties` (gitignored); without it the
  release APK is unsigned with a warning, never debug-signed. The debug build uses the same
  release key when present. Details: `CLAUDE.local.md`.
- Strings: generated from `scripts/l10n/app.<lang>.txt`; edit those, then run the generator.
- Controls: an on/off feature is a `SwitchRow` (`SwitchRow.kt`: whole row toggleable with
  the switch role, 48 dp minimum, hint underneath), never a Button pair. Multi-choice settings
  (theme, Wi-Fi Direct band) use `SingleChoiceSegmentedButtonRow`.
- Radio switches (Wi-Fi, Bluetooth, Location in `RadioSwitches` and `DiscoveryBlockers`)
  show the polled system state and never flip themselves: a tap only starts the system intent
  from `RadioToggles` (plain Kotlin, the one place that maps radio + SDK to an intent action).
