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
 * accountKeys (32 bytes each, signers first, first-seen order preserved)
 * recentBlockhash (32 bytes, NO length prefix — fixed width)
 * compact-u16 instructionCount
 * per instruction: programIdIndex (u8),
 *                  compact-u16 accountIndexCount, accountIndexes (u8 each),
 *                  compact-u16 dataLen, data
 * ```
 *
 * Account keys are deduplicated across all instructions. The legacy format
 * REQUIRES signer accounts to come first: the merged list places all signer
 * metas (in order of first appearance) before non-signer metas. Writable
 * wins over read-only when the same account appears with different flags.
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
     * list (signers first) and flags the merged writable/signer bits per key.
     */
    private fun mergedAccountKeys(): Pair<List<Pubkey>, List<MetaFlags>> {
        val signerOrder = LinkedHashMap<Pubkey, MetaFlags>()
        val otherOrder = LinkedHashMap<Pubkey, MetaFlags>()

        fun put(map: LinkedHashMap<Pubkey, MetaFlags>, meta: AccountMeta) {
            val existing = map[meta.pubkey]
            map[meta.pubkey] = MetaFlags(
                writable = (existing?.writable ?: false) || meta.writable,
                signer = (existing?.signer ?: false) || meta.signer,
            )
        }

        fun record(meta: AccountMeta) {
            if (signerOrder.containsKey(meta.pubkey)) {
                // Already a signer slot: merge flags in place.
                put(signerOrder, meta)
            } else if (meta.signer) {
                // Promote to the signer section: remove any non-signer entry
                // so the key appears exactly once (legacy messages require
                // all signer accounts up front).
                otherOrder.remove(meta.pubkey)
                put(signerOrder, meta)
            } else {
                put(otherOrder, meta)
            }
        }

        // Ensure the fee payer occupies signer slot 0 even when no instruction
        // references it explicitly.
        record(AccountMeta(feePayer, writable = true, signer = true))

        for (ix in instructions) {
            for (meta in ix.keys) {
                record(meta)
            }
            // The program id must appear in the account keys array too:
            // instructions reference it by index (readonly, non-signer).
            record(AccountMeta(ix.programId, writable = false, signer = false))
        }

        val keys = signerOrder.keys + otherOrder.keys
        val flags = signerOrder.values + otherOrder.values
        return Pair(keys.toList(), flags.toList())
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
}
