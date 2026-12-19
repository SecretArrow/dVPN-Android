package network.sentinel.dvpn.core.wallet.bip39

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * BIP39 unit tests. The wordlist is loaded directly from the filesystem
 * (tests run on the JVM with the module directory as working directory), so
 * no Robolectric is needed for these cases.
 */
class Bip39Test {

    private val wordlist: List<String> =
        File("src/main/assets/bip39_english.txt")
            .readLines()
            .filter { it.isNotBlank() }

    /** Official BIP39 test vector: zero 128-bit entropy. */
    private val goldenMnemonic12 =
        "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"

    /** Official BIP39 test vector: zero 256-bit entropy (23x abandon + art). */
    private val goldenMnemonic24: String =
        (List(23) { "abandon" } + listOf("art")).joinToString(" ")

    /** Golden BIP39 seed (PBKDF2-HMAC-SHA512, 2048 iters, empty passphrase). */
    private val goldenSeedHex =
        "5eb00bbddcf069084889a8ab9155568165f5c453ccb85e70811aaed6f6da5fc1" +
            "9a5ac40b389cd370d086206dec8aa6c43daea6690f20ad3d8d48b2d2ce9e38e4"

    @Test
    fun `wordlist has 2048 sorted unique words`() {
        assertThat(wordlist).hasSize(2048)
        assertThat(wordlist.toSet()).hasSize(2048)
        assertEquals(wordlist, wordlist.sorted())
    }

    @Test
    fun `golden vector mnemonic to seed`() {
        val seed = Bip39.mnemonicToSeed(goldenMnemonic12)
        assertThat(seed).hasLength(64)
        assertEquals(goldenSeedHex, seed.toHex())
    }

    @Test
    fun `passphrase changes the seed (TREZOR vector prefix)`() {
        val plain = Bip39.mnemonicToSeed(goldenMnemonic12)
        val trezor = Bip39.mnemonicToSeed(goldenMnemonic12, "TREZOR")
        assertThat(trezor).hasLength(64)
        assertThat(trezor.toHex()).isNotEqualTo(plain.toHex())
    }

    @Test
    fun `validate accepts golden 12-word mnemonic`() {
        val result = Bip39.validate(goldenMnemonic12, wordlist)
        assertTrue("golden 12-word mnemonic must validate: ${result.exceptionOrNull()}", result.isSuccess)
    }

    @Test
    fun `validate accepts golden 24-word mnemonic`() {
        val result = Bip39.validate(goldenMnemonic24, wordlist)
        assertTrue("golden 24-word mnemonic must validate: ${result.exceptionOrNull()}", result.isSuccess)
    }

    @Test
    fun `validate rejects corrupted checksum`() {
        val corrupted = goldenMnemonic12.split(" ").dropLast(1).joinToString(" ") + " zoo"
        val result = Bip39.validate(corrupted, wordlist)
        assertTrue(result.isFailure)
        assertThat(result.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `validate rejects unknown word`() {
        val badWord = goldenMnemonic12.replaceFirst("abandon", "notaword")
        val result = Bip39.validate(badWord, wordlist)
        assertTrue(result.isFailure)
    }

    @Test
    fun `validate rejects wrong word count`() {
        val eleven = goldenMnemonic12.split(" ").drop(1).joinToString(" ")
        assertTrue(Bip39.validate(eleven, wordlist).isFailure)
        assertTrue(Bip39.validate("$goldenMnemonic12 abandon", wordlist).isFailure)
    }

    @Test
    fun `generate produces 24 valid words`() {
        val mnemonic = Bip39.generate(wordlist, words = 24)
        val words = mnemonic.split(" ")
        assertThat(words).hasSize(24)
        assertTrue(
            "generated mnemonic must validate: $mnemonic",
            Bip39.validate(mnemonic, wordlist).isSuccess
        )
    }

    @Test
    fun `generate 12 words works and validates`() {
        val mnemonic = Bip39.generate(wordlist, words = 12)
        assertThat(mnemonic.split(" ")).hasSize(12)
        assertTrue(Bip39.validate(mnemonic, wordlist).isSuccess)
    }

    @Test
    fun `generate rejects unsupported word counts`() {
        val thrown = try {
            Bip39.generate(wordlist, words = 13)
            null
        } catch (e: IllegalArgumentException) {
            e
        }
        assertThat(thrown).isNotNull()
    }

    @Test
    fun `entropy to mnemonic round trip via validate`() {
        val entropy = ByteArray(32) { (it * 7).toByte() }
        val mnemonic = Bip39.entropyToMnemonic(entropy, wordlist)
        assertThat(mnemonic.split(" ")).hasSize(24)
        assertTrue(Bip39.validate(mnemonic, wordlist).isSuccess)
    }

    @Test
    fun `entropyToMnemonic golden zero entropy 24 words`() {
        val mnemonic = Bip39.entropyToMnemonic(ByteArray(32), wordlist)
        assertEquals(goldenMnemonic24, mnemonic)
    }

    @Test
    fun `entropyToMnemonic rejects bad entropy sizes`() {
        val thrown = try {
            Bip39.entropyToMnemonic(ByteArray(15), wordlist)
            null
        } catch (e: IllegalArgumentException) {
            e
        }
        assertThat(thrown).isNotNull()
    }

    @Test
    fun `mnemonic with extra whitespace validates`() {
        val spaced = "  ${goldenMnemonic12.replace(" ", "  ")}  "
        assertTrue(Bip39.validate(spaced, wordlist).isSuccess)
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
