# 07 — Security Audit: `:core:wallet` and key material handling

Scope: the `:core:wallet` module (BIP39 mnemonics, SLIP-10 ed25519
derivation, encrypted storage, biometric gate, cross-network transaction
guard) and its interactions with `:core:solana` signing and the future
`:core:sentinel` submission path.

## 1. Threat model

| # | Threat | Attack path | Mitigations |
|---|--------|-------------|-------------|
| T1 | Device compromise (malware reads app-private storage) | Rooted device or adb backup extraction | Mnemonic and session seed stored only in EncryptedSharedPreferences (AES-256-GCM values, AES-256-SIV keys) whose master key lives in the Android Keystore; StrongBox requested on API 28+; no plaintext fallback is ever written |
| T2 | MITM on node API / RPC traffic | Attacker on-path modifies node responses or spoofs a node endpoint | On-chain node metadata is self-signed by the node's key (signature verified before display); RPC over TLS with sha256 certificate pinning at the app layer; escrow amounts capped by protocol terms, never by a field an attacker controls alone |
| T3 | Key extraction from process memory | Heap dump / ptrace on a compromised device | Private key material exists in memory only between `unlock()` and `lock()`; BIP39 seed and intermediate buffers are zeroized immediately after derivation; mnemonic kept as `CharArray` so it does not get interned into a string pool copy; lock() zeroes both arrays |
| T4 | Replay of session auth signatures | Captured handshake reused to start/stop sessions | Node handshake includes nonce + timestamp in the signed bytes (protocol layer); signatures are per-session and rejected by nodes after expiry |
| T5 | Phishing node (fake moniker/endpoint) | User connects to attacker-controlled node impersonating a real one | UI displays node identity derived from the on-chain account address (attacker cannot forge without the node's key); metadata signature verification before the profile is accepted; user-visible moniker/price/location come from chain data, not the HTTP response alone |
| T6 | Cross-network transaction (devnet wallet signs a mainnet program tx) | Environment switch bug or crafted payload after env flip | `NetworkGuard.assertTransactionAllowed` allowlists program ids per environment (env program, System, Token-2022, ATA); `TransactionSubmitter` in `:core:sentinel` funnels every submission through it before signing |
| T7 | Screen recording / shoulder-surfing of mnemonic reveal | Malicious accessibility service or screenshot | Reveal is gated by a fresh BiometricPrompt; the UI suppresses screenshots on the reveal screen (FLAG_SECURE, app layer); the created mnemonic is shown exactly once via `consumeLastCreatedMnemonic()` |
| T8 | Brute-force of the stored ciphertext | Offline attack on extracted prefs file | Master key is Keystore-bound (hardware-backed where available); without the TEE the AES-256-GCM ciphertext is not brute-forceable; no in-app PIN gate is attempted (documented: `unlock()` itself always succeeds if a wallet exists — the gate is biometric/credential at the UI layer, see WalletManager KDoc) |

## 2. Key material data flow

```
                       +--------------------------+
                       | SecureRandom 256-bit     |
                       | entropy (create)         |
                       +------------+-------------+
                                    |
                                    v
   User mnemonic (12/24 words) <-- BIP39 (checksum = sha256 first bits)
        |                           |
        | (typed on import)         |
        v                           v
   [UI: biometric gate]     PBKDF2-HMAC-SHA512
        |                   2048 iters, salt "mnemonic"+passphrase
        v                           |
   EncryptedSharedPreferences      v
   "mnemonic_b64"  <-------  64-byte BIP39 seed (zeroized after use)
   "pubkey"                   |
   "session_seed_b64"         | SLIP-10 ed25519 (hardened only)
        |                    |  HMAC-SHA512("ed25519 seed", seed)
        |                    |  chain m/44'/501'/0'/0'
        |                    v
        |              32-byte private key  ---NOT PERSISTED---
        |                    |
        |                    v
   unlock() loads -----> in-memory privBytes (UNLOCKED state only)
   mnemonic + derives          |
        |                     v
        |              txSigner(): TxSigner
        |                     |
        v                     v
   revealMnemonic()      Ed25519.sign(message) -> 64-byte signature
   (biometric-gated,          |
    one-shot display)         v
                        Transaction submit (NetworkGuard-checked)

   lock(): zeroize mnemonicChars + privBytes -> LOCKED
   wipe():  remove all three prefs keys + lock()
```

## 3. Permission justification

| Permission | Why needed | Where used |
|------------|-----------|------------|
| INTERNET | Node API calls, Solana RPC/WS | `:core:sentinel` / app |
| POST_NOTIFICATIONS | Android 13+ requires it for the VPN foreground-service notification | `:core:vpn` |
| FOREGROUND_SERVICE (+ FOREGROUND_SERVICE_SPECIAL_USE / SYSTEM_EXEMPTED as applicable) | Keeps the VPN tunnel alive while not foregrounded | `:core:vpn` |
| (nothing else) | The wallet module declares no permissions of its own; biometric prompts and Keystore need none | — |

## 4. Dependency risk

| Dependency | Version | Risk assessment |
|------------|---------|-----------------|
| androidx.security:security-crypto | 1.1.0-alpha06 | Alpha designation, but it is the standard Google Jetpack security library, widely deployed and reviewed; AES-GCM implementation delegates to the platform Keystore. Accepted. |
| BouncyCastle bcprov-jdk18on | 1.78.1 | Used by `:core:solana` for ed25519 only (pure JVM code paths, no JCE provider registration, no parsing of untrusted ASN.1); attack surface minimal. |
| androidx.biometric | 1.1.0 | Thin androidx wrapper over the platform BiometricPrompt; no crypto decisions made inside it. |
| kotlinx-serialization / coroutines | stable | Used for RPC DTOs and async flow only; no key handling. |

## 5. Findings

| # | Finding | Severity | Mitigation / decision | Status |
|---|---------|----------|----------------------|--------|
| F1 | Mnemonic at rest in plaintext prefs would be game over | Critical | EncryptedSharedPreferences with AES-256-GCM + Keystore master key, StrongBox when available; no plaintext fallback path exists | Implemented |
| F2 | `unlock()` has no built-in secret check (any caller can unlock) | High | Documented contract: UI MUST gate with BiometricGate before calling unlock(); EncryptedSharedPreferences itself requires the OS keystore, and Keystore keys can be invalidated on biometric enrolment change (app-layer option) | Documented / gated in UI |
| F3 | Sensitive values could leak through logs | High | No-logging rule: WalletManager, Bip39, Ed25519HdKey never log mnemonics/seeds/keys/signatures; Timber is not imported by these classes | Implemented |
| F4 | Cross-network program injection after env switch | High | NetworkGuard allowlist asserted before signing; all submissions funnel through one TransactionSubmitter | Implemented |
| F5 | Mnemonic string copies linger in JVM heap | Medium | Mnemonic held as CharArray and zeroized on lock; seed zeroized right after SLIP-10 derivation; one-shot `consumeLastCreatedMnemonic` minimizes exposure window | Implemented |
| F6 | Screen capture of the reveal screen | Medium | Biometric gate before reveal + FLAG_SECURE on the reveal screen (app layer); reveal returns null unless UNLOCKED | Implemented (UI half in app) |
| F7 | BIP39 wordlist tampering (asset swap) | Medium | Wordlist validated at load (2048 entries, checksums of every mnemonic verified on import, so a corrupted list cannot silently produce an accepted-but-wrong wallet); consider signing the asset in a future release | Implemented / accepted residual |
| F8 | Cold boot / DMA attacks against RAM | Low-Medium | Accepted risk: no practical mitigation on commodity Android; private key is short-lived (unlock->lock) which shrinks the window | Accepted |
| F9 | Rooted devices (keymaster compromised) | Low-Medium | Accepted risk: no app-level defense is effective; users on rooted devices assume the risk; StrongBox reduces exposure where the hardware exists | Accepted |
| F10 | security-crypto alpha status | Low | Pinned to 1.1.0-alpha06 (latest at time of writing); watch for stable release; API surface used (EncryptedSharedPreferences, MasterKey) is stable across the alpha line | Accepted / monitored |
| F11 | Brute-force of biometric gate | Low | Platform BiometricPrompt enforces its own lockout and throttling; DEVICE_CREDENTIAL fallback uses the OS's rate limiting | Implemented |
| F12 | Session seed reuse across installs | Low | 32-byte SecureRandom seed generated once per install, stored encrypted; wipe() clears it; it never leaves the device and is separate from the wallet key | Implemented |

## 6. Testing strategy (crypto core)

Golden vectors pin the cryptographic core to externally published values, so
any regression in BIP39 or SLIP-10 breaks CI loudly:

- **BIP39**: official zero-entropy mnemonics (12 and 24 word),
  `abandon…about` PBKDF2 seed hex, TREZOR-passphrase divergence, checksum
  rejection (`about` -> `zoo`), word-count rejection, unknown-word rejection,
  whitespace normalization, and `generate` round-trip validation.
- **SLIP-10**: official ed25519 vector 1 (seed `000102…0f`) at master,
  `m/0'`, `m/0'/1'`, and the deep chain `m/0'/1'/2'/2'/1000000000'`;
  non-hardened and malformed path rejection; seed/path determinism and
  separation.
- **Solana path**: end-to-end `mnemonic -> seed -> m/44'/501'/0'/0'` with an
  independently computed base58 public key golden, plus sign/verify round
  trip through `:core:solana` `Ed25519`.
- **NetworkGuard**: allowlist contents per environment, cross-environment
  difference, exception fields and message, first-offender reporting.

## 7. Limitations

- No hardware wallet / Ledger support in this milestone; the mnemonic is the
  only backup.
- Multi-wallet support is out of scope: one active wallet per install
  (`ActiveWallet` exposes its public key; account index derivation exists in
  `Ed25519HdKey` but the manager always uses `m/44'/501'/0'/0'`).
- BIP39 passphrases (25th word) are supported by
  `Bip39.mnemonicToSeed` but not exposed in the wallet UI flows yet.
- `unlock()` trusting the caller is a deliberate contract, not an oversight;
  the enforcement point is the biometric gate in the UI and the Keystore-
  backed encryption at rest.
- Robolectric-based tests for WalletManager storage flows are not included in
  this pass (pure-JVM golden-vector tests cover the crypto core); an
  instrumented test pass should cover EncryptedSharedPreferences behavior on
  real devices, including StrongBox availability fallback.
