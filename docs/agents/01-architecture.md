# 01 — Architecture Assessment: Native Sentinel dVPN (Solana) Android App

Agent: ARCHITECTURE. Date: 2026-12-19. Status: accepted plan of record.
Target repo: `dvpn-android` (this repository). Reference repo: local snapshot of `sentinel-dvpn-app-android`.
Protocol constants (fixed upstream facts): devnet program `J52dyXW3a6mkatvrQct3fo6dA9vqUtcsdBt5gGqrTBXs`,
DVPN mint `Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa`, 6 decimals, Token-2022.

---

## 1. Reference app architecture (what to keep, what to discard)

### 1.1 What the legacy app actually is

Module layout (8 Gradle modules):

`WhiteLabel VPN` (rootProject name in `settings.gradle`) is a WebView shell around an
embedded HTTP server. `MainActivity` starts `CoreServer` — a Ktor/Netty server bound to
`127.0.0.1:3876` — then loads a WebView on it. All business logic sits behind HTTP
routes (`/api/registry`, `/api/connect`, `/api/vpn/status`, `/api/transaction`,
`/api/wallet`, `/api/dns`, `/api/proxy`), and the web UI calls them via XHR. A `/api`
interceptor checks an `x-key` header against a `SECURITY_TOKEN` BuildConfig field
sourced from a CI env var.

| Module | Contents (verified by source read) |
| --- | --- |
| `:app` | `App` (Hilt, Timber, VpnInitializer), `MainActivity` (WebView + permission plumbing), `ApplicationModule` (AppDetailsProvider: base URL, server host/port), `libs/libv2ray.aar` (28 MB `libgojni.so` x4 ABIs) + `libs/*/libtun2socks.so` |
| `:ui_server` | 46 files: Ktor CoreServer, 8 routers, Retrofit `Api` (generic proxy pass-through) + `ConnectApi` (node session connect), `BasedRepository`, `VPNConnector`, `VPNProfileFetcher`, `VpnInitializer`, storage (Plain/Secure/Based), DNS configurator, EventBus, DI modules |
| `:domain` | Pure models: `KeyPair`, `VpnTunnel` (state UP/DOWN/TOGGLE), `Failure` types, `Mapper<T,R>` interface, extensions |
| `:domain_wireguard` | `WireguardRepositoryImpl` (backend selection: rooted `WgQuickBackend` via `RootShell`, fallback `GoBackend`), `FileConfigStore` (`$name.conf` in filesDir, wg-quick format), `TunnelCacheStore`, `WireguardUserPreferenceStore` (DataStore: dns, serverId, lastUsedTunnel, runningTunnels, restoreOnBoot), mappers domain<->`com.wireguard.config.Config` |
| `:wallet` | `WalletRepository` (Cosmos): mnemonic generate/restore, `getSignature(sessionId)` = ed25519 deterministic key sign + Base64, balance queries, sign-and-broadcast |
| `:hub` | `HubRemoteRepository` + 20 task objects: gRPC queries (QueryNodes/QueryPlans/QueryNodesForPlan), `FetchNodeInfo` (parallel HTTP GET of each node's `/info` with semaphore 64, latency measured via OkHttp sent/received millis), `FetchVpnProfile` (POST `/accounts/{addr}/sessions/{id}` with `{key, signature}`), Cosmos msg builders (`MsgStartRequest`/`MsgEndRequest` protobuf `Any`) |
| `:cosmos` | gRPC channel builder, protobuf task wrappers, station API |
| `:blockchain` | `TransactionManager`: subscribeToNode/subscribeToPlan/startSession/makeDirectTransfer → build msg → wallet sign-and-broadcast |

Key flows worth internalizing (they map 1:1 onto the Solana protocol):

- **Connect**: `POST /api/connect` → `VPNConnector.connect` → VPN permission via
  `VpnService.prepare()` → `VPNProfileFetcher.fetch` → `wallet.getSignature(sessionId)`
  → POST to node `{remoteUrl}/accounts/{address}/sessions/{session}` body
  `{"key": <wg pubkey>, "signature": <base64>}` → node returns wg-quick config →
  `createOrUpdate` + `setTunnelState(UP)`.
- **Quota/session**: subscription has `Quota(allocated, consumed)`; nodes report
  `interval_update_sessions`; the client must end sessions or quota leaks.
- **Node error contract**: `FetchVpnProfile` documents HTTP 400/404/500 codes 1–12
  (signature verify fail, session nonexistent, quota exceeded, max peers…). The native
  app must parse and surface these.

### 1.2 KEEP (patterns that survive the port)

1. **Gradle version catalog** (`gradle/libs.versions.toml`) with `bundles` — the existing
   file already proves the pattern for this team; we reuse the mechanism with new
   versions. `FAIL_ON_PROJECT_REPOS` + centralized repositories also kept.
2. **Hilt DI everywhere** — `@HiltAndroidApp`, `@AndroidEntryPoint`, one `@Module` per
   concern (NetworkModule/WireguardModule pattern). Kapt moves to KSP (see §3).
3. **VpnService skeleton patterns**: `VpnService.prepare()` gate before any connect
   (`getVpnPermissionRequest` + `PermissionStatus` flow), foreground service + always-on
   restore (`GoBackend.setAlwaysOnCallback`, `restoreOnBoot` + `runningTunnels`
   persistence, `WireguardInitializer.handleAlwaysOn`).
4. **Config store patterns**: `FileConfigStore` (one `.conf` per tunnel, wg-quick text,
   `Config.parse` round-trip) and `WireguardUserPreferenceStore` (DataStore preferences
   for dns/serverId/runningTunnels/lastUsedTunnel). Both port almost verbatim into
   `:core:vpn`.
5. **Tunnel model** — `VpnTunnel` (name, state UP/TOGGLE/DOWN, serverId, subscriptionId)
   and the `Mapper<T,R>` functional pattern; the mapper layer between domain models and
   `com.wireguard.config.Config` is exactly right and is reused.
6. **KeyPair generation on client** — WireGuard keypair generated on-device
   (`KeyPair()` from wireguard crypto), public key sent to node. Identical in Solana
   world.
7. **Node discovery UX mechanics** — `FetchNodeInfo`: query on-chain registry, then
   fan-out HTTP GET per node `/info` (concurrency-limited, latency from OkHttp
   timestamps), merge into `NodeData`. Reused with a Solana
   `getProgramAccounts`-based registry.
8. **Secure storage split** — `SecureStorage` (EncryptedSharedPreferences +
   `MasterKeys.getOrCreate(AES256_GCM)`) vs `PlainStorage`, chosen per key. Reused for
   the Solana keypair and derived data.

### 1.3 DISCARD

1. **`ui_server` entirely** — Ktor server, Netty, all 8 routers, EventBus-to-WebView,
   clipboard/file-share bridges, `AppDetailsProvider.getServerUrl/Port`. Compose
   ViewModels call repositories directly. Deletes the largest module (46 files) and the
   localhost attack surface (the `x-key` token check existed only because the server
   accepted loopback traffic from any app; a native app has no such surface).
2. **WebView + webkit dependency + `update-ui.sh`** — native Compose UI replaces it.
3. **`cosmos` module** — gRPC/protobuf Cosmos SDK, station API, feegrant, staking
   queries, `BaseCosmosApp`. The Solana chain replaces it; no Cosmos type survives.
4. **v2ray support** — `libv2ray.aar` (117 MB uncompressed, ~28 MB `libgojni.so` per ABI
   including x86/x86_64), `libtun2socks.so`, `co.sentinel.vpn:v2ray` AAR from the private
   Nexus (`nexus.basedapps.co.uk`, which also dies with its credential-based access).
   Product decision for v1: WireGuard-only. The `VPNConnector` protocol dispatch
   (`when(credentials.protocol)`) keeps the seam open if V2Ray returns later, but nothing
   v2ray ships in v1. This also removes the private Nexus repository entirely — the new
   build resolves from google() + mavenCentral() only.
5. **Firebase** — Crashlytics/Analytics, `google-services`/`crashlytics` plugins,
   `NonFatalReportTree`. Not compatible with a decentralized/privacy product; replaced by
   local file logging (keep `FileLogTree`) + in-app log sharing (keep `ShareLogsEvent`
   UX as a Compose screen).
6. **Arrow `Either`** — used pervasively (`Either<Failure, T>`); replaced by Kotlin
   `Result`/sealed result classes to cut a dependency and a learning curve. (Opinionated
   but consistent: every new module uses `suspend fun ... : Result<T>`.)
7. **MMKV / gson / scalars converter / MapBox** — MapBox is unused for v1 (node list with
   country flags instead of a map); gson replaced by kotlinx.serialization; MMKV never
   wired for storage (DataStore + EncryptedSharedPreferences cover it).
8. **`app/libs` flatDir + AAR-in-repo** — replaced by Maven Central artifacts only.

---

## 2. Target module structure

```
dvpn-android/
├── app/                          # Compose UI, navigation, Hilt entry, ViewModels
├── core/
│   ├── solana/                   # PURE Kotlin JVM (kotlin("jvm")), no Android deps
│   ├── sentinel/                 # Android library; Solana dVPN protocol
│   ├── vpn/                      # Android library; VpnService + WireGuard tunnel
│   └── wallet/                   # Android library; keys, BIP39, key security
├── docs/agents/                  # per-agent documents (this file)
├── gradle/libs.versions.toml
└── settings.gradle.kts
```

### 2.1 Module responsibilities

**`:core:solana`** — pure Kotlin JVM module (host-JUnit-testable, no Robolectric; no
Android, no Hilt, no OkHttp at the interface level).

- Base58 (Bitcoin alphabet) + Base64 utils.
- Borsh: `BorshReader`/`BorshWriter` (u8..u64/i64/bool/String/fixarray/option/pubkey/
  Vec<T>), 16-byte `Pubkey` value type, Anchor instruction discriminators
  (`sha256("global:<name>")[0..8]`, `account:<StructName>` for accounts).
- Ed25519 keypair-from-seed/sign/verify via BouncyCastle `bcprov-jdk18on` (pure JVM,
  host-testable).
- PDA: `ProgramDerivedAddress.find(programId, seeds)` + bump discovery;
  `findAssociatedTokenAddress(owner, mint, tokenProgramId)` — Token-2022 requires the
  token program ID in the PDA seeds (Risk R2).
- `SolanaRpc`: suspend interface (`getBalance`, `getTokenAccountsByOwner`,
  `getAccountInfo`, `getProgramAccounts` (base64 or jsonParsed, filters),
  `getLatestBlockhash`, `getSignaturesForAddress`, `sendTransaction`, `simulate`,
  `getMultipleAccounts`, `getSlot`), per-cluster config, JSON-RPC 2.0 batching.
- Transaction assembly: `Message`, `CompiledInstruction`, `Transaction` (legacy + v0
  with `AddressLookupTable` kept as an isolated optional path), partial sign, blockhash +
  `lastValidBlockHeight` handling, `SendOptions` (skip-preflight, retries).

**`:core:sentinel`** — Android library. Depends on `:core:solana`. This is the dVPN
protocol layer; its public surface is what the app and `:core:vpn` consume.

- Constants: program ID, DVPN mint, decimals=6, token program = Token-2022, devnet RPC.
- `NodeRepository`: node discovery — `getProgramAccounts` filtered on the node account
  discriminator, Borsh decode → `NodeAccount` (address, moniker, prices, endpoint
  types, location, global-pool flag), merged with per-node HTTP `/status|/info`
  (`NodeApi`) for live latency/peers/version — direct port of `FetchNodeInfo`
  (semaphore-bounded fan-out, latency from OkHttp timestamps).
- `NodeApi`: Retrofit interface per node base URL (reference `ConnectApi` +
  `FetchVpnProfile` merged): `POST /accounts/{address}/sessions/{id}` body
  `{"key": ..., "signature": ...}` → wg-quick profile string; typed mapping of the
  documented HTTP codes 1–12.
- `SubscriptionRepository`: query subscription/quota accounts, ATA balance, raw u64 →
  6-dec DVPN display conversion, quota `allocated/consumed` math.
- `SessionFsm`: sealed states `Idle → Subscribing → Subscribed → Connecting → Connected
  → Ending → Ended(/InsufficientQuota/NodeUnreachable/SignatureRejected)`. Owns: on-chain
  session-start instruction, node auth handshake, keepalive/usage reporting cadence,
  on-chain session-end instruction (idle timeout and explicit disconnect), and
  reconnect-after-process-death (persist active session id + node in DataStore,
  reconcile on startup — replaces `restoreState`/`runningTunnels` logic).
- `VoucherRepository` (M5): voucher mint/redeem instructions if the devnet program
  exposes them; verify against the IDL, no guessing.
- Auth signing: `SessionSigner` — ed25519 sign over the auth bytes the node expects
  (port of `getSignature(sessionId)`: sign the session identifier with the wallet key,
  base64-encode). Byte layout confirmed against node source in M4.

**`:core:vpn`** — Android library. Owns everything Android-VpnService-related.

- `DvpnVpnService : VpnService()` — foreground service (type `specialUse`), notification
  with live stats, `onRevoke` handling, always-on restore (manifest
  `android.permission.BIND_VPN_SERVICE` + always-on callback).
- `TunnelManager`: wraps `com.wireguard.android.backend.GoBackend` (userspace;
  `GoBackend$VpnService` comes from the tunnel AAR's own manifest merge). We do NOT
  attempt `WgQuickBackend`/RootShell — non-root userspace only (legacy root path is
  dead weight for Play distribution).
- `WgConfigStore` — port of `FileConfigStore` (`.conf` per tunnel) + DataStore for
  serverId/activeTunnel (port of `WireguardUserPreferenceStore`).
- Mappers: `NodeProfile → com.wireguard.config.Config` (port of
  `DomainConfigToConfigMapper`: addresses, dns, listenPort, mtu 800, private key; peer:
  allowedIps 0.0.0.0/0, endpoint, keepalive 25, server public key).
- Depends on `:core:sentinel` for **models only** (enforced by a module-graph Gradle
  check; `:core:vpn` must never call repositories or Solana directly).
- `VpnStatisticsProvider`: flow of backend statistics (transfer totals per tunnel).

**`:core:wallet`** — Android library. Depends on `:core:solana` and Android security APIs.

- `MnemonicRepository`: BIP39 12/24-word generate + validate + restore (wordlist as
  resource; pure Kotlin over `:core:solana` crypto).
- `KeypartFactory`: ed25519 keypair from mnemonic (derivation path decided in M2 against
  official Sentinel wallet behavior; assumption until documented).
- `SecureKeystore`: encrypts the 32-byte secret (and optional mnemonic) with an Android
  Keystore AES-GCM key; storage in EncryptedSharedPreferences (port of `SecureStorage`)
  with DataStore for non-secret metadata. Unlock state in memory only; biometric gate
  optional at M6.
- `NetworkConfig`: devnet RPC/WS endpoints, program/mint constants (BuildConfig-flavored:
  devnet default, mainnet-beta later).
- Export: QR/clipboard for the public key; no private-key export UI in v1.

**`:app`** — Compose UI: onboarding (create/restore wallet), dashboard (balance, quota),
node browser (country/latency/price sort — UX port of the web node list), connect flow
with permission gate, session stats screen, settings (DNS picker — port of
`DnsConfigurator` with Cloudflare/Google/Handshake list, RPC selection), logs viewer.
ViewModels + Hilt + Navigation-Compose. No business logic in `:app` — it only orchestrates
core modules' repositories.

### 2.2 Dependency graph (acyclic by construction)

```
        ┌──────────────────────────────────────────────┐
        │                    :app                      │
        └───┬───────────┬──────────┬───────────┬───────┘
            │           │          │           │
       core:wallet  core:sentinel  core:vpn  (nav/ui only)
            │           │          │
            ▼           ▼          │ models only
       core:solana ◄────┘          │
                                 (no solana dep)
```

- `:app → :core:wallet, :core:sentinel, :core:vpn` (and transitively `:core:solana`).
- `:core:sentinel → :core:solana` (implementation).
- `:core:wallet → :core:solana`.
- `:core:vpn → :core:sentinel` (**models only** — enforced by keeping the dependency on
  a `sentinel-models` source set convention: models live in
  `co.sentinel.dvpn.sentinel.model`, and `:core:vpn` code review forbids importing
  `co.sentinel.dvpn.sentinel.repo`/`api` packages; a custom `module-graph` Gradle check
  script fails the build if `:core:vpn` source references repo classes).
- `:core:vpn` does NOT depend on `:core:solana` — it receives everything it needs
  (wg profile string, keypair) through sentinel models and its own interfaces.
- `:core:wallet` does NOT depend on `:core:sentinel` — `:core:sentinel` declares a
  `Signer` interface implemented by `:core:wallet`/app, keeping the two decoupled;
  the app composes them.

No cycles possible: the only shared lower layer is `:core:solana`, which depends on
nothing but the Kotlin stdlib + BouncyCastle + kotlinx-serialization (+ JUnit in tests).

---

## 3. Technology choices (versions verified against Maven Central / Google Maven)

| Concern | Choice | Version | Why |
| --- | --- | --- | --- |
| Build | AGP | 8.5.2 | Stable line matching Gradle 8.7+; conservative one notch below 8.7 |
| Language | Kotlin | 2.0.21 | Compose compiler now ships with Kotlin (`org.jetbrains.kotlin.plugin.compose`); no more `composeOptions.kotlinCompilerExtensionVersion` pinning |
| Compose | BOM | 2024.09.03 | Aligns Material3 1.3, stable `LazyColumn` perf improvements |
| SDK | compileSdk / targetSdk | 35 / 35 | Play requirement for 2026 updates; wireguard tunnel AAR `minSdk 21` compatible |
| SDK | minSdk | 26 | Kept from reference (Android 8.0); EncryptedSharedPreferences + Keystore strongbox optional |
| DI | Hilt | 2.51.1 | Reference uses 2.48; 2.51.x supports KSP, dropping kapt entirely |
| DI | hilt-navigation-compose | 1.2.0 | `hiltViewModel()` |
| Networking | OkHttp | 4.12.0 | Battle-tested, reference already on OkHttp 4.x; fine-grained timeouts per-node (connect 3 s for latency probing — port of `FetchNodeInfo` client) |
| Networking | Retrofit | 2.11.0 | Reference pattern (interface + suspend) preserved; per-`@Url` node calls like legacy `ConnectApi` |
| Serialization | kotlinx.serialization | 1.7.3 | Multiplatform-capable, KSP-friendly, no reflection; `converter-kotlinx-serialization:2.11.0` verified on Maven Central for Retrofit |
| Crypto | BouncyCastle `bcprov-jdk18on` | 1.78.1 | ed25519 + sha256 + RIPEMD not needed but available; pure JVM, works in `:core:solana` unit tests on host |
| Crypto | Web3j-era eddsa alt | — | Rejected: `net.i2p.crypto:eddsa` 0.3.0 is abandoned (last release 2018); BC chosen instead |
| Coroutines | kotlinx-coroutines | 1.8.1 | Reference 1.7.2 → 1.8.x stable |
| VPN tunnel | `com.wireguard.android:tunnel` | 1.0.20250531 | See verification below — bundles userspace Go backend |
| Storage | DataStore-preferences | 1.1.1 | Port of `WireguardUserPreferenceStore` |
| Storage | androidx.security:security-crypto | 1.1.0-alpha06 | `EncryptedSharedPreferences`; 1.0.0 stable has known keyset corruption bug fixed in alpha line |
| Navigation | navigation-compose | 2.8.2 | Type-safe routes (Kotlin serialization) |
| Logging | Timber | 5.0.1 | Kept; FileLogTree ported for shareable logs |
| Lifecycle | lifecycle | 2.8.6 | Compose `collectAsStateWithLifecycle` |
| Test | JUnit 5, Turbine, MockK, kotlin-test | 5.10/1.1/5.13.1/2.0 | `:core:solana` runs on host JVM |

**Retrofit+OkHttp vs Ktor-client — recommendation: OkHttp 4.12 + Retrofit 2.11.** Ktor-
client on Android pulls engine-selection complexity (CIO vs OkHttp engine) and
multiplatform abstractions we do not use; decisively, the entire Sentinel node HTTP
contract in the reference (fetch VPN profile, per-node `/info`, latency via
`sentRequestAtMillis`) is already expressed in OkHttp idioms, so porting is mechanical
rather than a rewrite. Moshi vs kotlinx.serialization — kotlinx.serialization: no
reflection, KSP plugin, works in pure-JVM `:core:solana` for JSON-RPC payloads, matches
the Kotlin-2.0 toolchain; Moshi's reflection mode would drag kotlin-reflect into the APK.

**WireGuard backend verification (the critical go/no-go fact).** I downloaded
`tunnel-1.0.20250531.aar` from Maven Central and inspected it: it contains
`jni/{arm64-v8a,armeabi-v7a,x86,x86_64}/libwg-go.so` (3.1–3.6 MB each) plus `libwg.so`
and `libwg-quick.so`, and its `AndroidManifest.xml` declares
`com.wireguard.android.backend.GoBackend$VpnService` with
`android.permission.BIND_VPN_SERVICE` and the `android.net.VpnService` intent filter.
`GoBackend` loads `wg-go` via `SharedLibraryLoader` and calls `wgTurnOn/wgTurnOff`.
So: **the Maven artifact ships the userspace Go backend as a prebuilt .so — no Go
toolchain, no gomobile, no local NDK build is required.** The same holds for
`1.0.20230706` (the reference app's pinned version), so the reference's GoBackend path
was itself running off this Maven artifact, not off the v2ray AAR. CI (M1): a Gradle
task unpacks the resolved AAR and asserts `jni/arm64-v8a/libwg-go.so` exists and
`GoBackend$VpnService` is in the merged manifest report — fail the build if either
disappears on a version bump.

Notes: kapt is replaced by KSP for Hilt (keep `ksp.useKSP2=false` until Hilt supports
KSP2 cleanly on Kotlin 2.0.21). Java 17 toolchain, as reference.

---

## 4. Migration strategy (component → target module)

| # | Component | Source (reference) | Target | Migration notes |
| --- | --- | --- | --- | --- |
| 1 | Wallet: mnemonic gen/restore | `wallet/WalletRepository` (Cosmos, protobuf Account dao, entropy hex) | `:core:wallet` `MnemonicRepository` + `SecureKeystore` | Drop Cosmos dao/passcode flow; BIP39 with Kotlin-native impl; seed encrypted via Keystore AES-GCM. Keep UX verbs: generate/restore/show pubkey |
| 2 | Wallet: signing | `WalletRepository.getSignature(sessionId)` (ed25519 deterministic key, Base64) | `:core:wallet` `SolanaSigner` (impl of `:core:sentinel`'s `SessionSigner` interface) | Same primitive (ed25519 over session bytes), different key derivation + Solana tx signing added |
| 3 | Wallet: balance | `cosmos` `QueryBalancesTask` gRPC | `:core:solana` RPC `getBalance`/`getTokenAccountsByOwner` + `:core:sentinel` display | DVPN is an SPL token (Token-2022): ATA + uiAmount, 6 decimals |
| 4 | Node discovery | `hub/QueryNodes` gRPC + `FetchNodeInfo` HTTP fan-out | `:core:sentinel` `NodeRepository` (`getProgramAccounts` + NodeApi) | Registry source changes chain, fan-out logic ports 1:1 (semaphore 64, latency from OkHttp timestamps) |
| 5 | Node API client | `ui_server/network/ConnectApi` + `hub/FetchVpnProfile` | `:core:sentinel` `NodeApi` (Retrofit, dynamic `@Url`) | Same endpoints on node REST; typed error codes 1–12 ported |
| 6 | Subscriptions/payments | `blockchain/TransactionManager` (MsgSubscribeToNode/Plan, Cosmos fee/gas, feegrant) | `:core:sentinel` `SubscriptionRepository` (Anchor instruction build + `:core:solana` tx assembly/send) | Cosmos msg → Solana instruction mapping; no gas metering — priority fees instead; voucher flow added (new capability) |
| 7 | Session lifecycle | `hub/GenerateStart/StopActiveSessionMessage` + `ui_server/VPNConnector` | `:core:sentinel` `SessionFsm` | On-chain start/end instructions + node handshake + keepalive; persisted FSM state survives process death |
| 8 | VPN tunnel (WireGuard) | `domain_wireguard/WireguardRepositoryImpl` (+ root `WgQuickBackend` path) | `:core:vpn` `TunnelManager` + `DvpnVpnService` | GoBackend only; drop RootShell/ToolsInstaller; keep FileConfigStore + DataStore prefs + mappers |
| 9 | VPN permission gate | `MainActivity` `vpnPermissionRequest` + `PermissionStatus` flow | `:app` ConnectViewModel via accompanist Permissions + `VpnService.prepare()` | Same contract, Compose-idiomatic |
| 10 | v2ray tunnel | `libv2ray.aar`, `libtun2socks.so`, V2RayRepository | — (dropped) | WireGuard-only v1; `VPNConnector`-style protocol dispatch kept as an extension seam |
| 11 | UI | WebView + web assets + Ktor routers | `:app` Compose (Material3, Navigation-Compose) | Screen inventory in §2.1; node list UX mirrors web app |
| 12 | Storage: secure/plain registry | `ui_server/storage/*` | `:core:wallet` `SecureKeystore` + DataStore | Per-key secure/plain split preserved without the HTTP registry layer |
| 13 | DNS picker | `DnsConfigurator` + `Dns` list (Cloudflare/Google/Handshake) | `:core:vpn` (apply to tunnel config) + `:app` Settings screen | `updateDns` on active tunnel logic ported |
| 14 | Logging | `FileLogTree`, share-logs intent | `:app` LogsScreen (same FileLogTree port) | No Crashlytics; local rotate + share sheet |
| 15 | Build/CI | `codemagic.yaml`, flatDir libs, private Nexus | GitHub Actions (or Codemagic) + Maven Central only | AAB/APK sign via CI secrets; add AAR-content check task (§3) |

---

## 5. Risks & mitigations (10)

1. **WireGuard Go backend availability (mitigated — verified).** Risk: userspace backend
   needs a Go-built .so we cannot produce in this sandbox. Evidence: Maven Central
   `tunnel-1.0.20250531.aar` bundles `libwg-go.so` for 4 ABIs + manifest-merged
   `GoBackend$VpnService` (inspected directly, §3). Mitigation: pin the version in the
   catalog; add a CI task asserting the .so presence and merged service entry on every
   dependency bump. Residual: keep the reference's `jniLibs.useLegacyPackaging = true`
   (uncompressed .so installed on disk).
2. **Token-2022 ATA derivation.** SPL `getAssociatedTokenAddress` uses
   `programId(ATA), owner, tokenProgram(Token-2022), mint` seeds — passing SPL Token
   (classic) as token program yields the wrong address, and many older SDK snippets
   hardcode classic. Mitigation: implement ATA derivation in `:core:solana` with the
   token program as an explicit parameter; unit-test against known devnet accounts (fetch
   via `getAccountInfo` and compare owner/mint); golden-vector tests from Solana
   `spl-associated-token-account` fixtures.
3. **No official Android SDK — protocol drift.** The Anchor IDL is the only spec; if the
   devnet program changes (it is a devnet), discriminators/layouts break silently.
   Mitigation: generate (or hand-write, IDL-pinned) account/instruction codecs in
   `:core:sentinel` from the IDL snapshot committed to the repo; add a nightly CI job
   that fetches the on-chain IDL account (or program build artifacts) and diffs against
   the snapshot, failing on change; keep all magic constants in one file.
4. **Devnet-only deployment / no liquidity.** Everything (faucet economics, node
   availability, RPC rate limits on public devnet) is unstable; node set can be empty
   for hours. Mitigation: configurable RPC endpoint list with health-check + failover
   (round-robin `getSlot` probe); cache last-known node list; UI must render the
   "no nodes reachable" state gracefully; integration tests skip (not fail) when devnet
   is down.
5. **SSE/WebSocket keepalive on mobile.** If node usage reporting or session events use
   a long-lived connection (SSE/WS), Android radios + Doze kill idle sockets; reference
   had no equivalent (Cosmos gRPC polling). Mitigation: prefer periodic HTTP
   keepalive/usage POSTs on a foreground-service-owned timer (AlarmManager
   `setExactAndAllowWhileIdle` fallback); if WS is mandated by the node API, hold it
   inside the foreground `DvpnVpnService` process and reconnect with exponential
   backoff + jitter; keepalive cadence is a tunable constant.
6. **Process death during active VPN session.** Android may kill the app while the
   tunnel is up (or user swipes away); session on chain remains "started" → quota
   leaks, node keeps a peer slot. Mitigation: `SessionFsm` persists (session id, node,
   subscription, startedAt) in DataStore before turning the tunnel up; on next launch
   reconcile: query on-chain session status, send `end` if still active; foreground
   service with `START_STICKY` + `onTaskRemoved` best-effort end; port the legacy
   `restoreOnBoot`/`runningTunnels` pattern for boot-restore.
7. **Keystore/key loss pathologies.** EncryptedSharedPreferences keyset corruption
   (known 1.0.0 bug) or Keystore keys invalidated by device lock change can brick
   wallet access. Mitigation: security-crypto 1.1.0-alpha06 (corruption fixes) +
   recovery path: on decryption failure prompt for mnemonic re-entry rather than
   crash; the mnemonic is the recovery root, never store the only copy of the secret;
   emulator integration test covering lock-change + restore.
8. **Blockhash expiry / transaction landing on devnet.** `getLatestBlockhash` +
   `lastValidBlockHeight` windows can expire while the user waits on the node handshake;
   failed sends show as "subscribed" in UI. Mitigation: `:core:solana` send pipeline
   with blockhash refresh + bounded retry (3 attempts, new blockhash each), status
   confirmed via `getSignaturesForAddress`/`getTransaction` polling with timeout;
   UI states: `Broadcasting → Confirmed → Finalized` (devnet finality ~seconds).
9. **Large `getProgramAccounts` responses.** Node/subscription accounts can be
   thousands; the RPC call is heavy (some providers reject >100 accounts without
   pagination and it returns full base64 data). Mitigation: `dataSlice`/memcmp filters
   on the discriminator + paginated calls with `encoding: base64` and size filters;
   debounce refresh; cache decoded accounts in an in-memory store with TTL; fetch
   quota only for the user's own subscription (ATA-scoped query), never for all.
10. **x86/x86_64 ABIs bloat.** libwg-go.so for 4 ABIs ≈ 13 MB compressed (~34 MB
    installed); including all ABIs keeps emulator support but inflates release.
    Mitigation: release `ndk.abiFilters` = `arm64-v8a, armeabi-v7a` with App Bundle
    splits (Play delivers per-device); debug keeps all ABIs for emulator QA; the CI
    AAR check (Risk 1) also guards per-ABI presence.

---

## 6. Milestones M1–M6 (acceptance criteria)

**M1 — Skeleton builds (week 1).**
All five modules exist; version catalog pinned (§3); `./gradlew assembleDebug` green on
CI with kapt-free KSP Hilt; Compose "Hello" screen with bottom nav chrome; WireGuard
tunnel AAR resolved and CI task asserts `libwg-go.so` + merged `GoBackend$VpnService`
manifest entry (Risk 1 check).
*Accept:* clean clone → CI green; AAR-content assertion task passes; zero Android imports
in `:core:solana` (Gradle check).

**M2 — Wallet + Solana core (week 2–3).**
`:core:solana`: base58/borsh/PDA/ed25519 with 100+ host-JVM unit tests (golden vectors);
RPC client against devnet (`getSlot`, `getBalance`). `:core:wallet`: BIP39
generate/restore validate; seed → Solana keypair; SecureKeystore round-trip on emulator;
devnet faucet → balance displayed on Dashboard screen (Compose).
*Accept:* unit tests ≥ 95% on codec/PDA; on emulator: create wallet → faucet DVPN →
balance + ATA (Token-2022 derived address matches explorer) visible.

**M3 — Node discovery + protocol queries (week 4).**
`:core:sentinel`: `getProgramAccounts` node query decodes against the committed IDL
snapshot (Risk 3 nightly diff job running); `NodeApi` fetches `/info` from live devnet
nodes with latency; Node Browser screen lists nodes (moniker, location, price, latency)
with pull-to-refresh; error/empty/offline states.
*Accept:* on-device: node list populated from devnet; per-node latency measured;
graceful empty state when devnet has no reachable nodes (Risk 4); IDL diff job green.

**M4 — Subscribe + connect end-to-end (week 5–6).**
Subscription instruction via devnet program (subscribe to node), quota account decoded,
`SessionFsm` transitions on chain; node auth handshake (`POST .../sessions/{id}` with
ed25519 signature — byte layout validated against node source; rejected-signature error
code 2 surfaces in UI); wg profile parsed → `TunnelManager` brings the tunnel up via
GoBackend; traffic flows (device egress IP = node IP); disconnect sends the on-chain
session end.
*Accept:* manual QA: connect → traffic → quota decrements → disconnect → on-chain
session shows ended; permission-denied path; node-unreachable path; tx retry logic
(Risk 8) logs a recovered case.

**M5 — Resilience + voucher + polish (week 7).**
Process-death reconciliation (Risk 6) incl. boot restore; send pipeline hardened;
DNS picker; logs viewer; voucher flow verified against the actual devnet program
(implement if present, hide UI if absent — decided by IDL, no guesswork); release
build with ABI splits; R8 full-mode passes with consumer rules from tunnel AAR.
*Accept:* instrumented test: kill process mid-session → relaunch → app auto-reconciles
(session ended on chain or resumed with tunnel restored); `assembleRelease` size ≤ 25 MB
for arm64; no Crashlytics/Analytics calls in release (R8 + manifest diff).

**M6 — QA hardening + release candidate (week 8).**
Full flow regression on 3 API levels (26/29/34) + x86_64 emulator; Doze/keepalive
behavior (Risk 5) validated with adb battery idle; key-loss recovery drill (Risk 7);
Play-prep: data-safety form (no data leaves the device except chain/RPC/node traffic),
targetSdk 35 foreground-service type declarations; tagged RC.
*Accept:* zero P0/P1 bugs in the regression matrix; foreground-service type audit
passes on API 34+; RC APK/AAB signed and installable via CI artifact.

---

### Assumptions register (verify in-milestone)

- A1: Node REST API on Solana devnet keeps the `/accounts/{addr}/sessions/{id}` shape (M4, validate against node source).
- A2: wallet derivation path follows the official Sentinel Solana wallet (M2).
- A3: voucher instructions exist in the devnet program (M5, IDL check).
- A4: public devnet RPC endpoints usable without API keys at our test volume, else pin a provider key via BuildConfig (M1).
- A5: libwg-go.so from Maven satisfies Play's 64-bit + target-API requirements (content verified; store-listing check at M6).
