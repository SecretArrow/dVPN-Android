package network.sentinel.dvpn.core.solana.programs

import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.solana.transaction.AccountMeta
import network.sentinel.dvpn.core.solana.transaction.Instruction
import java.io.ByteArrayOutputStream

/**
 * The Solana System Program (native program at
 * `11111111111111111111111111111111`), used for SOL transfers and account
 * creation.
 */
object SystemProgram {

    /** System Program id (all zeros address). */
    val ID: Pubkey = Pubkey.SYSTEM

    private const val TRANSFER_INSTRUCTION_INDEX = 2

    /**
     * Builds a `Transfer` instruction moving [lamports] from [from] to [to].
     * Data layout: `u32 LE instruction index (2) || u64 LE lamports`.
     */
    fun transfer(from: Pubkey, to: Pubkey, lamports: ULong): Instruction {
        val data = ByteArrayOutputStream(12)
        data.write(
            byteArrayOf(
                TRANSFER_INSTRUCTION_INDEX.toByte(),
                0,
                0,
                0,
            )
        )
        data.write(lamports.toLittleEndianBytes())
        return Instruction(
            programId = ID,
            keys = listOf(
                AccountMeta(from, writable = true, signer = true),
                // A SOL transfer credits the recipient, so it MUST be
                // writable — the runtime rejects a readonly destination.
                AccountMeta(to, writable = true, signer = false),
            ),
            data = data.toByteArray(),
        )
    }
}

/** u64 LE byte encoding helper shared by the program builders. */
internal fun ULong.toLittleEndianBytes(): ByteArray {
    val bytes = ByteArray(8)
    var value = this
    for (i in 0 until 8) {
        bytes[i] = (value and 0xffu).toByte()
        value = value shr 8
    }
    return bytes
}

/** u8-length-prefixed raw byte vector, Borsh style. */
internal fun borshBytes(value: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(1 + value.size)
    out.write(value.size)
    out.write(value)
    return out.toByteArray()
}
