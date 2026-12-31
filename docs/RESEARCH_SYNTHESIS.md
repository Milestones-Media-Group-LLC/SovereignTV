# Research Synthesis: Existing Android TV / Google TV Projects

Analysis of four cloned open-source repositories in `research/`:
- **`ajitpal/tv-hero`** (MIT) — Family home screen + Accessibility guard + mTLS phone companion
- **`tylerhardy/family-home-tv`** (CleanYourTV fork) — Parent PIN, free-time hours, HDMI input tiles, ADB debloat/restore tooling
- **`andrew-malitchuk/kite-aos`** (Apache 2.0) — Clean Architecture Kotlin + Jetpack Compose + MVI + `fossTv` build flavor
- **`devmenn/applocktv`** (MIT) — Lightweight Kotlin TV app locker

> **Tooling note:**
> - **NFRD:** Bootstrapped via `nfrd prime` and extracted structural evidence via `nfrd extract`.
> - **Lattice:** Could not build AST graphs for `/Users/jn/.gemini/antigravity/scratch/sovereign-tv/research/*` yet because the MCP server returned `path escapes workspace boundary` while no active workspace is open. Once `/Users/jn/.gemini/antigravity/scratch/sovereign-tv` is set as the active workspace, run `lattice_build` on each repo in `research/`.

---

## Key Patterns to Leverage (What Actually Works on Retail Google TV)

### 1. Draw Prompts as Accessibility Overlays — Not `startActivity`
- **Source:** `tv-hero` (`GuardService`)
- **Why:** On Android TV / Google TV, calling `startActivity()` from a background service right after pressing Home is intentionally delayed by the OS (~5s). Drawing PIN pads, `CastOnly` cards, and `LockedProfile` warnings as **Accessibility Overlays** (`TYPE_ACCESSIBILITY_OVERLAY`) makes interception instant.
- **Bonus:** Works even on Google TV devices that resist replacing the stock Home launcher.

### 2. Core Policy Engine Must Be Pure, Deterministic, and Replay-Tested
- **Source:** `tv-hero` (`ScreenTime`, `protocol/`), `kite-aos` (`domain-core` with `ExplicitApiMode.Strict`)
- **Takeaway:** Keep `core-policy` as a **pure Kotlin/JVM module** with zero Android SDK imports. Every state transition, screen-time tick (corrected by `GET_USAGE_STATS`), `LockedProfile` check, and `CastOnly` redirect can be unit-tested in milliseconds without an emulator.

### 3. Security Invariants Worth Adopting Verbatim
- **From `tv-hero`:** *"Loosening a rule always needs the Admin PIN/password; tightening never does."*
- **From `tv-hero`:** Mutual TLS with **Android Keystore EC keys + certificate pinning** and 6-digit visual pairing ("Allow on TV") for any future phone companion.
- **From `family-home-tv`:** **Exponential PIN lockout** (`1m → 2m → 4m → 5m`) to stop kids or guests from brute-forcing the D-Pad PIN pad.
- **From `family-home-tv`:** **Self-healing guard** (`WRITE_SECURE_SETTINGS` granted once over ADB) plus `setup.sh` / `check.sh --fix` / `restore-stock.sh` scripts to survive Google TV firmware updates cleanly.
- **From `family-home-tv`:** **Zero-network default** — no `INTERNET` call unless the household explicitly configures a self-hosted server.

### 4. Kotlin + Compose TV Architecture
- **Source:** `kite-aos`
- **Takeaway:** Use Kotlin + Jetpack Compose with **unidirectional MVI state flow** (`StateFlow<SessionState>` + `SharedFlow<TvEvent>`), separate `core-policy` from Android UI/services, handle hidden admin D-Pad combos inside `Activity.dispatchKeyEvent()` (never relying on Compose key modifiers when another surface owns focus), and keep `android.software.leanback` + `LEANBACK_LAUNCHER` cleanly configured in the TV manifest.

---

## Where SovereignTV Goes Beyond All Four Projects

None of the studied repos combine these three invariants:
1. **Anti-contamination Guest Mode:** Per-app **`LockedProfile`** (use your logged-in service pinned to a designated Guest profile, blocking profile switches), **`CastOnly`** (block direct browsing; guests cast from their own phone/account), **`StatelessLocal`**, and **`Blocked`**.
2. **State-Driven + Event-Driven Auditability:** One immutable `SessionState` driving launcher, guard overlay, and cast card; every allow/deny/block event recorded locally with `exportAuditJson()` and `eraseLedger()` tombstone.
3. **Egress Sovereignty:** Local-only `VpnService` DNS/egress sinkhole hook emitting `NetworkEgressBlocked(packageName, host, reason)` events into the same ledger.
