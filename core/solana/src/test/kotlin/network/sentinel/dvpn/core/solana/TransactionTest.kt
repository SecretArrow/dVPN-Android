package network.sentinel.dvpn.core.solana

import com.google.common.truth.Truth.assertThat
import network.sentinel.dvpn.core.solana.base58.Base58
import network.sentinel.dvpn.core.solana.crypto.Ed25519
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.solana.programs.SystemProgram
import network.sentinel.dvpn.core.solana.transaction.AccountMeta
import network.sentinel.dvpn.core.solana.transaction.Instruction
import network.sentinel.dvpn.core.solana.transaction.SolanaTransaction
import network.sentinel.dvpn.core.solana.transaction.TxSigner
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Determinism, signing and account-merge tests for the legacy transaction builder. */
class TransactionTest {

    /** RFC 8032 vector 1 keypair. */
    private val seed =
        hexToBytes("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
    private val publicKey = Pubkey.fromBytes(
        hexToBytes("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
    )

    private class FixedSigner(
        override val publicKey: Pubkey,
        private val seed: ByteArray,
    ) : TxSigner {
        override fun sign(message: ByteArray): ByteArray = Ed25519.sign(seed, message)
    }

    private fun feePayerSigner() = FixedSigner(publicKey, seed)

    private fun simpleTransferTransaction(): SolanaTransaction {
        val recipient = Pubkey.fromString("Cu5vofxVQgZXRVwfBqApw84ZWy1hjhDmHkznyDr6TRiQ")
        val ix = SystemProgram.transfer(publicKey, recipient, 1_000_000u)
        return SolanaTransaction(
            feePayer = publicKey,
            recentBlockhash = Pubkey.SYSTEM.toString(), // 32 zero bytes, valid b58
            instructions = listOf(ix),
        )
    }

    @Test
    fun `serialize is deterministic`() {
        val first = simpleTransferTransaction().serialize()
        val second = simpleTransferTransaction().serialize()
        assertThat(first).isEqualTo(second)
    }

    @Test
    fun `serialize produces expected legacy layout`() {
        val message = simpleTransferTransaction().serialize()
        // header(3) + keysCountLen(1) + 3 keys * 32 (fee payer, recipient,
        // system program) + blockhash(32, no length prefix)
        // + ixCount(1) + ix: programIdIdx(1) + accountsLen(1) + 2 idx + dataLen(1) + 12
        assertThat(message).hasLength(3 + 1 + 96 + 32 + 1 + 1 + 1 + 2 + 1 + 12)
        // numRequiredSignatures == 1 (fee payer only)
        assertThat(message[0].toInt() and 0xff).isEqualTo(1)
    }

    @Test
    fun `sign and verify round trip`() {
        val tx = simpleTransferTransaction()
        val signature = tx.sign(feePayerSigner())
        val message = tx.serialize()
        val signatureBytes = Base58.decode(signature)
        assertThat(signatureBytes).hasLength(64)
        assertThat(Ed25519.verify(publicKey.bytes, message, signatureBytes)).isTrue()
    }

    @Test
    fun `fullTransaction prefixes signature count and bytes`() {
        val tx = simpleTransferTransaction()
        val full = tx.fullTransaction(feePayerSigner())
        val message = tx.serialize()
        assertThat(full[0]).isEqualTo(1) // compact-u16 signature count
        assertThat(full.copyOfRange(1, 65)).isEqualTo(Ed25519.sign(seed, message))
        assertThat(full.copyOfRange(65, full.size)).isEqualTo(message)
    }

    @Test
    fun `account dedup and signer-first ordering with shared accounts`() {
        val signerA = publicKey
        val other = Pubkey.fromString("Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa")
        val third = Pubkey.fromString("1PwMkSjnyugAZHdHvDsddETzPUAubPkeyWymT7Ercn6")

        val memoProgram = Pubkey.fromString("MemoSq4gqABAXKb96qnH8TysNcWxMyWCqXgDLGmfcHr")
        val ix1 = Instruction(
            programId = memoProgram,
            keys = listOf(
                AccountMeta(other, writable = false, signer = false),
                AccountMeta(signerA, writable = false, signer = true),
            ),
            data = byteArrayOf(1),
        )
        // Shares `other` (now writable) and adds `third`.
        val ix2 = Instruction(
            programId = memoProgram,
            keys = listOf(
                AccountMeta(other, writable = true, signer = false),
                AccountMeta(third, writable = false, signer = false),
            ),
            data = byteArrayOf(2),
        )
        val tx = SolanaTransaction(signerA, Pubkey.SYSTEM.toString(), listOf(ix1, ix2))
        val keys = tx.accountKeys

        // Dedup: 4 unique accounts (fee payer/signerA, other, third, memo program).
        assertThat(keys).hasSize(4)
        // Signers first: fee payer leads.
        assertThat(keys[0]).isEqualTo(signerA)
        // `other` is the only writable non-signer, so it leads that region
        // (regions follow header order; within a region keys are sorted by
        // ascending pubkey, matching solana-sdk's BTreeMap compilation).
        assertThat(keys[1]).isEqualTo(other)
        assertThat(keys).containsNoDuplicates()

        // Writable merge reflected in header: signerA writable, other now
        // writable, third + memo readonly -> readonlyUnsigned == 2.
        val message = tx.serialize()
        assertThat(message[1].toInt() and 0xff).isEqualTo(0) // readonly signed
        assertThat(message[2].toInt() and 0xff).isEqualTo(2) // readonly unsigned
    }

    @Test
    fun `signer promoted account merges flags without duplicating`() {
        val signerA = publicKey
        val appearsAsNonSigner = Pubkey.fromString("Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa")
        val memoProgram = Pubkey.fromString("MemoSq4gqABAXKb96qnH8TysNcWxMyWCqXgDLGmfcHr")
        val ix = Instruction(
            programId = memoProgram,
            keys = listOf(
                AccountMeta(appearsAsNonSigner, writable = true, signer = false),
                AccountMeta(appearsAsNonSigner, writable = false, signer = true),
            ),
            data = ByteArray(0),
        )
        val tx = SolanaTransaction(signerA, Pubkey.SYSTEM.toString(), listOf(ix))
        assertThat(tx.accountKeys).hasSize(3) // signerA, promoted account, program
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
}
