# Architecture

Non-negotiable principles are in `constitution.md` (P1–P7). This file says how the code
follows them.

## Module dependencies

- `transport/api` is the seam. Core, crypto and UI depend only on it (P3). Adding a transport
  must not change `core/`, crypto or UI.
- `core/` holds `model`, `crypto`, `session`, `chat`, `auth`, `p2p`, `storage`. `model`,
  `crypto` and `session` are pure Kotlin and JVM-tested (P6). No Android types in them beyond
  what `session` already wires.
- `app/` is Compose UI, the foreground service and session wiring.
- `feature/` holds the map and networks features.
- `scripts/` holds the l10n generator, the phone e2e script and the coverage summary.

## Cross-cutting rules

- **Secrets (P2):** every frame is AEAD encrypted and authenticated. Frames failing auth are
  dropped and counted, never logged. Keys never leave the device and never go into logs.
- **Location (P5):** GNSS position is broadcast only while sharing is enabled for that
  network. Peer history older than 24 h is purged.
- **Battery (P7):** foreground services show a persistent notification whenever radios or GNSS
  run.
- **Relay (P4):** relaying never decrypts anything for non-members and never rebroadcasts frames
  that fail AEAD.

Module detail: `app.md`, `core.md`, `transport.md`, `wifi-direct.md`, `scripts.md`.
