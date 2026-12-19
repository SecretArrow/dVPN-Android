# 09 — UI Layer Notes (APP UI AGENT)

## Screen map

| Route (type-safe) | File | ViewModel | Content |
|---|---|---|---|
| `Screen.Dashboard` | `screens/dashboard/DashboardScreen.kt` | `DashboardViewModel` + shared `MainViewModel` | Connect card (idle/connecting/connected/failed), balances row, banners |
| `Screen.Nodes` | `screens/nodes/NodesScreen.kt` | `NodesViewModel` + `MainViewModel` | Node list, search, sort, health badges, connect/switch |
| `Screen.Wallet` | `screens/wallet/WalletScreen.kt` | `WalletViewModel` | No-wallet hero, one-time mnemonic reveal, wallet view, channel close, wipe |
| `Screen.Settings` | `screens/settings/SettingsScreen.kt` | `SettingsViewModel` | Environment, escrow, DNS, toggles, permissions, version |

Navigation is Compose Navigation 2.8.1 type-safe routes (`@Serializable`
data objects) with a Material 3 `NavigationBar` (Shield / List /
AccountBalanceWallet / Settings icons from `material-icons-extended`).
`MainViewModel` is shared across tabs (wallet + session state, connect /
disconnect); screen-local data lives in each screen's own HiltViewModel.

## State matrix (wallet × session → what renders)

| Wallet state | Session state | Dashboard shows | Wallet tab shows |
|---|---|---|---|
| No wallet | any | Idle card "create a wallet first"; balances row hidden | Create/import hero |
| Unlocked | Idle | Idle card + reconnect CTA if last node exists | Address, balances, no channel |
| Unlocked | ConnectingToNode/OpeningChannel/OpeningSession/StartingTunnel | Step indicator (4 steps, current = spinner) | — (channel appears when PDA exists) |
| Unlocked | Reconnecting(attempt) | "Reconnecting (attempt N)…" + spinner card | — |
| Unlocked | Connected | Connected card: country, egress IP, rx/tx, duration, owed, escrow bar, Disconnect | Active channel card with escrow/redeemed + close button |
| Unlocked | Failed(message) | Error card + Retry (same node) | — |
| Unlocked | Disconnected | Idle card with "Reconnect to <last node>" | — |
| Locked (wallet exists) | any | Balances row hidden | NoWallet hero is NOT shown; unlock path goes through wallet tab actions (wallet manager reports hasWallet) |

Note: `WalletUiState` renders `NoWallet` only when no wallet exists at all;
a locked-but-existing wallet still shows the wallet tab's create/import
hero is skipped — MainViewModel exposes `lockState` for future unlock-gating
(the orchestrator requires an unlocked wallet to connect and will surface
`Failed` if locked).

## Permission flows

1. **VPN consent** (Android VpnService.prepare): every connect call from
   Dashboard/Nodes goes through `MainActivity.connectGate`. If
   `VpnTunnel.isVpnPrepared` is false, the prepare intent is launched via
   `registerForActivityResult(StartActivityForResult)`; the pending node is
   remembered and the connect auto-resumes on RESULT_OK. On RESULT_CANCELED
   a snackbar "VPN permission is required" is shown.
2. **POST_NOTIFICATIONS** (API 33+): requested once on first composition of
   the activity, guarded by `rememberSaveable` so rotation does not re-prompt
   (Android itself suppresses after two denials). Pre-33 devices are granted
   at install time. Settings has a re-request row.
3. **Battery exemption**: Settings shows status via
   `BatteryOptimizationHelper.isIgnoringOptimizations`; "Allow" fires
   `requestExemptionIntent` through an activity-result launcher,
   "Not now" persists `setBatteryExemptionAsked(true)`. Fallback opens
   global battery settings.

## Background events → UI re-entry

- Notifications (NotificationCenter) carry session lifecycle when the app is
  backgrounded; tapping them re-enters MainActivity, which renders from
  `SessionOrchestrator.sessionState` — a StateFlow, so cold start / re-entry
  always shows the live session snapshot (orchestrator re-attaches to the
  persisted session in :core:vpn ActiveSessionStore).
- Dashboard ticks duration/stats at 1 Hz only while `isConnected` and the
  screen is composed; nothing polls in background.
- Power-save banner re-checks on every ON_RESUME via a LifecycleObserver.

## Theming rationale

Material 3 dynamic color on Android 12+ (wallpaper palette) with brand-blue
fallback (#1A73E8) and full dark scheme. Session status colors (connected /
connecting / warning / error) are deliberately NOT dynamic: they are exposed
via `LocalStatusColors` CompositionLocal so "protected" green and "failed"
red stay recognizable regardless of wallpaper tinting. Typography is the M3
scale with 16sp body and monospace figures for keys, IPs and balances.

## Accessibility notes

- All icon-only buttons have `contentDescription` (refresh, copy, lock,
  health dot, sort, nav icons rely on visible labels).
- `ConnectionStepIndicator` exposes a combined semantic description
  ("step 2 of 4: Opening payment channel…").
- All touch targets are Material buttons/icon buttons ≥ 48dp.
- Mnemonic words are wrapped in `SelectionContainer` so screen readers and
  long-press copy work; the reveal dialog is dismissible.

## Tests

- `FormatsTest` (pure JVM): golden values for DVPN (8dp), SOL (9dp), bytes,
  duration, shortKey 4+4 truncation, escrow percent clamping.
- `CountryFlagsTest`: US/DE/JP/BR mapping, case-insensitivity, fallback
  "🏳" for unknown/malformed codes (documented decision: a bad on-chain
  `country` string renders the plain white flag, never tofu).
- ViewModel tests are intentionally SKIPPED: they would need fakes for
  SessionOrchestrator/NotificationCenter (infra written concurrently);
  the contract is stable so they can be added later with Turbine +
  state-in tests once the infra API is frozen.

## Build notes

- Catalog: added `compose-material-icons-extended` alias (BOM-versioned) and
  app dependency; app gained `libs.okhttp` because AppModule (infra agent)
  provides an OkHttpClient binding; :core:vpn gained `libs.okhttp` because
  VpnTunnel imports okhttp3 (pre-existing gap that broke compilation).
- `gradle.properties` sets `org.gradle.java.home` to the Gradle-provisioned
  JDK 17: the sandbox default Java 21 is a JRE without `jlink`, which broke
  AGP's JdkImageTransform for javac tasks.
- As of this writing the app module does not fully compile because the
  concurrent infra agent's `SessionOrchestrator.kt`/`DvpnApplication.kt`
  still have unresolved references (WgKeyPair, Notification import) — all
  UI-owned files compile clean (verified: zero errors under screens/,
  navigation/, ui/, MainActivity, MainViewModel).
