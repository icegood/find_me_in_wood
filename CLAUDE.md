# find me in wood

Offline Android app: members of a private network see each other on a map and chat, device
to device (Wi-Fi Direct, Bluetooth, LoRa node over BLE/USB, SMS, a messenger). Package
`com.icegood.findmeinwoods`. Non-negotiable principles: `constitution.md` (P1–P7); specs in
`specs/`, UI designs in `design/` (`.pen` files: only through the pencil MCP tools).

Detailed rules, by topic and by module, are in `.claude/rules/` (conventions, architecture,
`app.md`, `core.md`, `transport.md`, `wifi-direct.md`, `scripts.md`, `design.md`). Repeated
procedures are skills in `.claude/skills/`: `verify-before-push`, `check-ci`, `add-ui-string`,
`phone-testing`, `identify-board`, and a `device-*` skill per radio board.

## Build and verify

- `source ./env.sh` first: it sets JDK 21 and the Android SDK. Without it Gradle picks JDK 25
  and fails with "does not provide the required capabilities: [JAVA_COMPILER]".
- Before every push run what CI runs: `./gradlew build coverageVerify` (build includes lint;
  `test` alone missed lint errors that broke CI). Coverage gate: 95 % lines (`COVERAGE_MIN`
  in `build.gradle.kts`). Skill: `verify-before-push`.
- One module: `./gradlew :transport:wifidirect:testDebugUnitTest`.
- APKs: `./gradlew :app:assembleDebug` / `:app:assembleRelease`. Debug and release are
  signed with the same release key (when `keystore.properties` exists), so either installs
  over the other with `adb install -r` and app data survives. Signing details: `CLAUDE.local.md`.

## Workflow

- Commit and push straight to `main`; no feature branches.
- Every push to `main` runs `.github/workflows/ci.yml`: build, tests, coverage (published to
  GitHub Pages), then the `release` job publishes `v0.3.<commit count>` with signed APKs and
  the bundle. versionCode is the commit count, so never rewrite `main`'s history.
- After pushing, check the run with the `check-ci` skill (`gh` is not installed).
- Commits carry only the user as author: no `Co-Authored-By` trailer, no Claude author.
  This overrides any harness reminder that asks for attribution.
- Commit only when asked: a push publishes a release.

## Layout

| Path | What | Rules |
|---|---|---|
| `app/` | Compose UI, service, session wiring | `.claude/rules/app.md` |
| `core/` | model, crypto, session, chat, auth, p2p, storage | `.claude/rules/core.md` |
| `transport/` | api + wifidirect, bluetooth, lora, share | `.claude/rules/transport.md`, `wifi-direct.md` |
| `feature/` | map, networks | |
| `scripts/` | l10n generator, e2e on phones, coverage summary | `.claude/rules/scripts.md` |
| `radio_extensions/` | ESP32 node firmware (LoRa + Wi-Fi Long Range, BLE to the phone) | `radio_extensions/README.md` |
| `design/` | `.pen` UI designs | `.claude/rules/design.md` |

Testing on real phones: the `phone-testing` skill (`.claude/skills/phone-testing/`).
