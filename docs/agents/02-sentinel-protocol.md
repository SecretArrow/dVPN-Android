# 02 — Sentinel Protocol Porting Contract (Kotlin / Android)

Authority: sentinel-go-sdk v3 (`/tmp/sentinel-solana/sentinel-go-sdk`), dvpn Anchor program
(`/tmp/sentinel-solana/sentinel-programs`, IDL `idl/dvpn.json`), client daemon
(`sentinel-dvpnd/internal/client`). Devnet facts: program `J52dyXW3a6mkatvrQct3fo6dA9vqUtcsdBt5gGqrTBXs`,
config PDA `Cu5vofxVQgZXRVwfBqApw84ZWy1hjhDmHkznyDr6TRiQ` (bump 255), mint
`Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa` (6 decimals), Token-2022 program
`TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb`, ATA program `ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL`.

## 1. Request authentication (auth/request.go, auth/auth.go)

### 1.1 Headers (all four required on every signed request)

| Header | Content |
|---|---|
| `X-Sentinel-Signer` | base58 (Solana) ed25519 public key of the signer |
| `X-Sentinel-Nonce` | base64 (standard alphabet) of 16 random bytes |
| `X-Sentinel-Signature` | base64 of the 64-byte ed25519 signature |
| `X-Sentinel-Timestamp` | decimal unix seconds (int64) |

Unsigned paths: `GET /v1/health`, `GET /v1/metadata` (server middleware skips
signature + signer rate-limit for exactly these two; every other route 401s without headers).

### 1.2 Signed message byte layout — CORRECTED

The prompt's assumed layout (`domain‖method‖path‖body‖timestamp‖nonce`) is **wrong**.
`RequestMessage(method, path, body, signedUnix, nonce)` (auth/request.go:70-82) builds a
length-prefixed buffer; the body enters only as its SHA-256 digest, and the domain is
prepended by `Sign()` (auth/auth.go:158: `ed25519.Sign(key, domain[:] ‖ msg)`), NOT part of
`RequestMessage`. Exact layout:

```
message = RequestMessage(method, path, body, signedUnix, nonce)   -- built WITHOUT the domain
sig     = ed25519_sign(privkey, DOMAIN_API_REQUEST ‖ message)     -- domain prepended in Sign()

Byte diagram of the full pre-signature input (88 + M + P bytes):

+--------+-----+-------------------------------------------+
| offset | size| field                                      |
+--------+-----+-------------------------------------------+
| 0      | 32  | DOMAIN_API_REQUEST = sha256("sentinel-    |
|        |     | dvpn/api-request/v1") = cfc919d8360f88cf  |
|        |     | 73f2e6a91518f7e8f8a66e03a020845563025b6dc  |
|        |     | e83a900                                    |
| 32     | 1   | len(method)  u8 (min(len,255))            |
| 33     | M   | method  ASCII ("GET"/"POST"/"DELETE")     |
| 33+M   | 2   | len(path)  u16 LITTLE-ENDIAN (≤65535)     |
| 35+M   | P   | path  URL path only, NO query string      |
|        |     | (Go: req.URL.Path), e.g. "/v1/sessions"   |
| 35+M+P | 8   | signedUnix  u64 LITTLE-ENDIAN             |
| 43+M+P | 16  | nonce  raw 16 random bytes                |
| 59+M+P | 32  | sha256(body)  body digest; empty body =   |
|        |     | e3b0c442…7852b855                          |
+--------+-----+-------------------------------------------+
total = 32 + 1 + M + 2 + P + 8 + 16 + 32  (M = len(method), P = len(path))
```

Key facts for the Kotlin port:
- Method and path are **length-prefixed** (u8 and LE u16 respectively); timestamp is LE u64.
- Only the **path** is signed — query strings are not covered (no endpoint uses them).
- The **body is hashed**, never inlined.
- Constants: `MaxRequestSkew = 60s` (server rejects |now − signedUnix| > 60), nonce replay
  window `RequestNonceWindow = 10m` (server TTL cache). Client should generate a fresh
  cryptographically random nonce per request.
- Other domains (sha256, all 32B): `sentinel-dvpn/node-metadata/v1` = `e4eed6ca…c833a674`,
  `sentinel-dvpn/provider-metadata/v1` = `2bce9488…d915b522`,
  `sentinel-dvpn/ticket/v1` = `3a5f7e2c…36ff4a21`,
  `sentinel-dvpn/ticket-request/v1` = `bc992948…5db97acaa`.

## 2. SignedMessage and metadata verification (auth/auth.go, nodeapi/nodeapi.go)

`SignedMessage` JSON: `{ "payload": <object>, "signature": <base64 88 chars = 64B>,
"signer": <base58 pubkey> }`.

- `SignMessage(key, domain, value)`: `payload = json.Marshal(value)`;
  `signature = ed25519_sign(key, domain ‖ sha256(payload))` — note the payload is **hashed**
  before signing; `signer = key.PublicKey()`.
- `Verify(domain)`: `ed25519_verify(signer, domain ‖ sha256(payload), signature)`; signature
  must be exactly 64 bytes.

### 2.1 Node metadata (GET /v1/metadata → SignedMessage of `Metadata`)

`MetadataClaims` (fields extracted from the payload): `version` (u8, must equal 1),
`subject` (`node` field = on-chain Node PDA address), `owner` (must equal on-chain
`node.owner`), `operator` (must equal `signed.signer` — i.e. the payload operator key must
be the key that signed), `program_id` (must equal the dVPN program ID), `expires_unix`,
`issued_unix`.

Verification order (`VerifyMetadata`):
1. Signature check under `DomainNodeMetadata`.
2. Decode payload, extract claims.
3. Mismatch checks: version == 1; subject == expected node PDA; owner == on-chain node
   owner; program_id == program; operator == signer.
4. `now < expires_unix` (else `metadata expired`); `issued_unix <= now + 60s` (else
   `issued in the future`); `expires_unix − issued_unix <= TTL` where `MetadataTTL = 1h`
   (else `window too long`).
5. `Authorize`: if `signer != owner`, the node owner must hold an on-chain Grant PDA for
   the signer with permission `PermUpdateNode` (0x2) covering subject = the Node PDA
   (targets: [node], or the zero-pubkey wildcard grant).

`Metadata` payload (nodeapi/api.go `Metadata`): `api{urls[], tls_sha256}`,
`bandwidth{download_bytes_per_second, upload_bytes_per_second}`, `expires_at`, `issued_at`,
`handshake_dns` (bool), `location{country, city?, latitude?, longitude?}`, `node`,
`operator`, `owner`, `peers{current, max}`, `program_id`, `sdk_version`,
`service{name, payload}` (per-protocol: wireguard `{port, public_key}`, openvpn
`{ca, port, protocol(tcp|udp), tls_crypt}`, v2ray/xray `{inbounds[]}`, amneziawg
`{extensions, port, public_key}`, hysteria2 `{obfs_password, port, tls_pin}`),
`settlement{heartbeat_seconds, min_channel_prepay_bytes, min_channel_prepay_seconds,
min_lease_prepay_seconds, prices{channel_price_per_gb, channel_price_per_hour,
lease_price_per_hour}}`, `version`.

Client discovery (`nodeapi.Discover`): fetch Node account on chain → parse `uri` from the
337-byte Node account (uri_len u8 + uri[128]) → GET /v1/metadata (insecure TLS ok for
discovery) → verify as above → validate payload against the OpenAPI schema → check each
`api.urls` parses → afterwards compare `settlement.prices` against on-chain
`channel_price_per_gb` / `channel_price_per_hour` / `lease_price_per_hour` (mismatch =
`ErrNodePriceChanged`). All subsequent requests use a **TLS-pinned** client
(`api.tls_sha256`) that also signs headers.

## 3. Node REST API contract (openapi.yaml, 12 endpoints)

Base: node `uri` from the on-chain account (e.g. `https://host:port`). All bodies
`application/json`; errors are `{"error":{"code":"<code>","message":"..."}}` (message ≤256
printable ASCII chars). `429` responses carry a `Retry-After` header.

1. `GET /v1/health` → 200 `{"status":"ok","version":"<node sdk version>"}`. Unsigned.
2. `GET /v1/metadata` → 200 `SignedMessage` (payload = Metadata). Unsigned.
3. `POST /v1/sessions` (signed) body `OpenSessionRequest`:
   `{"credential":{"type":"channel"|"ticket"|"ticket_request","channel"?:<base58>,
   "ticket"?:<b64 borsh SignedTicket>,"ticket_request"?:<b64 borsh SignedTicketRequest>},
   "peer":{"type":"wireguard","payload":{"public_key":"<client wg pubkey b64>"}},
   "terms"?:{"basis":"per_gb"|"per_hour","price":<u64>},
   "voucher"?:{"cumulative":<u64>,"signature":"<b64 88 chars>"}}`.
   `terms`+`voucher` are present exactly when spending a voucher-mode channel.
   Response 200 `OpenSessionResponse`: `{"session_id":"<uuid v4>","peer":{"id","type",
   "payload":{...}},"consumption":{...},"ledger":{...},"expires_at"?:i64,"ticket"?:b64}`.
   WireGuard peer payload = `WireGuardPeerResponse`:
   `{"addresses":["10.x.y.z/32", ...],"mtu":<i32>,"port":<i32>,"public_key":"<node wg pubkey>"}`.
   (AmneziaWG adds `extensions.obfuscation{h1..h4,i1..i5,jc,jmax,jmin,s1..s4}`; openvpn
   returns `{ca,password,port,protocol,tls_crypt,username}`; xray/v2ray return
   `{inbounds:[{port,protocol,security,transport,flow?,tls_pin?,extensions?{reality{...}}}],uuid}`.)
4. `GET /v1/sessions/{id}` (signed) → 200 `Session`:
   `{"status":"active"|"closing"|"closed","close_reason"?:<string>,"consumption":{...},
   "ledger":{...}}`.
5. `DELETE /v1/sessions/{id}` (signed) → 204 no body.
6. `GET /v1/sessions/{id}/events` (signed) → 200 `text/event-stream` (SSE, see §6).
7. `GET /v1/channels/{channel}` (signed, channel = base58 PDA) → 200 `Position`
   `{"consumption":Consumption,"ledger":Ledger}`.
8. `POST /v1/channels/{channel}/vouchers` (signed) body
   `{"voucher":{"cumulative":<u64>,"signature":"<base64 of 64B sig>"}}` → 200 `Position`
   (the node's post-redemption view).
9. `GET /v1/leases/{lease}` (signed) → 200 `Position`.
10. `POST /v1/leases/{lease}/vouchers` (signed) → 200 `Position`.
11. `GET /v1/leases/{lease}/events` (signed) → SSE stream.
12. (SSE framing shared by 6/11): server-sent events; frames `event: closed\ndata:
    {"reason":"..."}\n\n` and `event: voucher_request\ndata: {Consumption, Ledger}\n\n`;
    comment frames (`: ping`) serve as heartbeats. Session ids are UUID v4
    (`^[0-9a-f]{8}-...$`, max 36 chars).

`Consumption` = `{"owed_base_units":u64,"settled_base_units":u64,"usage":{"rx_bytes":u64,
"seconds":u64,"tx_bytes":u64}}`.
`Ledger` = `{"basis":"per_gb"|"per_hour","price":u64,"escrow_base_units":u64,
"cumulative_base_units":u64,"redeemed_base_units":u64,"opened_at":i64,"status":"open"|
"closing","signature"?:b64(88)}` — `signature` is the operator's voucher-style signature
over the cumulative value when cumulative > redeemed (see §4 message; verified by client).

### 3.1 Building the WireGuard tunnel from the peer response

Client flow (wgcore/client.go + wireguard/templates/client.conf.tmpl): before POST the
client generates a fresh wg private key, derives the public key, and sends only the public
key in `peer.payload`. On response it writes a config:

```
[Interface]
Address = <addresses joined ", ">      # from peer response
PrivateKey = <client private key>       # generated locally
MTU = <mtu>                             # from peer response (node default 1420)

[Peer]
PublicKey = <public_key>                # node's wg public key
Endpoint = <node api host>:<port>       # NOTE: endpoint host = API host, port from response
AllowedIPs = 0.0.0.0/0, ::/0            # Windows: 0.0.0.0/1, 128.0.0.0/1, ::/1, 8000::/1
PersistentKeepalive = 25
```

Then `wg-quick up` (or wireguard-go) and poll `wg transfer` until stats are readable. The
client samples `{rx_bytes, tx_bytes}` locally from wg stats; `seconds` accrues while
connected. For Android: map to `InetEndpoint`, `InetNetworkAddress`, keepalive 25s.

## 4. Voucher signing (voucher/voucher.go, crates/dvpn/core/src/voucher.rs)

80-byte message, built as:

```
+--------+-----+-------------------------------------------+
| offset | size| field                                      |
+--------+-----+-------------------------------------------+
| 0      | 32  | domain = sha256("sentinel-dvpn/channel-voucher/v1")
|        |     |   = 0a34aa1e233037f6558a364baf39c430236bdfc99943bdeec1bae0ee7222b354 |
| 32     | 32  | subject = channel PDA (32 raw bytes)      |
| 64     | 8   | opened_at  = i64 LE (channel.opened_at)   |
| 72     | 8   | cumulative = u64 LE (total ever promised) |
+--------+-----+-------------------------------------------+
```

`signature = ed25519_sign(voucher_signer_key, message[0..80])` — **no payload hashing and
no extra domain prefixing**: the domain is already the first 32 bytes of the message (this
differs from request/metadata signing). On-chain `redeem_channel_vouchers` verifies exactly
`ed25519(channel.voucher_signer, channel_voucher_message(channel.key, channel.opened_at,
voucher.cumulative_amount))`, requires `cumulative_amount <= channel.escrow` and
`> channel.redeemed`, then moves `gross = cumulative − redeemed` into node revenue minus
`fee_bps` protocol fee. Batch rules: remaining accounts = channel accounts, sorted unique,
same non-empty length as the voucher vec. Lease variant uses domain
`sentinel-dvpn/lease-voucher/v1` = `98a66b3e1f237c2e538a89bff2833c604b340b70023ec1403659ae9eb559d1c3`.

JSON wire form (`POST .../vouchers`): `{"voucher":{"cumulative":<u64>,
"signature":"<std base64 of the 64-byte sig>"}}` (88 chars). The `cumulative` value is the
**cumulative promised amount**, monotonically non-decreasing per channel, clamped to
escrow; the daemon computes it with the `Payer` (§6).

## 5. On-chain instructions (IDL dvpn.json; Rust programs/dvpn/src/instructions/channel.rs)

Anchor discriminants (8B, prefix every instruction data): `open_channel` = `5b2dfd478ca66b6d`,
`fund_channels` = `bbf382baf9c6c33d`, `start_close_channel` = `5850cac5fbd3ab6d`,
`close_channel` = `006824014200679d`, `redeem_channel_vouchers` = `74d5f50fb0a75e7c`.

These are the FORWARD first 8 bytes of `sha256("global:<snake_case_name>")`.
(An earlier revision of this doc listed the byte-REVERSED values; the
deployed devnet program dispatches on the forward bytes — verified against
live `open_channel` transactions and a `simulateTransaction` run on
2026-12-20, where the reversed prefix fails with `InstructionFallbackNotFound`
/ error 101 before any account check.)

### 5.1 open_channel — accounts in IDL order

| # | Account | W/S | Derivation / constraint |
|---|---|---|---|
| 0 | signer | W,S | the wallet/daemon key (payer of fees) |
| 1 | config | R | PDA [b"config"], program-wide |
| 2 | owner | R | the position owner (== signer when not delegated) |
| 3 | grant | W,optional | PDA [b"grant", owner, signer, grant.target]; omit (pass program ID) if signer==owner |
| 4 | user | W | PDA [b"user", owner]; created lazily if empty |
| 5 | node | R | PDA [b"node", node.owner, node.node_id]; must be Listed and live (listed_at + node_listing_ttl_seconds > now) |
| 6 | channel | W | PDA [b"channel", owner, channel_id[32]] — new account; rent from rent_payer |
| 7 | vault | W | the escrow token account STORED in the config account at data offset 105 (NOT derivable as ATA(config, mint); deriving it produced a nonexistent account and every channel tx failed — verified on devnet 2026-12-20) |
| 8 | mint | R | must equal config.mint |
| 9 | owner_token | W | the owner's FUNDED token account for the mint — devnet faucet tooling often credits auxiliary (non-ATA) token accounts, so resolve via `getTokenAccountsByOwner` and prefer the first account with balance; must be passed writable |
| 10 | token_program | R | `TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb` |
| 11 | rent_payer | W,S | pays channel+user rent; usually == signer |
| 12 | system_program | R | `11111111111111111111111111111111` |

Args (borsh after discriminator): `channel_id: [u8;32]` (random 32 bytes in the daemon),
`escrow: u64`, `terms: PositionTerms`, `channel_rent_recipient: Pubkey`,
`user_rent_recipient: Pubkey`. `PositionTerms` borsh enum: variant 0 `Voucher{voucher_signer:
Pubkey}` → `0x00 ‖ pubkey32`; variant 1 `Stream{expected_rate_per_hour: u64}` →
`0x01 ‖ u64 LE`. Stream requires `expected_rate_per_hour == node.channel_price_per_hour`
(else `NodePriceChanged`); Voucher requires the signer key be a prime-order curve point.
Rent recipients must be the signer or the rent_payer (else `InvalidRentRecipient`).
Escrow funding order: grant allowance is charged, then the program draws from
`user.balance` (refundable balance parked in the User PDA) first, and any shortfall is
transferred `owner_token → vault` (as owner, or delegate via config PDA when delegated).
Paused check: `paused_mask & 0x20` (PauseChannelOpens) must be clear.

### 5.2 fund_channels

Accounts: signer(W,S), config, owner, user(W, PDA [b"user",owner]), grant(W,optional),
vault(W), mint, owner_token(W), token_program. Args: `amounts: Vec<u64>`. Remaining
accounts: the channel PDAs to fund — **sorted, unique, same non-empty length as amounts**.
Semantics per channel i: channel.owner == owner, status Open, covered by grant target;
`channel.escrow += amounts[i]` (stream-mode channels checkpoint `stream_base` /
`stream_started_at` first); funding draws from user.balance first, then one consolidated
`owner_token → vault` transfer for the total wallet shortfall. Emits `ChannelFunded` per
channel. Grant needs `PermFundChannels` (0x2000000).

### 5.3 start_close_channel / close_channel

`start_close_channel` (signer, config, channel(W), grant(optional)): **voucher-mode
only**; requires status Open; signer = owner or grant with `PermStartCloseChannel`
(0x4000000) covering [channel, node]; sets `status = Closing`, `close_started_at = now`.
`close_channel` (signer, config, channel(W, closed→rent_recipient), user(W, PDA
[b"user", channel.owner]), grant(optional), node(optional, required for stream),
rent_recipient(W, = channel.rent_recipient)): voucher mode requires status Closing AND
`now >= close_started_at + config.channel_close_grace_seconds` (the **grace window**,
during which the node may still redeem vouchers; `GraceNotElapsed` otherwise); forfeits 0.
Stream mode closes directly (no start needed), settles accrued stream time into node
revenue (node account required), requires `PermCloseChannel` (0x8000000). Both return
`escrow − redeemed` to `user.balance` and decrement `user.open_channels`; the channel
account rent goes to `rent_recipient`. Daemon behavior: after DELETE /v1/sessions it sends
`start_close_channel`, marks the local channel Closing, and a background loop closes
channels once `close_started_at + ChannelCloseGraceSeconds` has elapsed.

### 5.4 redeem_channel_vouchers (node-side, for completeness)

Accounts: signer(node operator), config, node(W, PDA [b"node", node.owner, node.node_id]).
Args: `vouchers: Vec<Voucher>` where `Voucher = {cumulative_amount: u64, signature: [u8;64]}`
(borsh: u64 LE ‖ 64 raw bytes). Remaining accounts: channels (sorted, unique, same length).
Per channel: `channel.node == node`, `channel.node_opened_at == node.opened_at` (else
`NodeReopened` — node re-listed), mode voucher, signature check per §4, `cumulative ≤
escrow`, skip if `≤ redeemed`; moves `gross − fee_bps*gross` to node.revenue, fee to
node.fees_accrued, sets `channel.redeemed = cumulative`. Errors if nothing was redeemable
(`RedeemableZero`).

## 6. Session lifecycle state machine

States (client view): `Disconnected → Discovering → Opening (chain) → Connecting (REST) →
Active → Closing → Closed`.

1. **Discover**: fetch Node account (337B, layout per 01-intro: 8B Anchor disc + node_id32
   + owner32 + status u8 + listed_at i64 + channel_price_per_gb u64 + channel_price_per_hour
   u64 + lease_price_per_hour u64 + protocols u32 + country[2] + uri_len u8 + uri[128] +
   bond u64 + revenue u64 + fees_accrued u64 + rent_recipient32 + opened_at i64 + bump u8 +
   reserved[32]). Protocol bits: wireguard=1, v2ray=2, openvpn=4, amneziawg=8, xray=16,
   hysteria2=32 (u32 bitmask). Verify node Listed and live.
2. **Verify metadata** (§2): GET /v1/metadata, check signature/claims/prices; keep the
   pinned TLS client for all later calls.
3. **Open/fund position** (voucher mode): if no channel, `open_channel` with random
   channel_id, escrow (daemon default cfg.EscrowBaseUnits), terms Voucher{voucher_signer =
   client key}, rent recipients = signer. If reusing a channel: fetch it, require
   `channel.node == node` and status Open (else 404 channel_not_open). Optionally
   `fund_channels` to top up. Stream mode uses terms Stream{node.channel_price_per_hour}
   and skips vouchers entirely.
4. **Connect**: build terms `{basis: per_gb (default) or per_hour, price:
   node.channel_price_per_gb|per_hour}`; compute the prepay block =
   `PrepayBlock(terms, configured, node min prepay, max)` (floor = unit/price + 1 so a
   block costs ≥2 base units); GET /v1/channels/{channel} → verify ledger (status open,
   escrow/redeemed/opened_at match chain, `owed ≤ cumulative`, `settled` within the local
   bound, price match; if `cumulative > redeemed` verify the operator's `signature` over
   the §4 message). Compute opening cumulative = min(escrow, max(paid, owed + blockOwed))
   with `Opening()`; if headroom < min-block/2 → insufficient escrow. Sign the voucher and
   POST /v1/sessions with `{credential:{type:channel, channel}, peer, terms, voucher}`.
   On 409 `channel_node_stale` (node re-listed): start_close_channel the stale channel and
   transparently open a new one.
5. **Activate**: verify `peer.type` matches the negotiated service; write the wg config
   (§3.1); bring the tunnel up; apply kill-switch/DNS if configured.
6. **Run loop** (SSE first, poll fallback): subscribe GET /v1/sessions/{id}/events with a
   watchdog of `missed_heartbeats × settlement.heartbeat_seconds`; on
   `voucher_request` (payload = Position{Consumption, Ledger}) or on the local sample
   ticker, read local wg stats, **audit** the node's numbers (`usage ≤ local + tolerance%`,
   `settled` unchanged, `owed == settled + Owed(usage)`), then `Payer.Next()` decides: issue
   iff `headroom(paid, owed) ≤ blockOwed/2` and `paid < escrow`; new cumulative =
   `min(escrow, owed + blockOwed)`; sign (§4) and POST /v1/channels/{channel}/vouchers;
   on 200 verify the returned Position and `payer.RecordIssued(cumulative)`. Poll
   GET /v1/sessions/{id} on an interval as backup; `status != active` must carry
   `close_reason`. `Session`/`Ledger` status is `active`/`open`, then `closing` (node saw
   start_close_channel or is shutting down), then `closed`.
7. **Close**: DELETE /v1/sessions/{id} (node tears down the peer, reason "closed by
   client"), then on chain `start_close_channel`; after
   `channel_close_grace_seconds` (from Config) send `close_channel`, which returns
   `escrow − redeemed` to user.balance. Unexpected closes (reason strings): see §8.

Session ledger bookkeeping (mirrors `Session`/`Ledger`): `{basis, price, escrow_base_units,
redeemed_base_units, cumulative_base_units (signed total), status open|closing}` and
`Consumption {owed_base_units, settled_base_units, usage{rx_bytes, tx_bytes, seconds}}`;
`spent = owed − min(owed, settled)`. Owed math: `per_gb` unit = 1_000_000_000 bytes,
`per_hour` unit = 3600 seconds; `Owed = ceil(amount × price / unit)` (saturating); amount
per_gb = rx+tx, per_hour = seconds.

## 7. Kotlin port interface sketch (types only)

```kotlin
class SolanaPubKey(val bytes: ByteArray)      // 32B; base58 codec external
class Signature(val bytes: ByteArray)         // 64B

enum class Basis(val wire: String, val unit: ULong) { PER_GB("per_gb", 1_000_000_000uL), PER_HOUR("per_hour", 3_600uL) }
data class Terms(val basis: Basis, val price: ULong)
data class Usage(val rxBytes: ULong, val txBytes: ULong, val seconds: ULong)
data class Consumption(val owedBaseUnits: ULong, val settledBaseUnits: ULong, val usage: Usage)
data class VoucherDto(val cumulative: ULong, val signature: String)  // b64
sealed interface PositionTerms {
    @SerialName("0") data class Voucher(val voucherSigner: SolanaPubKey) : PositionTerms
    @SerialName("1") data class Stream(val expectedRatePerHour: ULong) : PositionTerms
}

interface AuthSigner {
    val publicKey: SolanaPubKey
    fun signRequest(method: String, path: String, body: ByteArray?, timestampUnix: Long): RequestSignature // §1.2
    fun signMessage(domain: Domain, payloadJson: String): SignedMessage
}
data class RequestSignature(val signer: String, val nonceB64: String, val signatureB64: String, val timestampUnix: Long)

interface VoucherSigner {
    fun channelVoucher(channelPda: SolanaPubKey, openedAtUnix: Long, cumulative: ULong): VoucherDto
    fun leaseVoucher(leasePda: SolanaPubKey, openedAtUnix: Long, cumulative: ULong): VoucherDto
}

interface NodeApiClient {
    suspend fun health(): Health
    suspend fun metadata(): SignedMetadata                       // payload + sig + signer
    suspend fun openSession(req: OpenSessionRequest): OpenSessionResponse
    suspend fun getSession(id: UUID): Session
    suspend fun closeSession(id: UUID)
    suspend fun sessionEvents(id: UUID): Flow<NodeEvent>         // SSE: Closed(reason) | VoucherRequest(position) | Heartbeat
    suspend fun getChannel(channel: SolanaPubKey): Position
    suspend fun sendChannelVoucher(channel: SolanaPubKey, voucher: VoucherDto): Position
    suspend fun getLease(lease: SolanaPubKey): Position
    suspend fun sendLeaseVoucher(lease: SolanaPubKey, voucher: VoucherDto): Position
}

interface SentinelProgram {                                       // returns tx signature
    suspend fun openChannel(p: OpenChannelParams): Result<TxReceipt>
    suspend fun fundChannels(channels: List<SolanaPubKey>, amounts: List<ULong>): Result<TxReceipt>
    suspend fun startCloseChannel(channel: SolanaPubKey, signer: SolanaPubKey, grant: SolanaPubKey?): Result<TxReceipt>
    suspend fun closeChannel(channel: SolanaPubKey, signer: SolanaPubKey, user: SolanaPubKey,
                             grant: SolanaPubKey?, node: SolanaPubKey?, rentRecipient: SolanaPubKey): Result<TxReceipt>
    suspend fun redeemChannelVouchers(node: SolanaPubKey, channels: List<SolanaPubKey>, vouchers: List<ChainVoucher>): Result<TxReceipt>
    suspend fun config(): Config                                  // cached config PDA
    suspend fun findGrant(owner: SolanaPubKey, signer: SolanaPubKey, permission: ULong, vararg subjects: SolanaPubKey): Grant?
}

class SessionManager(
    private val nodeApi: NodeApiClient, private val program: SentinelProgram,
    private val auth: AuthSigner, private val vouchers: VoucherSigner,
) {
    suspend fun connect(node: SolanaPubKey, credential: Credential, opts: ConnectOptions): SessionHandle
    suspend fun stop(handle: SessionHandle, closeChannel: Boolean = true)
    val events: Flow<SessionEvent>                                 // state, consumption, closes
}
```

## 8. Error taxonomy

HTTP statuses (api/error.go): **400** bad_request / invalid_voucher_signature /
mode_not_voucher / mode_not_stream / terms_rejected / voucher_exceeds_escrow /
request_too_large; **401** unauthorized (missing/invalid signature headers, bad signature,
timestamp outside ±60s, nonce replay — also raised when the signer is not the channel
voucher signer); **402** payment_required — lease_not_funded, prepay_below_minimum;
**404** not_found / session_not_found / channel_not_open; **405** method_not_allowed;
**409** conflict / peer_limit_reached / channel_node_stale; **429** rate_limited
(+ Retry-After); **499** client_closed_request (node-side log only); **500** internal.

Node close reasons (SSE `closed` event / Session.close_reason, exact strings):
"closed by client", "closed by operator", "credit exhausted" (escrow spent), "data cap
reached" (ticket), "idle", "close grace elapsed", "position closing", "position closed on
chain", "lease not funded", "no enforcer", "replaced", "retrying close", "ticket expired".

On-chain errors worth mapping (code = 6000 + n): Unauthorized 6000, OperationPaused 6001,
NodeNotListed 6015, NodeNotLive 6016, NodePriceChanged 6017, ChannelNotOpen 6032,
ChannelNotClosing 6033, VoucherExceedsEscrow 6034, GraceNotElapsed 6035, RedeemableZero
6036, ModeNotVoucher 6037, ModeNotStream 6038, InvalidVoucherSignature 6039,
BatchLengthMismatch 6040, BatchNotSorted 6041, NodeReopened 6042, ArithmeticOverflow 6043,
GrantExpired 6045, PermissionNotGranted 6046, GrantTargetMismatch 6047,
InvalidVoucherSigner 6048 (non-prime-order key), MissingRentRecipient 6049,
InvalidRentRecipient 6050.

Retry policy (tx package): simulate first (compute-unit margin +20%, cap 1.4M CU), retry
on blockhash-expired only (default 3 attempts / 2s), skip preflight, confirm by WS +
signature-status polling (60s timeout); treat send-then-unknown as **indeterminate** (the
daemon keeps the channel row `pending` and re-resolves by fetching the PDA for up to 60s,
TTL 5m) — the Kotlin port must do the same rather than assuming failure.
