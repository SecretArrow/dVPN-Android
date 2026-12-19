package network.sentinel.dvpn.core.solana.programs

import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.solana.pda.Pda
import network.sentinel.dvpn.core.solana.transaction.AccountMeta
import network.sentinel.dvpn.core.solana.transaction.Instruction

/**
 * SPL Token-2022 helpers: associated token account (ATA) derivation and
 * idempotent ATA creation.
 *
 * ATA seed layout (canonical SPL): `owner || tokenProgram || mint`.
 */
object TokenProgram2022 {

    private const val CREATE_IDEMPOTENT_INSTRUCTION_INDEX = 1

    /**
     * Derives the associated token account for [owner] and [mint] under
     * [tokenProgram] (Token-2022 by default).
     */
    fun deriveAta(
        owner: Pubkey,
        mint: Pubkey,
        tokenProgram: Pubkey = Programs.TOKEN_2022,
    ): Pubkey = Pda.findProgramAddress(
        listOf(owner.bytes, tokenProgram.bytes, mint.bytes),
        Programs.ATA,
    ).first

    /**
     * Builds a `CreateAssociatedTokenAccountIdempotent` instruction (succeeds
     * silently when the ATA already exists, unlike the non-idempotent variant
     * which fails).
     *
     * Accounts follow the OFFICIAL SPL order:
     * payer (signer, writable), ata (writable), owner (ro), mint (ro),
     * system program (ro), token program (ro).
     */
    fun createAssociatedTokenAccountIdempotent(
        payer: Pubkey,
        owner: Pubkey,
        mint: Pubkey,
        tokenProgram: Pubkey = Programs.TOKEN_2022,
    ): Instruction {
        val ata = deriveAta(owner, mint, tokenProgram)
        return Instruction(
            programId = Programs.ATA,
            keys = listOf(
                AccountMeta(payer, writable = true, signer = true),
                AccountMeta(ata, writable = true, signer = false),
                AccountMeta(owner, writable = false, signer = false),
                AccountMeta(mint, writable = false, signer = false),
                AccountMeta(Pubkey.SYSTEM, writable = false, signer = false),
                AccountMeta(tokenProgram, writable = false, signer = false),
            ),
            data = byteArrayOf(
                CREATE_IDEMPOTENT_INSTRUCTION_INDEX.toByte(),
                0,
                0,
                0,
            ),
        )
    }
}
