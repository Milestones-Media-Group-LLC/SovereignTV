# SovereignTV

A **state-driven**, **event-driven** Android TV / Google TV launcher and family/privacy platform — with a **Kotlin** TV host, a **Flutter** companion app, **Protobuf** contracts, and **QR code mTLS pairing**.

## Monorepo Layout

```text
sovereign-tv/
├── android-tv/      Native Kotlin + Jetpack Compose for TV launcher & Accessibility guard
│   ├── core-policy/ Pure Kotlin/JVM state machine, GuestAppPolicy, event bus & tests
│   └── app/         Android TV HOME launcher & GuardAccessibilityService
├── companion/       Flutter companion app (iOS / Android) with QR pairing & policy editor
├── proto/           Single-source-of-truth Protobuf contract (sovereigntv.v1)
├── core/            Initial Dart 3 core-policy prototype (6/6 tests passing)
├── manifests/       Optional LineageOS for TV / LineageOS-TV-x86 local manifest overlay
├── docs/            ARCHITECTURE.md, RESEARCH_SYNTHESIS.md, PAIRING_PROTOCOL.md
└── research/        Cloned reference repos (tv-hero, family-home-tv, kite-aos, applocktv)
```

## Core Pillars

1. **Family-Friendly:** Typed profile tiers (`Adult`, `Teen`, `Child`), per-profile allowlists, daily screen-time budgets, and hard curfew enforcement.
2. **Anti-Contamination Guest Mode:** Guests can use your services without messing up your watch history. Every app has one of four explicit guest policies:
   - **`LockedProfile`** — pinned to a designated Guest/Shared profile inside your logged-in app.
   - **`CastOnly`** — blocks direct browsing; guests cast from their own phone/account.
   - **`StatelessLocal`** — local inputs/tools with zero account state (HDMI, Live TV).
   - **`Blocked`** — hidden and denied in Guest Mode.
3. **Data Sovereignty & Privacy:** Zero-network default on the TV, local append-only audit ledger (exportable & erasable with tombstone), pinned mTLS QR pairing, and local egress-blocking hooks.

## Why Protobuf Here?
- **Zero schema drift** between Kotlin (`android-tv`) and Dart (`companion`).
- **Native `oneof` modeling** for `SessionState`, `GuestAppPolicy`, and `TvEvent` (maps directly to Kotlin `sealed interface` and Dart 3 `sealed class`).
- **Compact & strict** for low-RAM TV boxes over local mTLS.
