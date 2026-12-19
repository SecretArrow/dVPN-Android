package network.sentinel.dvpn.core.wallet.bip39

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * BIP39 mnemonic support: wordlist loading, entropy <-> mnemonic conversion,
 * validation and seed derivation.
 *
 * The English wordlist ships as an asset (`assets/bip39_english.txt`, 2048
 * sorted words) and is the only supported language. Mnemonic strings are
 * compared after NFKD normalization, and the seed derivation follows BIP39:
 * PBKDF2-HMAC-SHA512, 2048 iterations, salt `"mnemonic" + passphrase`.
 */
object Bip39 {

    /** Number of words in the BIP39 English wordlist. */
    const val WORDLIST_SIZE = 2048

    /** Bits of entropy encoded by each word (11 = log2(2048)). */
    private const val BITS_PER_WORD = 11

    /** Characters used to separate words in a mnemonic phrase. */
    private val SEPARATORS = Regex("\\s+")

    /** PBKDF2 iteration count mandated by BIP39. */
    private const val PBKDF2_ITERATIONS = 2048

    /** Derived seed length in bytes (BIP39 specifies 64). */
    private const val SEED_BYTES = 64

    /**
     * Loads the BIP39 English wordlist from assets.
     *
     * @throws IllegalStateException if the wordlist is missing or does not
     * contain exactly 2048 entries.
     */
    fun loadWordlist(context: Context): List<String> {
        val text = context.assets.open("bip39_english.txt")
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
        val words = text.split('\n').map { it.trim('\r') }.filter { it.isNotEmpty() }
        check(words.size == WORDLIST_SIZE) {
            "BIP39 wordlist must contain $WORDLIST_SIZE words, found ${words.size}"
        }
        return words
    }

    /**
     * Converts [entropy] to a mnemonic phrase using [wordlist].
     *
     * The mnemonic length follows the entropy: 16 bytes -> 12 words,
     * 24 bytes -> 24 words. A checksum (sha256 of the entropy, first
     * `entropy.size * 8 / 32` bits) is appended before splitting into
     * 11-bit word indices.
     *
     * @throws IllegalArgumentException if entropy length is not 16, 20, 24,
     * 28 or 32 bytes.
     */
    fun entropyToMnemonic(entropy: ByteArray, wordlist: List<String>): String {
        require(entropy.size in intArrayOf(16, 20, 24, 28, 32)) {
            "entropy must be 16, 20, 24, 28 or 32 bytes, was ${entropy.size}"
        }
        require(wordlist.size == WORDLIST_SIZE) {
            "wordlist must contain $WORDLIST_SIZE words"
        }
        val checksumBits = entropy.size * 8 / 32
        val bits = StringBuilder(entropy.size * 8 + checksumBits)
        entropy.forEach { byte -> bits.append(toBits(byte.toInt() and 0xFF, 8)) }
        val checksum = MessageDigest.getInstance("SHA-256").digest(entropy)
        val wordCount = (entropy.size * 8 + checksumBits) / BITS_PER_WORD
        // The checksum bits needed are at most 8 (for 32-byte entropy), so the
        // first checksum byte always holds all of them.
        bits.append(toBits(checksum[0].toInt() and 0xFF, 8).take(checksumBits))
        val words = ArrayList<String>(wordCount)
        for (i in 0 until wordCount) {
            val index = bits.substring(i * BITS_PER_WORD, (i + 1) * BITS_PER_WORD).toInt(2)
            words.add(wordlist[index])
        }
        return words.joinToString(" ")
    }

    /**
     * Generates a fresh mnemonic with a cryptographically strong random
     * entropy: 128 bits (12 words) or 256 bits (24 words).
     *
     * @throws IllegalArgumentException for any [words] other than 12 or 24.
     */
    fun generate(wordlist: List<String>, words: Int = 24): String {
        val entropyBytes = when (words) {
            12 -> 16
            24 -> 32
            else -> throw IllegalArgumentException("mnemonic must be 12 or 24 words, was $words")
        }
        val entropy = ByteArray(entropyBytes)
        SecureRandom().nextBytes(entropy)
        return entropyToMnemonic(entropy, wordlist)
        // SecureRandom reseeded by the OS; entropy is zeroized by GC only —
        // acceptable because the entropy is fully represented in the returned
        // mnemonic anyway.
    }

    /**
     * Validates a mnemonic phrase against [wordlist].
     *
     * Checks: word count (12 or 24), every word is in the list, and the
     * encoded checksum matches the recomputed sha256 checksum of the decoded
     * entropy.
     *
     * @return [Result.success] when the mnemonic is well-formed and has a
     * valid checksum; [Result.failure] with an [IllegalArgumentException]
     * describing the first problem found.
     */
    fun validate(mnemonic: String, wordlist: List<String>): Result<Unit> {
        val words = normalizeMnemonic(mnemonic).split(SEPARATORS).filter { it.isNotEmpty() }
        if (words.size !in listOf(12, 24)) {
            return Result.failure(
                IllegalArgumentException("mnemonic must be 12 or 24 words, was ${words.size}")
            )
        }
        // Decode words to 11-bit indices; unknown words reject immediately.
        val bits = StringBuilder(words.size * BITS_PER_WORD)
        for (word in words) {
            val index = wordlist.indexOf(normalizeWord(word))
            if (index < 0) {
                return Result.failure(
                    IllegalArgumentException("mnemonic contains unknown word '$word'")
                )
            }
            bits.append(toBits(index, BITS_PER_WORD))
        }
        // bits = entropy || checksum. Split and verify.
        val entropyBits = when (words.size) {
            12 -> 128
            24 -> 256
            else -> return Result.failure(IllegalArgumentException("unsupported mnemonic length"))
        }
        val checksumBits = entropyBits / 32
        val entropy = bitsToBytes(bits.substring(0, entropyBits))
        val expected = MessageDigest.getInstance("SHA-256").digest(entropy)
        val expectedBits = toBits(expected[0].toInt() and 0xFF, 8).take(checksumBits)
        val actualBits = bits.substring(entropyBits, entropyBits + checksumBits)
        return if (actualBits == expectedBits) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalArgumentException("mnemonic checksum mismatch"))
        }
        // Note: for 12-word mnemonics checksumBits is 4 and for 24-word it is
        // 8; both fit in the first checksum byte, so reading expected[0] only
        // is correct for both lengths.
    }

    /**
     * Derives the 64-byte BIP39 seed from [mnemonic] and optional
     * [passphrase], exactly as specified by BIP39:
     * PBKDF2-HMAC-SHA512(password = NFKD(mnemonic), salt = NFKD("mnemonic" +
     * passphrase), 2048 iterations, 64 bytes).
     */
    fun mnemonicToSeed(mnemonic: String, passphrase: String = ""): ByteArray {
        val mn = Normalizer.normalize(normalizeMnemonic(mnemonic), Normalizer.Form.NFKD)
        val salt = Normalizer.normalize("mnemonic$passphrase", Normalizer.Form.NFKD)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
        val spec = PBEKeySpec(
            mn.toCharArray(),
            salt.toByteArray(Charsets.UTF_8),
            PBKDF2_ITERATIONS,
            SEED_BYTES * 8
        )
        return try {
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** Normalizes separators and NFC/NFD variance of the phrase. */
    private fun normalizeMnemonic(mnemonic: String): String =
        Normalizer.normalize(mnemonic.trim(), Normalizer.Form.NFKD)

    private fun normalizeWord(word: String): String =
        Normalizer.normalize(word, Normalizer.Form.NFKD)

    private fun toBits(value: Int, width: Int): String =
        value.toString(2).padStart(width, '0')

    private fun bitsToBytes(bitString: String): ByteArray {
        val bytes = ByteArray(bitString.length / 8)
        for (i in bytes.indices) {
            bytes[i] = bitString.substring(i * 8, (i + 1) * 8).toInt(2).toByte()
        }
        return bytes
    }
}
