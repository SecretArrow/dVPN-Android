# 08 — Session Orchestrator (background / notification layer)

Owner: app layer (`app/src/main/kotlin/network/sentinel/dvpn/app/`).
Files: `session/SessionOrchestrator.kt`, `session/SessionModels.kt`,
`session/KeepaliveWorker.kt`, `session/BootCompletedReceiver.kt`,
`notifications/NotificationCenter.kt`, `settings/AppSettingsStore.kt`,
`system/BatteryOptimizationHelper.kt`, `system/NotificationPermissionHelper.kt`,
`di/AppModule.kt`.

## State machine

```
                 connect(node)
                      │
                      v
  Idle ──> ConnectingToNode ──> OpeningChannel ──> OpeningSession ──> StartingTunnel ──> Connected
   ^           (wallet check,     (openChannel       (POST            (VpnTunnel.start,    │  │
   │            WG keypair)        on-chain tx)      /v1/sessions)     verify egress)      │  │
   │                                                                 fail(any step)      │  │ tunnel
   │                                                                        │            │  │ death
   │                                                                        v            │  │
   │                                                                   Failed <──────────┘  │
   │                                                                        ^              │
   │                                                                      exhaust          │
   │                                                                        │              │
   └────────────── Disconnected <── disconnect() ───────────────────────────┘              │
                                     (STOPPING: stop tunnel, final voucher,                │
                                      close session, startCloseChannel, clear store)       │
                                                                                          v
                                                        Connected ──> Reconnecting(1..3) ──┘
                                                        (restart WG, else re-open session
                                                         on the SAME channel, fresh keys)
```

## Keepalive cadence (in-process, runs while the FGS is alive)

Every `KEEPALIVE_INTERVAL_MS = 20 s`, inside the orchestrator's own scope:

1. `GET /v1/sessions/{id}` → refresh `consumption` + `ledger` in state.
2. If node reports `status == "closed"` → local teardown + tunnel-lost alert.
3. Every 3rd tick (`VOUCHER_EVERY_N_LOOPS = 3`, i.e. ~60 s): post a signed
   channel voucher attesting the current cumulative consumption.
4. Escrow top-up check (see below).

## Escrow economics (8-decimal DVPN)

- 1 DVPN = 100_000_000 base units.
- Default escrow `ESCROW_DEFAULT_BASE_UNITS = 2_000_000` = 0.02 DVPN.
- Top-up `TOPUP_BASE_UNITS = 2_000_000` = 0.02 DVPN.
- Top-up triggers when `cumulative + ESCROW_MARGIN_BASE_UNITS (500_000) > escrow`.
- Voucher = ed25519 signature by the persistent session keypair (registered as
  `voucher_signer` in the channel at open time) over
  `sha256("sentinel-dvpn/channel-voucher/v1") || channelPda || LE u64(openedAt) || LE u64(cumulative)`.
- Order matters on low escrow: voucher first (lets the node redeem on-chain),
  then `fundChannels` top-up; both best-effort with user alerts on failure.

## Reconnect ladder

| Attempt | Backoff | Strategy |
|---------|---------|----------|
| 1 | 2 s | `vpnTunnel.restart(currentConfig)`; verify egress |
| 2 | 5 s | restart; if verify fails → close old node session, open NEW session on SAME channel (escrow intact), fresh WG keypair, tunnel start |
| 3 | 10 s | same as attempt 2 |

Exhaustion → `SessionEvent.Failed`, `NotificationCenter.showTunnelLost()`,
store cleared, node session closed best-effort. Disabled entirely when
`AppSettings.autoReconnect == false`.

## Process-death reattach (KeepaliveWorker + reattachAfterProcessDeath)

The WireGuard interface private key is **memory-only by design** (never
persisted, see `WgTunnelConfig` KDoc), and the node pins the peer public key
at session open — therefore a dead process can never resume the same node
session. Reattach policy:

1. `KeepaliveWorker` (WorkManager, every 20 min) sees a persisted session +
   orchestrator not connected → calls `reattachAfterProcessDeath`.
2. Re-fetch the node account; delisted/gone → clear store + tunnel-lost alert.
3. If the tunnel is somehow still CONNECTED (service survived) → rebuild
   in-memory state from `getSession` only.
4. Else: close stale node session best-effort, open a NEW session on the SAME
   channel (still escrow-funded; no new on-chain transaction) with a fresh WG
   keypair, restart tunnel, re-persist, resume keepalive loop.
5. Node refuses (channel closing / policy) → clear store + tunnel-lost alert.

## Boot behavior (BootCompletedReceiver)

A reboot kills the FGS and the process. The receiver does NOT auto-start the
VPN (Android 15+ background-FGS restrictions + user trust: a paid session
must be resumed by an explicit tap). It schedules the keepalive watchdog and
posts the "dVPN session interrupted — open the app to reconnect" alert.

## Notification matrix

| Event             | Channel         | Id   | Importance | Posted by            |
|-------------------|-----------------|------|------------|----------------------|
| Tunnel FGS ongoing| `dvpn_tunnel`   | 1001 | LOW        | `:core:vpn` service  |
| Connected         | `dvpn_events`   | 2001 | DEFAULT    | NotificationCenter   |
| Reconnecting (n)  | `dvpn_events`   | 2001 | DEFAULT    | NotificationCenter   |
| Disconnected      | `dvpn_events`   | 2001 | DEFAULT    | NotificationCenter   |
| Tunnel lost       | `dvpn_alerts`   | 2001 | HIGH       | NotificationCenter   |
| Session interrupted (boot) | `dvpn_alerts` | 2001 | HIGH | NotificationCenter |
| Escrow low        | `dvpn_alerts`   | 2001 | HIGH       | NotificationCenter   |
| Payment issue     | `dvpn_alerts`   | 2001 | HIGH       | NotificationCenter   |

App-side posts share id 2001 so each new event replaces the previous one.
On API 33+ event/alert posts are skipped unless `POST_NOTIFICATIONS` is
granted; the FGS notification (1001) is exempt.

## DI bindings (AppModule)

`SentinelEnvironment` (Devnet), `SolanaRpcClient` (singleton, pooled OkHttp),
`NodeApiClient` (fresh instance — its ctor is not `@Inject`), 
`SentinelProgramClient` (over the RPC client), `NodeDiscovery`, and a
`@SharedHttpClient`-qualified `OkHttpClient`. `SentinelProgramClient`,
`NodeApiClient` and `NodeDiscovery` have no `@Singleton @Inject constructor`
(verified by grep), so all are explicitly provided here.

## Testing

`SessionOrchestrator` is integration-heavy (on-chain txs, node REST, VPN
service) and deliberately has no unit test; its pure pieces are covered by:
`SessionModelsTest`, `ReconnectBackoffTest`, `AppSettingsStoreTest`
(Robolectric + real DataStore), `BatteryOptimizationHelperTest`,
`NotificationPermissionHelperTest`.
