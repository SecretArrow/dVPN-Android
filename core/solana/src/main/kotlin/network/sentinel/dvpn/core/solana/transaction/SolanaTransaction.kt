package network.sentinel.dvpn.core.solana.transaction

import network.sentinel.dvpn.core.solana.base58.Base58
import network.sentinel.dvpn.core.solana.model.Pubkey
import java.io.ByteArrayOutputStream
import java.util.Base64

/**
 * An unsigned legacy Solana transaction.
 *
 * The legacy message layout (matches the runtime's `Message` deserializer —
 * see the Solana packet layout spec):
 *
 * ```
 * header (3 bytes: numRequiredSignatures, numReadonlySignedAccounts,
 *         numReadonlyUnsignedAccounts)
 * compact-u16 accountKeysLen
 * accountKeys (32 bytes each, ordered like the header regions)
 * recentBlockhash (32 bytes, NO length prefix — fixed width)
 * compact-u16 instructionCount
 * per instruction: programIdIndex (u8),
 *                  compact-u16 accountIndexCount, accountIndexes (u8 each),
 *                  compact-u16 dataLen, data
 * ```
 *
 * Account key ordering mirrors `solana-sdk`'s `CompiledKeys::compile`:
 * keys are deduplicated with OR-merged signer/writable flags (program ids
 * count as readonly non-signers, the fee payer is forced signer+writable),
 * then emitted as `[feePayer] || writable signers || readonly signers ||
 * writable non-signers || readonly non-signers`, each region sorted by
 * ascending pubkeys. The SDK builds the same structure via a `BTreeMap`,
 * so this reproduction is byte-identical.
 */
class SolanaTransaction(
    private val feePayer: Pubkey,
    private val recentBlockhash: String,
    private val instructions: List<Instruction>,
) {

    /** Merged, deduplicated account keys: signers first, then non-signers. */
    val accountKeys: List<Pubkey> by lazy { mergedAccountKeys().first }

    /**
     * Serializes the legacy MESSAGE portion (the bytes that get signed).
     * Deterministic for identical inputs.
     */
    fun serialize(): ByteArray {
        val (keys, metaFlags) = mergedAccountKeys()
        val indexByPubkey = keys.withIndex().associate { (i, key) -> key to i }

        val signers = metaFlags.count { it.signer }
        val readonlySigned = metaFlags.count { it.signer && !it.writable }
        val readonlyUnsigned = metaFlags.count { !it.signer && !it.writable }

        val out = ByteArrayOutputStream()
        // Header.
        out.write(signers)
        out.write(readonlySigned)
        out.write(readonlyUnsigned)
        // Account keys.
        out.write(CompactU16.encode(keys.size))
        keys.forEach { out.write(it.bytes) }
        // Recent blockhash: fixed 32 bytes, no length prefix.
        val blockhashBytes = Base58.decode(recentBlockhash)
        require(blockhashBytes.size == 32) {
            "recentBlockhash must decode to 32 bytes, was ${blockhashBytes.size}"
        }
        out.write(blockhashBytes)
        // Instructions.
        out.write(CompactU16.encode(instructions.size))
        for (ix in instructions) {
            // Program id index is a single u8 (max 255 account keys).
            val programIndex = indexByPubkey.getValue(ix.programId)
            require(programIndex <= 0xFF) { "too many account keys for legacy message" }
            out.write(programIndex)
            out.write(CompactU16.encode(ix.keys.size))
            for (meta in ix.keys) {
                val idx = indexByPubkey.getValue(meta.pubkey)
                require(idx <= 0xFF) { "too many account keys for legacy message" }
                out.write(idx)
            }
            out.write(CompactU16.encode(ix.data.size))
            out.write(ix.data)
        }
        return out.toByteArray()
    }

    /**
     * Builds the complete signed transaction wire format:
     * compact-u16 signatureCount || signatures (64 bytes each, ordered like
     * the signer account keys) || message.
     *
     * Each signer signs exactly the message bytes returned by [serialize].
     * Signers whose public key is not referenced as a signer in any meta are
     * still included (they sign the message); the fee payer must be provided.
     */
    fun fullTransaction(vararg signers: TxSigner): ByteArray {
        require(signers.isNotEmpty()) { "at least one signer is required" }
        val message = serialize()
        val ordered = orderedSigners(signers.toList())
        val out = ByteArrayOutputStream()
        out.write(CompactU16.encode(ordered.size))
        for (signer in ordered) {
            val signature = signer.sign(message)
            require(signature.size == 64) { "signature must be 64 bytes" }
            out.write(signature)
        }
        out.write(message)
        return out.toByteArray()
    }

    /**
     * Signs with [signers] and returns the Base64-encoded full transaction,
     * ready to POST to `sendTransaction` with `encoding: base64`.
     */
    fun base64(vararg signers: TxSigner): String =
        Base64.getEncoder().encodeToString(fullTransaction(*signers))

    /**
     * Signs with [signers] and returns the Base58-encoded signature of the
     * primary (fee payer) signer — the transaction id used for confirmation
     * tracking.
     */
    fun sign(vararg signers: TxSigner): String {
        require(signers.isNotEmpty()) { "at least one signer is required" }
        val message = serialize()
        val primary = orderedSigners(signers.toList()).first()
        return Base58.encode(primary.sign(message))
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /**
     * Returns `(keys, flags)` where keys is the deduplicated merged account
     * list and flags the merged writable/signer bits per key, ordered like
     * `CompiledKeys::try_into_message_components`:
     * `[feePayer] || writable signers || readonly signers || writable
     * non-signers || readonly non-signers`, each region sorted by ascending
     * pubkeys. The fee payer is forced signer+writable (its instruction
     * flags, if any, are OR-merged on top).
     */
    private fun mergedAccountKeys(): Pair<List<Pubkey>, List<MetaFlags>> {
        val keyMetaMap = HashMap<Pubkey, MetaFlags>()

        fun record(pubkey: Pubkey, writable: Boolean, signer: Boolean) {
            val existing = keyMetaMap[pubkey] ?: MetaFlags(writable = false, signer = false)
            keyMetaMap[pubkey] = MetaFlags(
                writable = existing.writable || writable,
                signer = existing.signer || signer,
            )
        }

        for (ix in instructions) {
            // The program id is a readonly non-signer account of the message.
            record(ix.programId, writable = false, signer = false)
            for (meta in ix.keys) {
                record(meta.pubkey, writable = meta.writable, signer = meta.signer)
            }
        }
        // The fee payer is forced signer+writable, like the SDK's plain
        // assignments after the instruction loop.
        record(feePayer, writable = true, signer = true)

        fun region(writable: Boolean, signer: Boolean): List<Pair<Pubkey, MetaFlags>> =
            keyMetaMap.entries
                .filter { it.value.signer == signer && it.value.writable == writable }
                .sortedWith { a, b -> compareUnsignedBytes(a.key.bytes, b.key.bytes) }
                .map { it.key to it.value }

        // Payer first, then the four header regions. The payer is excluded
        // from the signer region by construction (already emitted).
        val ordered = mutableListOf<Pair<Pubkey, MetaFlags>>()
        val payerFlags = keyMetaMap.getValue(feePayer)
        ordered.add(feePayer to payerFlags)
        region(writable = true, signer = true).forEach { (k, _) ->
            if (k != feePayer) ordered.add(k to keyMetaMap.getValue(k))
        }
        ordered.addAll(region(writable = false, signer = true))
        ordered.addAll(region(writable = true, signer = false))
        ordered.addAll(region(writable = false, signer = false))

        val keys = ordered.map { it.first }
        val flags = ordered.map { it.second }
        return Pair(keys, flags)
    }

    /** Orders signer objects to match the signer section of the account keys. */
    private fun orderedSigners(signers: List<TxSigner>): List<TxSigner> {
        val signerKeys = accountKeys.filter { isSignerSlot(it) }
        return signerKeys.map { key ->
            signers.firstOrNull { it.publicKey == key }
                ?: throw IllegalArgumentException(
                    "missing signer for account $key referenced as signer in the transaction"
                )
        }
    }

    private fun isSignerSlot(key: Pubkey): Boolean {
        if (key == feePayer) return true
        return instructions.any { ix -> ix.keys.any { it.pubkey == key && it.signer } }
    }

    private data class MetaFlags(val writable: Boolean, val signer: Boolean)

    /** Unsigned lexicographic byte comparison (BTreeMap<Pubkey> ordering). */
    private fun compareUnsignedBytes(a: ByteArray, b: ByteArray): Int {
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            val cmp = (a[i].toInt() and 0xff).compareTo(b[i].toInt() and 0xff)
            if (cmp != 0) return cmp
        }
        return a.size.compareTo(b.size)
    }
}
