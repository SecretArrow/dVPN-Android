package network.sentinel.dvpn.core.solana.transaction

import network.sentinel.dvpn.core.solana.model.Pubkey

/**
 * A single instruction of a Solana transaction: the invoked [programId], the
 * referenced [keys] and opaque instruction [data] (usually Anchor-discriminator
 * prefixed Borsh).
 */
data class Instruction(
    val programId: Pubkey,
    val keys: List<AccountMeta>,
    val data: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is Instruction &&
            programId == other.programId &&
            keys == other.keys &&
            data.contentEquals(other.data)

    override fun hashCode(): Int {
        var result = programId.hashCode()
        result = 31 * result + keys.hashCode()
        result = 31 * result + data.contentHashCode()
        return result
    }
}
