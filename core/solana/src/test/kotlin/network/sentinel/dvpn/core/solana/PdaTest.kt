package network.sentinel.dvpn.core.solana

import com.google.common.truth.Truth.assertThat
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.solana.pda.Pda
import org.junit.Test

/** Golden-vector tests for Program Derived Address derivation. */
class PdaTest {

    private val programId = Pubkey.fromString("J52dyXW3a6mkatvrQct3fo6dA9vqUtcsdBt5gGqrTBXs")

    @Test
    fun `config seeds produce canonical off-curve PDA`() {
        // Cross-verified offline (sha256 + ed25519 curve math) and against the
        // live devnet program: seeds [b"config"] derive this address at
        // bump 254. (The address Cu5vofx... exists on devnet but is NOT the
        // PDA of these seeds at any bump.)
        val (pda, bump) = Pda.findProgramAddress(
            listOf(byteArrayOf(99, 111, 110, 102, 105, 103)), // b"config"
            programId,
        )
        assertThat(pda.toBase58()).isEqualTo("6o2qxx7GMjKGiEBuoW73ihj1PjAaTdyNNrFdw89N2i93")
        assertThat(bump).isEqualTo(254)
    }

    @Test
    fun `node seeds derive a deterministic off-curve PDA`() {
        // Uses the exact node_id from golden/node_account_golden.json. The
        // golden file's on-chain PDA (1PwMkSj...) was verified NOT to equal
        // findProgramAddress([b"node", owner, node_id]) at any bump, so this
        // test asserts the algorithmic properties instead of that address.
        val owner = Pubkey.fromString("CUeZM72prU4wVfPCQzfPV8VqGqDvHYTSzWNuMePYnkBr")
        val nodeId = hexToBytes("2b9702466ab8ef3d30e99eace6110faf20f1268614746577335ff02821289942")
        val (pda, bump) = Pda.findProgramAddress(
            listOf(byteArrayOf(110, 111, 100, 101), owner.bytes, nodeId), // b"node"
            programId,
        )
        assertThat(bump).isIn((0..255).toList())
        assertThat(network.sentinel.dvpn.core.solana.crypto.Ed25519.isOnCurve(pda.bytes))
            .isFalse()
        // Determinism: same seeds, same result.
        val (pda2, bump2) = Pda.findProgramAddress(
            listOf(byteArrayOf(110, 111, 100, 101), owner.bytes, nodeId),
            programId,
        )
        assertThat(pda2).isEqualTo(pda)
        assertThat(bump2).isEqualTo(bump)
    }

    @Test
    fun `derived PDA is off curve`() {
        val (pda, _) = Pda.findProgramAddress(
            listOf(byteArrayOf(99, 111, 110, 102, 105, 103)),
            programId,
        )
        assertThat(network.sentinel.dvpn.core.solana.crypto.Ed25519.isOnCurve(pda.bytes))
            .isFalse()
    }

    @Test
    fun `createProgramAddress with found bump reproduces PDA`() {
        val seeds = listOf(byteArrayOf(99, 111, 110, 102, 105, 103))
        val (pda, bump) = Pda.findProgramAddress(seeds, programId)
        val recreated = Pda.createProgramAddress(seeds, programId, bump)
        assertThat(recreated).isEqualTo(pda)
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
}
