# SovereignTV — State-Driven & Event-Driven Android TV Distribution

A privacy-first, family-friendly Android TV distribution designed to fork an existing open-source alternate Android TV base (e.g., **LineageOS for TV**, **LineageOS-TV-x86**, or **Bliss OS**).

---

## 1. Deployment Modes (Retail Google TV Boxes + Alternate ROM Forks)

Most retail Google TV boxes and smart TVs (Chromecast with Google TV, Google TV Streamer, onn. 4K, Sony/TCL/Hisense) ship with **locked bootloaders** and hardware-backed **Widevine L1 DRM**. To run on *both* retail devices and custom forks without breaking 4K streaming, Sovereign TV separates the **policy core** from the **enforcement adapter**:

| Mode | Target Devices | How It Enforces Policy | Widevine L1 (4K) |
| --- | --- | --- | --- |
| **Mode A — Stock Box Overlay** *(no root / no unlock)* | Chromecast w/ Google TV, Google TV Streamer, onn. 4K, Shield, built-in Google TVs | Sideloaded APK + ADB setup: custom default HOME launcher, `AccessibilityService` (launch gatekeeper & `LockedProfile` switcher guard), `VpnService` (local DNS/egress sinkhole), optional `dpm set-device-owner` | **Preserved** |
| **Mode B — Alternate ROM Fork** | Unlocked boxes, SBCs, mini-PCs (**LineageOS for TV**, **LineageOS-TV-x86**, **Bliss OS**) | Same launcher & `TvPolicyService` built into the system image via `local_manifest.xml`, native `netd`/eBPF egress rules, stripped OEM telemetry | Device-dependent |

**Our Fork Seam (minimal diff against upstream):**
- `packages/apps/SovereignLauncher` — Leanback / D-pad home screen driven strictly by `SessionState`.
- `packages/services/TvPolicyService` — Privileged system service (or foreground service on stock boxes) owning the state machine, local event ledger, app launch gatekeeper, and guest profile lock / cast-only enforcement.
- `device/sovereign/common` — Product overlay (Mode B only) disabling ad-ID, ACR, and stock telemetry; registering our default HOME activity and local DNS/egress policy hooks.

---

## 2. State-Driven Design (Single Source of Truth)

All UI surfaces and system enforcers (launcher, app gatekeeper, cast receiver, firewall, curfew timer) are **pure subscribers** to one immutable `SessionState`. The UI never holds hidden auth or policy state.

```mermaid
stateDiagram-v2
    [*] --> Locked
    Locked --> HouseholdActive : AdminPinVerified / ProfileSelected
    Locked --> GuestActive : GuestModeStarted
    HouseholdActive --> Locked : SessionLocked / IdleTimeout
    HouseholdActive --> GuestActive : GuestModeStarted
    HouseholdActive --> CurfewEnforced : CurfewTriggered
    GuestActive --> Locked : GuestSessionEnded / GuestTimerExpired
    GuestActive --> CurfewEnforced : CurfewTriggered
    CurfewEnforced --> Locked : CurfewEnded
    CurfewEnforced --> HouseholdActive : AdminOverrideGranted
    Locked --> Maintenance : AdminMaintenanceEntered
    Maintenance --> Locked : MaintenanceExited
```

---

## 3. Guest Mode: Zero History Contamination

Guests should be able to **watch your services without contaminating your household history**. In Guest Mode, every installed app is governed by an explicit per-app `GuestAppPolicy`:

| Policy Mode | Behavior in Guest Mode | Example Apps |
| --- | --- | --- |
| **`LockedProfile`** | Launches your logged-in service **pinned** to a designated guest/shared profile (e.g., `"Guest"`), preventing switches to Mom/Dad/Kids profiles via deep-link pinning + profile-switch guard. | Netflix, Plex, Jellyfin, Disney+ |
| **`CastOnly`** | Blocks direct TV app browsing completely. The guest casts from **their own phone and account** using allowed local protocols (DIAL / Cast / AirPlay / FCast) with an optional pairing PIN. | YouTube, Spotify, Max |
| **`StatelessLocal`** | Runs directly with no household account or persistent history involved. | HDMI 1/2, Live TV, Clock |
| **`Blocked`** | Hidden from the Guest launcher and denied at the launch gatekeeper. | Admin Settings, Cameras, Photos, Banking |

### Real Enforcement Strategy on Android TV
1. **Launcher Visibility:** Only `LockedProfile`, `CastOnly` (as a receiver card), and `StatelessLocal` apps appear in Guest Mode.
2. **Launch Gatekeeper:** Every `startActivity` / `AppLaunchRequested` passes through `TvPolicyService` — deep-linked or voice-triggered attempts to open a `Blocked` or `CastOnly` app are denied with a typed event.
3. **Profile Lock Guard:** For `LockedProfile` apps, the service stores the required `profileId` / `profileLabel` and enforces it via app deep-link args (where supported) plus an optional accessibility/UI-node guard that blocks entering profile-switcher screens outside the pinned profile.
4. **Cast-Only Receiver:** When an app is set to `CastOnly`, the launcher renders a pairing card showing the TV name, allowed protocols, and optional rotating PIN; incoming casts bypass the TV's logged-in app session.

---

## 4. Event-Driven Design (Local-Only Event Bus & Audit Ledger)

Every policy decision and state change emits an immutable, typed `TvEvent` into an **append-only local ledger** (encrypted on-device WAL/SQLite in production; zero cloud telemetry):

```mermaid
flowchart LR
    Inputs["Remote / Cast / Clock / App"] --> Gate["TvPolicyService (Reducer + Policy Gate)"]
    Gate --> State["Immutable SessionState"]
    Gate --> Bus["Local-Only Event Bus"]
    Bus --> Ledger["Encrypted Local Audit Ledger"]
    Bus --> Launcher["TV Launcher UI"]
    Bus --> Cast["Cast-Only Receiver"]
    Bus --> Firewall["Egress Firewall / DNS Sinkhole"]
```

### Core Event Families
- **Session:** `SessionLocked`, `HouseholdSessionStarted`, `GuestSessionStarted`, `GuestSessionEnded`, `MaintenanceEntered`
- **Access & Family:** `AppLaunchRequested`, `AppLaunchAllowed`, `AppLaunchDenied`, `CastOnlyPrompted`, `ProfileLockEnforced`, `ProfileSwitchBlocked`, `TimeBudgetReached`, `CurfewTriggered`, `AdminOverrideGranted`
- **Data Sovereignty:** `NetworkEgressBlocked`, `AuditExported`, `LedgerErased`

---

## 5. Data Sovereignty & Privacy Guarantees

- **Local-First Ownership:** Household profiles, guest policies, and the audit ledger stay exclusively on the device (or an optional user-hosted LAN/NAS sync target).
- **Zero Forced Telemetry:** Ad-ID, ACR (Automatic Content Recognition), crash beacons, and upstream analytics are stripped at the OS overlay level.
- **Observable Egress:** Every blocked outbound connection emits `NetworkEgressBlocked(packageName, host, reason)` into the local ledger.
- **Export & Right to Erase:** The household admin can export the full audit ledger locally or erase it with an explicit `LedgerErased` tombstone event.
