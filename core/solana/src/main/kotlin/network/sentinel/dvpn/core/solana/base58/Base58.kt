package network.sentinel.dvpn.core.solana.base58

/**
 * Base58 encoding/decoding using the Bitcoin alphabet, which is also the
 * alphabet used for all Solana public keys and transaction signatures.
 *
 * The alphabet excludes the easily confused characters 0 (zero), O (capital o),
 * I (capital i) and l (lowercase L). Leading zero bytes are represented as
 * leading '1' characters, exactly like Bitcoin addresses.
 */
object Base58 {

    private const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    private val ALPHABET_INDEX = IntArray(128) { -1 }.also { index ->
        ALPHABET.forEachIndexed { i, c -> index[c.code] = i }
    }

    /**
     * Encodes [bytes] to a Base58 string. An empty array encodes to an empty
     * string; each leading zero byte becomes a '1' prefix character.
     *
     * Radix conversion follows the classic Bitcoin `base58.c` algorithm: the
     * digit buffer is little-endian and every input byte is folded in with a
     * single upward-running index.
     */
    fun encode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        var zeros = 0
        while (zeros < bytes.size && bytes[zeros] == 0.toByte()) zeros++
        // Base58 arithmetic: each input byte ~ log(256)/log(58) = 1.365 output chars.
        val capacity = (bytes.size - zeros) * 138 / 100 + 1
        val digits = IntArray(capacity)
        var length = 0
        for (i in zeros until bytes.size) {
            var carry = bytes[i].toInt() and 0xff
            var j = 0
            while (j < length || carry != 0) {
                carry += 256 * (if (j < length) digits[j] else 0)
                digits[j] = carry % 58
                carry /= 58
                j++
            }
            length = j
        }
        val sb = StringBuilder(zeros + length)
        repeat(zeros) { sb.append('1') }
        for (i in length - 1 downTo 0) sb.append(ALPHABET[digits[i]])
        return sb.toString()
    }

    /**
     * Decodes a Base58 [string] back to bytes. Leading '1' characters decode to
     * leading zero bytes.
     *
     * Same single-index little-endian radix conversion as [encode], in the
     * opposite direction (58 → 256).
     *
     * @throws IllegalArgumentException if the string contains characters outside
     * the Bitcoin Base58 alphabet.
     */
    fun decode(string: String): ByteArray {
        if (string.isEmpty()) return ByteArray(0)
        var ones = 0
        while (ones < string.length && string[ones] == '1') ones++
        val capacity = (string.length - ones) * 733 / 1000 + 1 // log(58)/log(256)
        val bytes = ByteArray(capacity)
        var length = 0
        for (i in ones until string.length) {
            val c = string[i]
            require(c.code < 128 && ALPHABET_INDEX[c.code] >= 0) {
                "invalid base58 character '$c' at index $i"
            }
            var carry = ALPHABET_INDEX[c.code]
            var j = 0
            while (j < length || carry != 0) {
                carry += 58 * (if (j < length) bytes[j].toInt() and 0xff else 0)
                bytes[j] = (carry % 256).toByte()
                carry /= 256
                j++
            }
            length = j
        }
        val out = ByteArray(ones + length)
        var idx = 0
        repeat(ones) { out[idx++] = 0 }
        for (i in length - 1 downTo 0) out[idx++] = bytes[i]
        return out
    }
}
