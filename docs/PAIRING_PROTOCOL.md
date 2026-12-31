# SovereignTV QR Pairing & mTLS Protocol

SovereignTV uses **QR code pairing + pinned mutual TLS + Protobuf** so the Flutter companion app connects directly to the TV on your LAN with zero cloud relay and zero manual IP/code typing.

## Two-QR First-Run Onboarding

When the TV shows its pairing screen, display **two clearly separated QR codes** side by side:

1. **Get Companion App (Step 1):** Points directly to the official GitHub Releases page so anyone in the household can install the APK without typing a URL:
   ```text
   https://github.com/Milestones-Media-Group-LLC/SovereignTV/releases/latest
   ```
   *(Optional later: swap to F-Droid or a Play Store / TestFlight link once published.)*
2. **Pair This TV (Step 2):** Contains the single-use, expiring `sovereigntv://pair?...` URI with the TV's pinned TLS certificate fingerprint. Scanned *inside* the Companion app.

## Pairing Flow

```mermaid
sequenceDiagram
    participant TV as SovereignTV (Kotlin TV)
    participant Phone as Companion (Flutter)

    Note over TV: Generate short-lived single-use pairing_token<br/>& load Keystore EC cert fingerprint
    TV->>TV: Render QR code (sovereigntv://pair?...)
    Phone->>TV: Scan QR code (reads host, port, tv_cert_fp, token)
    Phone->>TV: Open mTLS connection (pinning tv_cert_fp — no TOFU)
    Phone->>TV: PairRequest (Protobuf: token, phone_id, phone_cert_fp)
    TV->>TV: Show on-screen Allow / Deny prompt (physical presence)
    TV-->>Phone: PairResponse (approved = true)
    Note over TV,Phone: Phone cert fingerprint stored in TV Keystore-backed allowlist.<br/>All future commands use pinned mTLS + Protobuf.
```

## QR URI Format

Compact URI (easy to scan from across a living room on a 1080p/4K TV):

```text
sovereigntv://pair?v=1&id=<device_id>&name=<url_encoded_name>&host=<lan_ip>&port=8766&fp=<sha256_hex>&tok=<single_use_token>&exp=<epoch_ms>
```

## Security Invariants (Learned from `tv-hero`)
- **No silent pairing:** Scanning the QR code alone is insufficient — a person in the room must press **Allow** on the TV.
- **No TOFU MitM:** The TV certificate SHA-256 fingerprint travels inside the QR code and is pinned on the very first TLS handshake.
- **Verified app updates:** GitHub Releases publishes a `SHA256SUMS` file alongside signed APKs so downloads and companion-pushed updates can be verified before install.
- **Loosening requires Admin PIN; tightening never does:** Locking the TV, starting curfew, or revoking a phone requires zero PIN delay; extending time or unblocking apps requires authentication.
- **Single-use & expiring:** `pairing_token` expires after 2 minutes and is invalidated on first use or cancel.
