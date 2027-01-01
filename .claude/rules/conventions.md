# Development conventions

- **Diagnostics:** `DebugLog.d { "…" }` (`transport/api`), one logcat tag `icegood.fmiw` for
  everything, no per-class tags. Self-describing messages ("wifi direct: …", "rx mgmt …").
  The sink is plugged only in debug builds (`FmiwApp`): release builds log nothing, so use a
  debug build to read the app's log on a phone. Keep useful diagnostics after debugging
  instead of deleting them.
- **One network per phone:** one network is active per phone at a time (a product decision):
  don't design for parallel sessions. A fixed frame port (TCP 8765) and one P2P group per
  phone are fine.
- **Platform seam:** platform calls sit behind a `*Wiring` seam per transport; decision logic
  stays plain Kotlin and JVM-testable (constitution P6).
- **State machines in comments:** class comments draw the state machines (Wi-Fi Direct,
  Bluetooth, LoRa, messenger). Keep them in sync with the code.
- **UI strings:** come from `scripts/l10n/` (see `scripts.md`). Don't edit generated
  `strings.xml` by hand. Use the `add-ui-string` skill.
- **Controls:** see `app.md` (`SwitchRow`, radio switches).
- **Tests:** JVM tests for pure Kotlin; radio code is tested by subclassing its wiring (`open`
  methods) or a `FakeTransport`, never by touching Android.
