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

/**
 * Golden-byte tests against `solders` (Rust Solana SDK, the reference
 * implementation behind solana-py / Anchor tooling).
 *
 * The expected hex strings were generated independently by
 * scripts/golden_tx_bytes.py with solders 0.29.0 building the exact same
 * transactions. A byte-level match proves the legacy wire format is right:
 * a devnet node failed with `-32602: failed to deserialize transaction`
 * when the blockhash carried a bogus compact-u16 length prefix and the
 * program id index was compact-u16 instead of u8.
 */
class TransactionGoldenTest {

    /** RFC 8032 test vector 1 keypair. */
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

    private val other = Pubkey.fromString("Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa")
    private val third = Pubkey.fromString("1PwMkSjnyugAZHdHvDsddETzPUAubPkeyWymT7Ercn6")
    private val memoProgram = Pubkey.fromString("MemoSq4gqABAXKb96qnH8TysNcWxMyWCqXgDLGmfcHr")
    private val blockhash = Pubkey.SYSTEM.toString()

    @Test
    fun `system transfer message matches solders golden bytes`() {
        val recipient = Pubkey.fromString("Cu5vofxVQgZXRVwfBqApw84ZWy1hjhDmHkznyDr6TRiQ")
        val ix = SystemProgram.transfer(publicKey, recipient, 1_000_000u)
        val tx = SolanaTransaction(publicKey, blockhash, listOf(ix))

        val golden = hexToBytes(
                "01000103d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a" +
                "b0c8547a64c0fdf9659cdd3401ef0ff15f8c4a2aac5faa27923cb44868f82bc100000000" +
                "000000000000000000000000000000000000000000000000000000000000000000000000" +
                "00000000000000000000000000000000000000000000000001020200010c020000004042" +
                "0f0000000000"
        )
        assertThat(tx.serialize()).isEqualTo(golden)
    }

    @Test
    fun `system transfer full signed transaction matches solders golden bytes`() {
        val recipient = Pubkey.fromString("Cu5vofxVQgZXRVwfBqApw84ZWy1hjhDmHkznyDr6TRiQ")
        val ix = SystemProgram.transfer(publicKey, recipient, 1_000_000u)
        val tx = SolanaTransaction(publicKey, blockhash, listOf(ix))

        val golden = hexToBytes(
                "0103a0644d4afaacd363dff2761ae129b0866da212ca9911b6cfb3106a74987a6eaa862a" +
                "89338c4cc5afcd0a296b33d299c8ca6bcb5fb44f1fe56f78d546d9710001000103d75a98" +
                "0182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511ab0c8547a64c0fd" +
                "f9659cdd3401ef0ff15f8c4a2aac5faa27923cb44868f82bc10000000000000000000000" +
                "000000000000000000000000000000000000000000000000000000000000000000000000" +
                "000000000000000000000000000000000001020200010c0200000040420f0000000000"
        )
        assertThat(tx.fullTransaction(FixedSigner(publicKey, seed))).isEqualTo(golden)
    }

    @Test
    fun `fee payer signature matches solders golden signature`() {
        val recipient = Pubkey.fromString("Cu5vofxVQgZXRVwfBqApw84ZWy1hjhDmHkznyDr6TRiQ")
        val ix = SystemProgram.transfer(publicKey, recipient, 1_000_000u)
        val tx = SolanaTransaction(publicKey, blockhash, listOf(ix))

        val goldenSigB58 =
            "5CunQbDL1xThNNx8Ztda3XenFoo67aFDuEwMTb4bovxrgD2nRd511mQEs8JypF1sfyVEJYdWjvoF7ChrQANyP9h"
        assertThat(tx.sign(FixedSigner(publicKey, seed))).isEqualTo(goldenSigB58)
    }

    @Test
    fun `multi instruction dedup merge matches solders golden bytes`() {
        val ix1 = Instruction(
            programId = memoProgram,
            keys = listOf(
                AccountMeta(other, writable = false, signer = false),
                AccountMeta(publicKey, writable = false, signer = true),
            ),
            data = byteArrayOf(1),
        )
        val ix2 = Instruction(
            programId = memoProgram,
            keys = listOf(
                AccountMeta(other, writable = true, signer = false),
                AccountMeta(third, writable = false, signer = false),
            ),
            data = byteArrayOf(2),
        )
        val tx = SolanaTransaction(publicKey, blockhash, listOf(ix1, ix2))

        val golden = hexToBytes(
                "01000204d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a" +
                "f7686372755825c0a95963facbb5f933917967c92abb23580116bebebb6bbbb30019ef67" +
                "cabb5ddb5639df2ca197cb9560a79c732073c49472f13e0649ab95db054a535a99292106" +
                "4d24e87160da387c7c35b5ddbc92bb81e41fa8404105448d000000000000000000000000" +
                "000000000000000000000000000000000000000002030201000101030201020102"
        )
        assertThat(tx.serialize()).isEqualTo(golden)
    }

    @Test
    fun `two signer transaction matches solders golden bytes`() {
        val secondSeed = ByteArray(32) { it.toByte() }
        val secondPubkey = Pubkey.fromBytes(Ed25519.derivePublicKey(secondSeed))

        val ix = Instruction(
            programId = memoProgram,
            keys = listOf(
                AccountMeta(publicKey, writable = true, signer = true),
                AccountMeta(secondPubkey, writable = true, signer = true),
                AccountMeta(other, writable = false, signer = false),
            ),
            data = byteArrayOf(3, 4),
        )
        val tx = SolanaTransaction(publicKey, blockhash, listOf(ix))
        val full = tx.fullTransaction(
            FixedSigner(publicKey, seed),
            FixedSigner(secondPubkey, secondSeed),
        )

        // Message portion (after 1 + 2*64 signature bytes).
        val message = tx.serialize()
        assertThat(full.copyOfRange(1 + 128, full.size)).isEqualTo(message)

        // Header: two signers, both writable, one readonly unsigned (other).
        assertThat(message[0].toInt() and 0xff).isEqualTo(2)
        assertThat(message[1].toInt() and 0xff).isEqualTo(0)
        assertThat(message[2].toInt() and 0xff).isEqualTo(2) // other + memo program

        // Canonical key order (solders): payer, second signer, then the
        // readonly non-signers in ascending-pubkey order — the memo program
        // (0x054a..) sorts before `other` (0xf768..).
        val keys = tx.accountKeys
        assertThat(keys).containsExactly(
            publicKey, secondPubkey, memoProgram, other,
        ).inOrder()
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
}
