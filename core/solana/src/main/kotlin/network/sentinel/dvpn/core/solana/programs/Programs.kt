package network.sentinel.dvpn.core.solana.programs

import network.sentinel.dvpn.core.solana.model.Pubkey

/**
 * Well-known Solana program and sysvar addresses used by the Sentinel client.
 */
object Programs {

    /**
     * SPL Token-2022 program, the token program used by the DVPN token on
     * Sentinel Devnet.
     */
    val TOKEN_2022: Pubkey = Pubkey.fromString("TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb")

    /** Associated Token Account derivation program. */
    val ATA: Pubkey = Pubkey.fromString("ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL")

    /** Rent sysvar account. */
    val RENT_SYSVAR: Pubkey = Pubkey.fromString("SysvarRent111111111111111111111111111111111")
}
