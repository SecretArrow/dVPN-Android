# Testing Strategy

> How the dVPN-Android client verifies correctness at every layer, and what
> is intentionally covered by unit tests versus deferred to device runs.

## Layered test pyramid

| Layer | Scope | Runner | Where |
| --- | --- | --- | --- |
| Pure JVM | Base58, Ed25519 (RFC 8032 vectors), PDA derivation, Borsh codec, transaction serialization, BIP39/SLIP-10, formats, backoff ladders | `testDebugUnitTest` / `test` | `core/*/src/test`, `app/src/test` |
| Android JVM (Robolectric) | DataStore settings, battery/notification permission helpers, session models | Robolectric | `app/src/test` |
| Android instrumentation | Compose UI flows (connect wizard, wallet creation) | connectedDebugAndroidTest | `app/src/androidTest` |
| Network golden | Node account decode against real devnet fixture | JVM | `core/sentinel/src/test/resources/node_account_golden.json` |
| CI gate | All unit tests + `assembleDebug`/`assembleRelease` + repo validator | GitHub Actions | `.github/workflows/ci.yml` |

## What is unit-tested (and why)

- **Cryptography** — RFC 8032 Ed25519 test vectors and BIP39 checksum vectors
  are executed against the local implementations so a regression in the
  signing path cannot ship silently. PDA derivation is checked against the
  known Sentinel config PDA observed live on devnet.
- **Protocol codecs** — Borsh discriminants, `u64`/`Vec<u8>` layout and the
  Anchor-style account discriminator are validated with a golden fixture
  captured from a real `getAccountInfo` response (`node_account_golden.json`).
- **State machines** — the session orchestrator's reconnect backoff ladder
  and `SessionEvent` → UI step mapping are pure logic and fully covered.
- **Android helpers** — Robolectric covers `AppSettingsStore` round-trips
  and the permission/battery helpers' pre-33/33+ branching.

## What is deferred to device/CI runs

- **Real tunnel bring-up** (`GoBackend` + `VpnService`): requires the
  Android framework VPN consent flow and a reachable Sentinel node, so it is
  exercised on-device against devnet nodes rather than in unit tests.
- **Compose screens**: verified via `assembleDebug` compilation plus manual
  on-device walkthroughs of the state matrix documented in
  `docs/agents/09-ui-notes.md`; Compose UI test scaffolding is in
  `app/src/androidTest` for future expansion.
- **End-to-end payment flows** (open channel → session → voucher → close):
  requires funded devnet wallets; the on-chain instruction builders are
  unit-tested, the full loop is a documented manual devnet procedure.

## Conventions

- Every module runs its tests in CI (`./gradlew test`) before APK assembly;
  a failing test fails the build.
- Golden fixtures record **real** network responses, never hand-crafted
  bytes, so codec regressions against live chain data are caught.
- No test relies on network access: RPC interactions go through MockWebServer
  (`core/solana`, `core/sentinel`), and node APIs through fake signers.
