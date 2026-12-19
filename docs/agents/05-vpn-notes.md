# 05 — :core:vpn Implementation Notes

Agent: VPN CORE. Date: 2026-12-19. Status: implemented.
Module: `:core:vpn`, namespace `network.sentinel.dvpn.core.vpn`.
Library fact: `com.wireguard.android:tunnel` **1.0.20250531** — userspace `GoBackend`;
the AAR **bundles `libwg-go.so` for all ABIs**, so no NDK toolchain or native build
step is needed in this module.

---

## 1. Manifest entries the `:app` module MUST declare

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<service
    android:name="network.sentinel.dvpn.core.vpn.DvpnVpnService"
    android:exported="true"
    android:permission="android.permission.BIND_VPN_SERVICE"
    android:foregroundServiceType="specialUse">
    <intent-filter>
        <action android:name="android.net.VpnService" />
    </intent-filter>
    <property
        android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
        android:value="vpn" />
</service>
```

`exported="true"` + the `android.net.VpnService` action are required so Settings can
bind this service from `VpnService.prepare()`; no intent-filter category is needed.
The special-use FGS type + property are the API 34+ contract (the service code passes
`ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE` on 34+, plain type otherwise).
`POST_NOTIFICATIONS` must be runtime-requested by the app on 33+.## 2. Architecture

- `DvpnVpnService` — `GoBackend.VpnService()` subclass, `@AndroidEntryPoint`, pure
  host: `dvpn_tunnel` channel (IMPORTANCE_LOW), notification id 1001, handles
  ACTION_START/ACTION_STOP, forwards `onRevoke`.
- `VpnTunnelRegistry` — internal AtomicReference bridge service ↔ tunnel singleton;
  attach on `onCreate`, CAS-detach on `onDestroy`/ACTION_STOP, forwards revocation.
- `VpnTunnel` — `@Singleton` public API: startForegroundService + registry poll
  (100 ms, 10 s timeout → "VPN service did not start"), GoBackend bound to the live
  service instance (recreated if the service restarted), then `setState(UP, config)`
  with `Interface.Builder` (parsePrivateKey/parseAddresses/parseDnsServers/parseMtu,
  MTU coerced ≥ 1280) and one `Peer.Builder` (parsePublicKey/parseEndpoint/
  parseAllowedIps/parsePersistentKeepalive). Tunnel name: `"sentinel"`.
- `ActiveSessionStore` — DataStore `dvpn_active_session` persisting session metadata
  (node PDA, session id, channel PDA, start millis, peer public key, endpoint,
  addresses, MTU). **Never persists the interface private key.**

## 3. Kill-switch & Wi-Fi/cellular roaming semantics

One `ConnectivityManager.registerDefaultNetworkCallback`, registered once on
first successful `start` and unregistered on `stop`. A DEFAULT-network
callback tracks the single network the system routes through — unlike the
earlier broad `registerNetworkCallback(NET_CAPABILITY_INTERNET)`, which fired
`onLost` for every qualifying network and killed a healthy tunnel whenever
Wi-Fi dropped even though cellular kept routing.

Events are fed through `DefaultNetworkTracker` (pure logic, unit-tested):
- **Default switched to a different network while CONNECTED** (Wi-Fi ↔
  cellular): REBIND. The wg-go UDP socket was `protect()`ed against the OLD
  interface; after the system moves the default route the handshake keeps
  going out the dead interface and the tunnel silently stops carrying
  traffic. Re-establishing the tunnel (DOWN → UP with the same config) makes
  GoBackend re-run `establish()` + `protect()` against the NEW network.
  Serialized via `rebindJob`; the backend's transient DOWN does not surface
  as DISCONNECTED while a rebind is in flight.
- **Default lost with no usable replacement** (airplane mode, dead zone —
  `activeNetwork` lacks INTERNET/VALIDATED): FAIL. State → ERROR,
  `lastError = "underlying network lost"`, stats cleared, WireGuard set DOWN
  (best-effort). allowed-ips `0.0.0.0/0` + `::/0` means there is no route
  around the tunnel while it is up.
- **Default lost but a replacement exists** (mid-handoff): NONE — the
  replacement's `onAvailable` follows immediately and drives the REBIND.

`onRevoke` forces ERROR with "VPN permission revoked". Reconnect policy is
deliberately left to the app orchestrator.

## 4. Stats polling design

On WireGuard `State.UP` a coroutine (SupervisorJob + Dispatchers.Default) samples
`GoBackend.getStatistics(tunnel)` every **2 s** while CONNECTED, publishing
`TunnelStats(rxBytes, txBytes, startedAtMillis)` to `StateFlow<TunnelStats?>` (`null`
when disconnected). rx/tx use `Statistics.totalRx()/totalTx()` — no reflection
needed. `durationSeconds` derives from wall-clock `startedAtMillis`. The foreground
service, not the poller, keeps the process alive.

## 5. Connectivity verification

`verifyTunnelConnectivity(8000)` / `egressIp(6000)`: OkHttp GET
`https://www.cloudflare.com/cdn-cgi/trace`, parse `ip=([0-9a-fA-F:.]+)`. OkHttp
routes through the active (VPN) network; no proxy. `verify` is false unless
CONNECTED and a valid trace line returns.

## 6. Process-death resume design

Private keys are memory-only, so the tunnel cannot resume in place after process
death. The app orchestrator reads `ActiveSessionStore.load()`, ends or re-validates
the on-chain session (sessions are keyed by credential, not WG key), generates a NEW
WireGuard keypair, re-opens the node session with the new public key, then calls
`VpnTunnel.start`. Resume semantics are owned by the orchestrator.

## 7. Testing

Pure JVM tests (no Robolectric): `TunnelStatsTest`, `WgConfigDefaultsTest`
(allowed-ips `0.0.0.0/0` + `::/0`, keepalive 25), `PersistedSessionTest` (comma
join/split round-trip, no private-key material on the type).
