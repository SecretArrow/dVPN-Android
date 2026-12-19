# dVPN-Android

[![CI](https://github.com/SecretArrow/dVPN-Android/actions/workflows/ci.yml/badge.svg)](https://github.com/SecretArrow/dVPN-Android/actions/workflows/ci.yml)
[![Release](https://github.com/SecretArrow/dVPN-Android/actions/workflows/release.yml/badge.svg)](https://github.com/SecretArrow/dVPN-Android/actions/workflows/release.yml)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

Unofficial, community-built **Sentinel Android** dVPN client — a decentralized
VPN running on the Solana blockchain. Nodes are discovered from on-chain
accounts, tunnels are WireGuard-based, and sessions are paid per-second through
on-chain payment channels in DVPN.

> **Status: devnet only.** The client targets the Sentinel devnet program; no
> Mainnet program is deployed yet. See the disclaimer below.
>
> **Devnet token scale:** the devnet DVPN mint
> (`Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa`, Token-2022) has **6 decimals**
> — 1 DVPN = 1_000_000 base units. All UI amounts scale by the environment's
> mint decimals, never a hard-coded 10^8.

## Architecture

```
                    ┌─────────────────────────────────────┐
                    │                :app                 │
                    │  Compose UI · Hilt DI · navigation  │
                    │  FGS notifications · keepalive &    │
                    │  reconnect workers (WorkManager)    │
                    └───────┬─────────┬─────────┬─────────┘
                            │         │         │
             ┌──────────────▼──┐  ┌───▼──────┐  ▼──────────────┐
             │  :core:sentinel │  │ :core:vpn│ │  :core:wallet │
             │  node registry, │  │ WireGuard│ │ BIP39/SLIP-10,│
             │  profiles, escrow│ │ tunnel,  │ │ encrypted     │
             │  & channel APIs │  │ FGS host │ │ key storage   │
             └──────┬──────────┘  └────┬─────┘  └──────┬───────┘
                    │                  │               │
             ┌──────▼──────────────────▼───────────────▼──────┐
             │                 :core:solana                   │
             │   RPC client, transaction building & signing   │
             └────────────────────────────────────────────────┘
```

## Modules

| Module | Type | Responsibility |
|---|---|---|
| `:app` | Android app | Compose UI, DI wiring, foreground-service notifications, keepalive/auto-reconnect workers |
| `:core:solana` | Kotlin JVM | Solana RPC client, transaction building and ed25519 signing primitives |
| `:core:sentinel` | Kotlin JVM | Sentinel protocol: node registry accounts, profile parsing, escrow and payment-channel state |
| `:core:vpn` | Android library | WireGuard tunnel management (`VpnService`), the `DvpnVpnService` foreground service |
| `:core:wallet` | Kotlin JVM | BIP39 mnemonic wallet, SLIP-10 derivation, EncryptedSharedPreferences key storage, biometric gate |

## Features

- **Wallet** — BIP39 mnemonic creation/import, SLIP-10 ed25519 derivation,
  keys stored in EncryptedSharedPreferences (Keystore-backed master key),
  biometric-gated reveal, cross-network transaction guard.
- **Node discovery** — node accounts read straight from the on-chain
  registry; metadata (endpoint, price, location, moniker) is verified before
  a profile is accepted.
- **Channel payments** — on-chain escrow and payment-channel accounting in
  DVPN (Token-2022, 6 decimals), pay-per-second metering, escrow exhaustion
  alerts.
- **WireGuard tunnel** — production WireGuard userspace tunnel hosted in a
  `specialUse` foreground service with an ongoing status notification.
- **Session resilience** — WorkManager keepalive worker, automatic
  reconnection, boot receiver re-attaches to a persisted session.
- **Devnet** — the default (and currently only) environment.

## Building

Requirements: **JDK 17** (Temurin recommended; the foojay resolver plugin
provisions the toolchain automatically), **Android SDK 35**, and Gradle 8.7
via the included wrapper — no local Gradle install needed.

```bash
./gradlew assembleDebug        # debug APK -> app/build/outputs/apk/debug/
./gradlew assembleRelease      # release APK (debug-key signed, see below)
```

Set `ANDROID_HOME` or create `local.properties` with `sdk.dir=/path/to/android-sdk`.

## Testing

```bash
./gradlew test                # unit tests, all modules
./gradlew :app:testDebugUnitTest
./gradlew connectedDebugAndroidTest   # instrumented tests (device/emulator)
```

Protocol decoding is pinned by a golden fixture
(`core/sentinel/src/test/resources/node_account_golden.json`) so account-layout
regressions are caught in CI.

## CI/CD

Two workflows under `.github/workflows/`:

- **CI** (`ci.yml`) — on pushes and PRs to `main`: `build-and-test` runs all
  module unit tests then assembles debug and release APKs (uploaded as
  artifacts); `manifest-audit` runs `scripts/ci_validate.sh`, a repository
  validator that fails the build on placeholder tokens, manifest drift,
  missing modules/fixtures, plugin-catalog mismatches, absolute paths, or
  committed secrets.
- **Release** (`release.yml`) — on `v*` tags or manual dispatch: assembles a
  release APK, generates changelog-style release notes from commit history,
  and publishes a GitHub Release with the APK attached.

## Signing

Release builds currently fall back to the **debug signing key** so that
`assembleRelease` works for everyone without access to the private release
key. CI decodes a proper upload keystore when the `KEYSTORE_BASE64` secret is
configured; see [docs/RELEASE_SIGNING.md](docs/RELEASE_SIGNING.md) for the
recommended environment-based `signingConfig` and the exact GitHub secrets to
set.

## Security

Key-material handling is audited in
[docs/agents/07-security-audit.md](docs/agents/07-security-audit.md): mnemonic
storage (EncryptedSharedPreferences + Keystore/StrongStack), memory zeroization,
metadata signature verification, RPC certificate pinning, and the devnet/mainnet
transaction guard. Never commit keystores or keys — the CI validator greps for
token and private-key patterns and fails if any are found.

## Disclaimer

This is an **unofficial, community client**. It is not affiliated with or
endorsed by the Sentinel Foundation. It currently targets **devnet only** — no
Mainnet program is deployed yet — and should be considered experimental
software: use at your own risk, and never fund wallets with more than you can
afford to lose.

## License

[Apache-2.0](LICENSE)
