package network.sentinel.dvpn.core.solana

import com.google.common.truth.Truth.assertThat
import network.sentinel.dvpn.core.solana.crypto.Ed25519
import org.junit.Test

/** RFC 8032 test vectors 1-3 for the Ed25519 wrapper. */
class Ed25519Test {

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
        }

    private data class Vector(
        val name: String,
        val seed: ByteArray,
        val publicKey: ByteArray,
        val message: ByteArray,
        val signature: ByteArray,
    )

    private fun vectors(): List<Vector> = listOf(
        Vector(
            name = "rfc8032-1",
            seed = hexToBytes(
                "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"
            ),
            publicKey = hexToBytes(
                "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"
            ),
            message = ByteArray(0),
            signature = hexToBytes(
                "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
                    "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b"
            ),
        ),
        Vector(
            name = "rfc8032-2",
            seed = hexToBytes(
                "4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb"
            ),
            publicKey = hexToBytes(
                "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c"
            ),
            message = byteArrayOf(0x72),
            signature = hexToBytes(
                "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da" +
                    "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00"
            ),
        ),
        Vector(
            name = "rfc8032-3",
            seed = hexToBytes(
                "c5aa8df43f9f837bedb7442f31dcb7b166d38535076f094b85ce3a2e0b4458f7"
            ),
            publicKey = hexToBytes(
                "fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025"
            ),
            message = byteArrayOf(0xaf.toByte(), 0x82.toByte()),
            signature = hexToBytes(
                "6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac" +
                    "18ff9b538d16f290ae67f760984dc6594a7c15e9716ed28dc027beceea1ec40a"
            ),
        ),
    )

    @Test
    fun `derivePublicKey matches rfc8032 vectors`() {
        vectors().forEach { v ->
            assertThat(Ed25519.derivePublicKey(v.seed)).isEqualTo(v.publicKey)
        }
    }

    @Test
    fun `sign matches rfc8032 vectors`() {
        vectors().forEach { v ->
            assertThat(Ed25519.sign(v.seed, v.message)).isEqualTo(v.signature)
        }
    }

    @Test
    fun `verify accepts rfc8032 signatures`() {
        vectors().forEach { v ->
            assertThat(Ed25519.verify(v.publicKey, v.message, v.signature)).isTrue()
        }
    }

    @Test
    fun `verify rejects flipped-bit signature`() {
        vectors().forEach { v ->
            val corrupted = v.signature.copyOf()
            corrupted[10] = (corrupted[10].toInt() xor 0x01).toByte()
            assertThat(Ed25519.verify(v.publicKey, v.message, corrupted)).isFalse()
        }
    }

    @Test
    fun `sign rejects wrong seed size`() {
        val thrown = try {
            Ed25519.sign(ByteArray(31), ByteArray(0))
            false
        } catch (e: IllegalArgumentException) {
            true
        }
        assertThat(thrown).isTrue()
    }
}
