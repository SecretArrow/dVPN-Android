package network.sentinel.dvpn.core.wallet

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import network.sentinel.dvpn.core.solana.crypto.Ed25519
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.solana.transaction.TxSigner
import network.sentinel.dvpn.core.wallet.bip39.Bip39
import network.sentinel.dvpn.core.wallet.hd.Ed25519HdKey
import java.security.SecureRandom
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lock state of the in-memory wallet secrets.
 */
enum class WalletLockState {
    /** No secrets are held in memory; signing and reveal are unavailable. */
    LOCKED,

    /** Mnemonic-derived private key is held in memory and usable for signing. */
    UNLOCKED
}

/**
 * Owns the device-local wallet lifecycle: creation, import, unlock/lock,
 * transaction signing and wipe.
 *
 * ## Storage
 * Secrets at rest live in [EncryptedSharedPreferences] (AES-256-GCM keys,
 * StrongBox-backed when available on API 28+). Only the mnemonic and the
 * ephemeral session seed are stored; the private key is derived on unlock
 * and never persisted.
 *
 * ## Unlock semantics
 * [unlock] always succeeds when a wallet exists — there is no secret to
 * check against inside this class, because the ciphertext is already
 * OS-encrypted. The practical gate is the UI flow: the caller must verify
 * the user with [network.sentinel.dvpn.core.wallet.security.BiometricGate]
 * (or device credential) BEFORE invoking [unlock]. A failed-attempt counter
 * is deliberately NOT implemented here; brute force is prevented by the
 * Android keystore (hardware-backed key unwrapping) and the biometric
 * prompt enforces its own throttling.
 *
 * ## Logging
 * This class never logs mnemonic material, seeds, private keys or
 * signatures — see docs/agents/07-security-audit.md (no-logging rule).
 */
@Singleton
class WalletManager @Inject constructor(
    @ApplicationContext private val context: Context
) {

    private val prefs: SharedPreferences by lazy { createPrefs() }

    // Surface an existing wallet's identity (not its secrets) at
    // construction so the UI can render the Locked state with the address
    // immediately after an app restart, instead of briefly (or permanently,
    // pre-Locked-state) showing "no wallet". Property initialization order
    // matters: `prefs` is declared first, so the lazy is safe to touch here.
    private val _activeWallet = MutableStateFlow(
        runCatching {
            prefs.getString(KEY_PUBKEY, null)
                ?.takeIf { prefs.contains(KEY_MNEMONIC) }
                ?.let { ActiveWallet(publicKey = Pubkey.fromString(it)) }
        }.getOrNull(),
    )
    val activeWallet: StateFlow<ActiveWallet?> = _activeWallet.asStateFlow()

    private val _lockState = MutableStateFlow(WalletLockState.LOCKED)
    val lockState: StateFlow<WalletLockState> = _lockState.asStateFlow()

    /** In-memory secrets, non-null only while UNLOCKED. */
    private var mnemonicChars: CharArray? = null
    private var privBytes: ByteArray? = null

    /**
     * Last created mnemonic, kept only until first successful read by the
     * UI's "write down your words" screen; never persisted.
     */
    @Volatile
    private var lastCreatedMnemonic: String? = null

    /**
     * True when a wallet exists on this device (encrypted mnemonic stored).
     * Does not decrypt anything.
     */
    fun hasWallet(): Boolean = prefs.contains(KEY_MNEMONIC)

    /**
     * Generates a fresh 24-word mnemonic (256-bit entropy), stores it
     * encrypted together with the derived public key, and unlocks the wallet.
     *
     * @return the new [ActiveWallet], or failure if storage failed.
     */
    suspend fun createWallet(): Result<ActiveWallet> = runCatching {
        val wordlist = Bip39.loadWordlist(context)
        val mnemonic = Bip39.generate(wordlist, words = 24)
        val seed = Bip39.mnemonicToSeed(mnemonic)
        val (priv, pub) = Ed25519HdKey.deriveSolanaKeypair(seed)
        seed.fill(0)
        storeWallet(mnemonic, pub)
        setUnlockedMemorySecrets(mnemonic, priv, pub)
        lastCreatedMnemonic = mnemonic
        ActiveWallet(publicKey = pub)
    }

    /**
     * Imports an existing mnemonic ([words] in order), validates it,
     * derives the Solana keypair and stores it encrypted. Unlocks on success.
     */
    suspend fun importMnemonic(words: List<String>): Result<ActiveWallet> = runCatching {
        val wordlist = Bip39.loadWordlist(context)
        val mnemonic = words.joinToString(" ")
        Bip39.validate(mnemonic, wordlist).getOrThrow()
        val seed = Bip39.mnemonicToSeed(mnemonic)
        val (priv, pub) = Ed25519HdKey.deriveSolanaKeypair(seed)
        seed.fill(0)
        storeWallet(mnemonic, pub)
        setUnlockedMemorySecrets(mnemonic, priv, pub)
        lastCreatedMnemonic = null
        ActiveWallet(publicKey = pub)
    }

    /**
     * Loads the stored mnemonic into memory and derives the private key.
     *
     * Always succeeds when a wallet exists (see class KDoc on unlock
     * semantics). Callers must gate this with a biometric / device-credential
     * prompt first.
     */
    suspend fun unlock(): Result<Unit> = runCatching {
        val stored = prefs.getString(KEY_MNEMONIC, null)
            ?: error("no wallet stored on this device")
        val mnemonic = String(Base64.getDecoder().decode(stored), Charsets.UTF_8)
        val seed = Bip39.mnemonicToSeed(mnemonic)
        val (priv, pub) = Ed25519HdKey.deriveSolanaKeypair(seed)
        seed.fill(0)
        setUnlockedMemorySecrets(mnemonic, priv, pub)
    }

    /**
     * Swaps in the given in-memory secrets and flips the state to UNLOCKED.
     * Any previously held secrets are zeroized first.
     */
    private fun setUnlockedMemorySecrets(mnemonic: String, priv: ByteArray, pub: Pubkey) {
        lockInMemoryOnly()
        mnemonicChars = mnemonic.toCharArray()
        privBytes = priv
        _activeWallet.value = ActiveWallet(publicKey = pub)
        _lockState.value = WalletLockState.UNLOCKED
    }

    /** Zeroizes in-memory secrets without touching flows (used by lock()). */
    private fun lockInMemoryOnly() {
        mnemonicChars?.fill('\u0000')
        privBytes?.fill(0)
        mnemonicChars = null
        privBytes = null
    }

    /**
     * Clears all in-memory secrets (mnemonic characters and private key
     * bytes are zeroized) and sets the state to LOCKED.
     */
    fun lock() {
        mnemonicChars?.fill('\u0000')
        privBytes?.fill(0)
        mnemonicChars = null
        privBytes = null
        lastCreatedMnemonic = null
        _lockState.value = WalletLockState.LOCKED
    }

    /**
     * Returns a [TxSigner] backed by the in-memory private key, or null
     * while locked (or after wipe).
     */
    fun txSigner(): TxSigner? {
        val priv = privBytes ?: return null
        val pub = _activeWallet.value?.publicKey ?: return null
        return object : TxSigner {
            override val publicKey: Pubkey = pub
            override fun sign(message: ByteArray): ByteArray = Ed25519.sign(priv, message)
        }
    }

    /**
     * Returns the mnemonic of the active wallet, or null unless UNLOCKED.
     *
     * SECURITY: The UI MUST gate this behind a fresh biometric prompt
     * ([network.sentinel.dvpn.core.wallet.security.BiometricGate]) before
     * displaying. The returned string should be displayed briefly and never
     * logged, screenshotted or shared.
     */
    fun revealMnemonic(): String? {
        if (_lockState.value != WalletLockState.UNLOCKED) return null
        val chars = mnemonicChars ?: return null
        return String(chars)
    }

    /**
     * Returns the last created (not imported) mnemonic exactly once, for the
     * "write down your words" screen. Null after first read, after lock or
     * after import — the mnemonic is then available only via [revealMnemonic]
     * with a biometric gate.
     */
    fun consumeLastCreatedMnemonic(): String? {
        if (_lockState.value != WalletLockState.UNLOCKED) return null
        val value = lastCreatedMnemonic
        lastCreatedMnemonic = null
        return value
    }

    /**
     * Returns the persistent ephemeral session keypair material: a 32-byte
     * seed generated with [SecureRandom] exactly once per install and stored
     * encrypted. The app layer wraps the returned seed into an
     * ed25519 keypair; this class keeps no dependency on the sentinel module.
     *
     * @return (seed 32 bytes, public key).
     */
    fun ensureSessionKeys(): Result<Pair<ByteArray, Pubkey>> = runCatching {
        val stored = prefs.getString(KEY_SESSION_SEED, null)
        val seed: ByteArray
        if (stored != null) {
            seed = Base64.getDecoder().decode(stored)
        } else {
            seed = ByteArray(SESSION_SEED_BYTES).also { SecureRandom().nextBytes(it) }
            prefs.edit().putString(KEY_SESSION_SEED, Base64.getEncoder().encodeToString(seed)).commit()
        }
        require(seed.size == SESSION_SEED_BYTES) { "stored session seed has wrong length" }
        val pub = Ed25519.derivePublicKey(seed)
        Pair(seed, Pubkey.fromBytes(pub))
    }

    /**
     * Wipes all wallet data: encrypted preferences keys are removed and all
     * in-memory secrets are zeroized. Irreversible — the mnemonic is the only
     * way to restore the wallet.
     */
    fun wipe(): Result<Unit> = runCatching {
        prefs.edit()
            .remove(KEY_MNEMONIC)
            .remove(KEY_PUBKEY)
            .remove(KEY_SESSION_SEED)
            .commit()
        lock()
        _activeWallet.value = null
    }

    /**
     * Persists the wallet: stores the encrypted mnemonic and public key.
     * The private key itself is never persisted.
     */
    private fun storeWallet(mnemonic: String, pub: Pubkey) {
        val mnemonicB64 = Base64.getEncoder().encodeToString(mnemonic.toByteArray(Charsets.UTF_8))
        val ok = prefs.edit()
            .putString(KEY_MNEMONIC, mnemonicB64)
            .putString(KEY_PUBKEY, pub.toBase58())
            .commit()
        if (!ok) error("failed to persist wallet")
    }

    private fun createPrefs(): SharedPreferences = try {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .setRequestStrongBoxBacked(Build.VERSION.SDK_INT >= 28)
            .build()
        EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (e: Exception) {
        // StrongBox unavailable on this device — retry without it. If this
        // also fails the failure propagates: we never store plaintext.
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private companion object {
        const val PREFS_NAME = "dvpn_wallet_prefs"
        const val KEY_MNEMONIC = "mnemonic_b64"
        const val KEY_PUBKEY = "pubkey"
        const val KEY_SESSION_SEED = "session_seed_b64"
        const val SESSION_SEED_BYTES = 32
    }
}
