package network.sentinel.dvpn.core.wallet.hd

import com.google.common.truth.Truth.assertThat
import network.sentinel.dvpn.core.solana.crypto.Ed25519
import network.sentinel.dvpn.core.wallet.bip39.Bip39
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * End-to-end derivation tests for the standard Solana path
 * `m/44'/501'/0'/0'`: BIP39 mnemonic -> seed -> SLIP-10 ed25519 keypair.
 *
 * Golden values were computed independently (PBKDF2 + HMAC-SHA512 chain +
 * ed25519 pubkey, base58-encoded) and cross-checked against the wallet
 * ecosystem's convention for this classic test mnemonic.
 */
class SolanaPathTest {

    private val wordlist: List<String> =
        File("src/main/assets/bip39_english.txt")
            .readLines()
            .filter { it.isNotBlank() }

    private val mnemonic =
        "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"

    /** PBKDF2-HMAC-SHA512(mnemonic, "mnemonic", 2048) — 64 bytes. */
    private val goldenSeedHex =
        "5eb00bbddcf069084889a8ab9155568165f5c453ccb85e70811aaed6f6da5fc1" +
            "9a5ac40b389cd370d086206dec8aa6c43daea6690f20ad3d8d48b2d2ce9e38e4"

    /** Base58 public key at m/44'/501'/0'/0' for the golden mnemonic. */
    private val goldenPubkeyBase58 = "HAgk14JpMQLgt6rVgv7cBQFJWFto5Dqxi472uT3DKpqk"

    /** Base58 public key at m/44'/501'/0'/1' (account index 1). */
    private val goldenPubkey1Base58 = "GKreMsHvt8A79VApjboYDq3J4ZCXSJRYYQk9BscMbi1H"

    @Test
    fun `golden mnemonic to seed`() {
        val seed = Bip39.mnemonicToSeed(mnemonic)
        assertEquals(goldenSeedHex, seed.toHex())
    }

    @Test
    fun `golden solana path pubkey m44-501-0-0`() {
        val seed = Bip39.mnemonicToSeed(mnemonic)
        val (_, pub) = Ed25519HdKey.deriveSolanaKeypair(seed)
        assertEquals(goldenPubkeyBase58, pub.toString())
    }

    @Test
    fun `golden solana path pubkey account index 1`() {
        val seed = Bip39.mnemonicToSeed(mnemonic)
        val (_, pub) = Ed25519HdKey.deriveSolanaKeypair(seed, "m/44'/501'/0'/1'")
        assertEquals(goldenPubkey1Base58, pub.toString())
    }

    @Test
    fun `derived pubkey matches ed25519 derivation from private key`() {
        val seed = Bip39.mnemonicToSeed(mnemonic)
        val (priv, pub) = Ed25519HdKey.deriveSolanaKeypair(seed)
        assertThat(priv).hasLength(32)
        assertEquals(
            Ed25519.derivePublicKey(priv).toHex(),
            pub.bytes.toHex()
        )
    }

    @Test
    fun `sign and verify with derived keypair`() {
        val seed = Bip39.mnemonicToSeed(mnemonic)
        val (priv, pub) = Ed25519HdKey.deriveSolanaKeypair(seed)
        val message = "sentinel dvpn session handshake".toByteArray()
        val signature = Ed25519.sign(priv, message)
        assertThat(signature).hasLength(64)
        assertThat(Ed25519.verify(pub.bytes, message, signature)).isTrue()
        assertThat(
            Ed25519.verify(pub.bytes, "tampered".toByteArray(), signature)
        ).isFalse()
    }

    @Test
    fun `keypair derivation is deterministic`() {
        val seed = Bip39.mnemonicToSeed(mnemonic)
        val (priv1, pub1) = Ed25519HdKey.deriveSolanaKeypair(seed)
        val (priv2, pub2) = Ed25519HdKey.deriveSolanaKeypair(seed)
        assertEquals(priv1.toHex(), priv2.toHex())
        assertEquals(pub1, pub2)
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
