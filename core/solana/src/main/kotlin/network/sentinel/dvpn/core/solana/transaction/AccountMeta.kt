package network.sentinel.dvpn.core.solana.transaction

import network.sentinel.dvpn.core.solana.model.Pubkey

/**
 * Describes one account referenced by an instruction: its [pubkey], whether
 * the instruction intends to write to it ([writable]) and whether the account's
 * owner must co-sign the transaction ([signer]).
 */
data class AccountMeta(
    val pubkey: Pubkey,
    val writable: Boolean,
    val signer: Boolean,
)
