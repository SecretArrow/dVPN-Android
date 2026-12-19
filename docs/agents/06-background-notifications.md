# Background & Notification Design

> How the client keeps a paid VPN session alive in the background and
> communicates state changes to the user — the Android-specific half of the
> architecture.

## Background execution model

| Mechanism | Component | Purpose |
| --- | --- | --- |
| Foreground service (`specialUse`, subtype `vpn`) | `DvpnVpnService` (:core:vpn) | Owns the WireGuard tunnel for the whole session; posted notification id 1001 on channel `dvpn_tunnel` |
| Session-scoped coroutine loop | `SessionOrchestrator` keepalive | Every 20 s: session status refresh, voucher settlement (every 3rd tick), escrow top-up when low |
| `@HiltWorker` periodic worker | `KeepaliveWorker` (20 min, `KEEP` policy) | Watchdog for OEM killers / Doze: if a persisted session exists but the tunnel is down, triggers reattach |
| Boot receiver | `BootCompletedReceiver` | After reboot: no auto VPN start (Android 15+ restrictions + user trust); schedules the watchdog and posts an "session interrupted" alert |
| Battery exemption prompt | `BatteryOptimizationHelper` | One-time recommendation while a paid session is active; exemption is always the user's explicit choice |

## Notification channels

| Channel | Importance | Id(s) | Content |
| --- | --- | --- | --- |
| `dvpn_tunnel` | LOW | 1001 | Ongoing FGS status (owned by :core:vpn) |
| `dvpn_events` | DEFAULT | 2001 | Connected / Reconnecting / Disconnected lifecycle events |
| `dvpn_alerts` | HIGH | 2001 | Tunnel lost, session interrupted (boot), escrow low, payment issues |

`POST_NOTIFICATIONS` (API 33+) is requested once on first launch; event and
alert notifications are silently skipped when not granted — the FGS
notification is exempt and always shows.

## Auto-reconnect ladder

On unexpected tunnel death while a session is active (CONNECTED → ERROR /
DISCONNECTED, observed via `VpnTunnel.state`):

1. Attempt 1 after 2 s: in-place WireGuard restart with `currentConfig()`.
2. Attempt 2 after 5 s: restart again, then verify connectivity.
3. Attempt 3 after 10 s: full re-open — close the stale node session
   best-effort, open a NEW session on the SAME payment channel (no new
   on-chain transaction; the channel and its escrow remain valid), fresh
   WireGuard keypair, tunnel start, egress verification.
4. Exhausted → `dvpn_alerts` notification "VPN connection lost" and
   `SessionEvent.Failed`.

## Process-death reattach

WireGuard private keys are memory-only by design. If the process dies while
a session is persisted (`ActiveSessionStore`), the old session cannot be
resumed (the node pins the peer key at open), so `reattachAfterProcessDeath`
closes the stale session best-effort and opens a new one on the same channel.
If the node refuses, the store is cleared and a tunnel-lost alert is posted.

## Escrow economics (8-decimal DVPN)

- Default deposit: `2_000_000` base units = 0.02 DVPN.
- Top-up trigger: consumed + 500k margin > escrow → sign/post voucher, then
  `fundChannels` with another 0.02 DVPN, best-effort.
- Voucher settlement cadence: every 3rd keepalive tick (~60 s).
- Disconnect: final voucher (cumulative consumption) → `closeSession` →
  `startCloseChannel`; the node redeems on-chain, rent is reclaimed later
  from the wallet screen.
