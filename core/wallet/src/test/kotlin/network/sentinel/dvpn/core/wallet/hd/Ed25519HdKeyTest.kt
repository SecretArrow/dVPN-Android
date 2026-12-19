package network.sentinel.dvpn.core.wallet.hd

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SLIP-10 ed25519 derivation tests using the official SLIP-10 test vectors
 * (https://github.com/satoshilabs/slips/blob/master/slip-0010.md) and
 * additional computed determinism checks.
 */
class Ed25519HdKeyTest {

    /** SLIP-10 ed25519 test vector 1 seed. */
    private val seed1 = hex("000102030405060708090a0b0c0d0e0f")

    // ---- Official SLIP-10 ed25519 vector 1 (seed 000102...0f) ----

    @Test
    fun `slip10 vector1 master key`() {
        val (key, chainCode) = Ed25519HdKey.masterKeyFromSeed(seed1)
        assertEquals(
            "2b4be7f19ee27bbf30c667b642d5f4aa69fd169872f8fc3059c08ebae2eb19e7",
            key.toHex()
        )
        assertEquals(
            "90046a93de5380a72b5e45010748567d5ea02bbf6522f979e05c0d8d8ca9fffb",
            chainCode.toHex()
        )
    }

    @Test
    fun `slip10 vector1 m-0h child`() {
        val master = Ed25519HdKey.masterKeyFromSeed(seed1)
        // m/0' is one hardened step from the master key.
        val childKey = Ed25519HdKey.derivePath(seed1, "m/0'")
        assertEquals(
            "68e0fe46dfb67e368c75379acec591dad19df3cde26e63b93a8e704f1dade7a3",
            childKey.toHex()
        )
        // The master pair must be distinct from the child (sanity).
        assertThat(childKey.toHex()).isNotEqualTo(master.first.toHex())
    }

    @Test
    fun `slip10 vector1 deep path m-0h-1h-2h-2h-1000000000h`() {
        val key = Ed25519HdKey.derivePath(seed1, "m/0'/1'/2'/2'/1000000000'")
        assertEquals(
            "8f94d394a8e8fd6b1bc2f3f49f5c47e385281d5c17e65324b0f62483e37e8793",
            key.toHex()
        )
    }

    @Test
    fun `slip10 vector1 intermediate m-0h-1h`() {
        val key = Ed25519HdKey.derivePath(seed1, "m/0'/1'")
        assertEquals(
            "b1d0bad404bf35da785a64ca1ac54b2617211d2777696fbffaf208f746ae84f2",
            key.toHex()
        )
    }

    // ---- Path parsing ----

    @Test
    fun `non-hardened step is rejected`() {
        val thrown = try {
            Ed25519HdKey.derivePath(seed1, "m/44/501/0/0")
            null
        } catch (e: IllegalArgumentException) {
            e
        }
        assertThat(thrown).isNotNull()
    }

    @Test
    fun `malformed paths are rejected`() {
        for (path in listOf("", "44'/501'", "m//501'", "m/abc'", "m/44'/501'/0'/4294967296'")) {
            val thrown = try {
                Ed25519HdKey.derivePath(seed1, path)
                null
            } catch (e: IllegalArgumentException) {
                e
            }
            assertTrue("path '$path' must be rejected", thrown != null)
        }
    }

    // ---- Determinism / separation ----

    @Test
    fun `same seed same path same key`() {
        val a = Ed25519HdKey.derivePath(seed1, Ed25519HdKey.SOLANA_PATH)
        val b = Ed25519HdKey.derivePath(seed1, Ed25519HdKey.SOLANA_PATH)
        assertEquals(a.toHex(), b.toHex())
    }

    @Test
    fun `different seeds produce different keys`() {
        val a = Ed25519HdKey.derivePath(seed1, Ed25519HdKey.SOLANA_PATH)
        val b = Ed25519HdKey.derivePath(hex("60c39a5e7c6430e2f8a4f0f9ee0bced0b7641c9e70f7cc2e90e8e2bd42f6a4dc"), Ed25519HdKey.SOLANA_PATH)
        assertThat(a.toHex()).isNotEqualTo(b.toHex())
    }

    @Test
    fun `different paths produce different keys`() {
        val a = Ed25519HdKey.derivePath(seed1, "m/44'/501'/0'/0'")
        val b = Ed25519HdKey.derivePath(seed1, "m/44'/501'/0'/1'")
        assertThat(a.toHex()).isNotEqualTo(b.toHex())
    }

    private fun hex(s: String): ByteArray =
        ByteArray(s.length / 2) { i -> ((Character.digit(s[i * 2], 16) shl 4) + Character.digit(s[i * 2 + 1], 16)).toByte() }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
